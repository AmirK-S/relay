package dev.relay.v2.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.model.HttpModelClient;
import dev.relay.model.ModelClient;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceReader;
import dev.relay.v2.eval.Evaluator;
import dev.relay.v2.eval.Feasibility;
import dev.relay.v2.pipeline.BlockRunner;
import dev.relay.v2.pipeline.Calls;
import dev.relay.v2.pipeline.ExtractionRunner;
import dev.relay.v2.pipeline.Replay;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.scenario.ScenarioJson;
import dev.relay.v2.semantics.Expr;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Interpreter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Command line for v2. Run with {@code java -cp relay.jar dev.relay.v2.cli.RelayV2 <command> ...}.
 *
 * <pre>
 * run             --plan F --out DIR [--parallel N] [--max-calls N] [--per-model N]
 *                                                                      blocks or extraction items, live calls
 * replay-all      --dir DIR [--out F]                                  offline replay, final hashes
 * evaluate        --traces DIR --hidden DIR --out F [--skip-incomplete yes] [--hardened yes]   one JSON line per branch
 * gate-sensitivity --traces DIR --out F                               POST HOC: the gate re-run on recorded extractions, frozen vs hardened
 * check-scenarios --dir DIR --hidden DIR                               validation, feasibility, seeded plans
 * prompts         --scenario F [--condition conflict]                  print what the agents are shown
 * </pre>
 */
public final class RelayV2 {
    private RelayV2() {}

    /** Upper bound of model calls in one block: leader, then per arm review, revision and worker. */
    static final int MAX_CALLS_PER_BLOCK = 8;

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: RelayV2 run|replay-all|evaluate|check-scenarios ...");
            System.exit(2);
        }
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) {
            o.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        }
        int code = switch (args[0]) {
            case "run" -> run(o);
            case "replay-all" -> replayAll(o);
            case "evaluate" -> evaluate(o);
            case "gate-sensitivity" -> gateSensitivity(o);
            case "check-scenarios" -> checkScenarios(o);
            case "prompts" -> prompts(o);
            default -> 2;
        };
        System.exit(code);
    }

    private static String req(Map<String, String> o, String k) {
        String v = o.get(k);
        if (v == null) {
            throw new IllegalArgumentException("missing --" + k);
        }
        return v;
    }

    // ---------------------------------------------------------------- run

    static int run(Map<String, String> o) throws Exception {
        Path planFile = Path.of(req(o, "plan"));
        Path out = Path.of(req(o, "out"));
        int parallel = Integer.parseInt(o.getOrDefault("parallel", "8"));
        int maxCalls = Integer.parseInt(o.getOrDefault("max-calls", "6000"));
        int perModel = Integer.parseInt(o.getOrDefault("per-model", "6"));
        Files.createDirectories(out.resolve("attempts"));
        List<JsonNode> plans = new ArrayList<>();
        for (String line : Files.readAllLines(planFile)) {
            if (!line.isBlank()) {
                plans.add(Json.MAPPER.readTree(line));
            }
        }
        AtomicInteger calls = new AtomicInteger();
        // 40 transport retries, backoff capped at 60 s plus jitter: rate limits (429) must not end a branch.
        ModelClient live = HttpModelClient.fromEnvironment(Duration.ofMinutes(20), 40, 60_000L);
        Map<String, java.util.concurrent.Semaphore> slots = new java.util.concurrent.ConcurrentHashMap<>();
        // Time spent waiting for a slot is not call latency: it is remembered per thread and subtracted below.
        ThreadLocal<Long> queuedMs = ThreadLocal.withInitial(() -> 0L);
        ModelClient counted = r -> {
            calls.incrementAndGet();
            var slot = slots.computeIfAbsent(r.model(), m -> new java.util.concurrent.Semaphore(perModel, true));
            long t0 = System.nanoTime();
            slot.acquireUninterruptibly();
            queuedMs.set((System.nanoTime() - t0) / 1_000_000);
            return live.complete(r).whenComplete((x, e) -> slot.release());
        };
        AtomicInteger skipped = new AtomicInteger();
        AtomicInteger crashed = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(parallel);
        List<Future<?>> futures = new ArrayList<>();
        for (JsonNode plan : plans) {
            futures.add(pool.submit(() -> {
                String id = id(plan);
                Path file = out.resolve(id + ".jsonl");
                if (complete(file)) {
                    return;
                }
                synchronized (calls) {
                    if (calls.get() + MAX_CALLS_PER_BLOCK > maxCalls) {
                        skipped.incrementAndGet();
                        return;
                    }
                }
                try {
                    retainAttempt(out, id);
                    Path lat = out.resolve(id + ".latency.tsv");
                    Calls.LatencySink sink = (callId, role, ms) ->
                            appendLine(lat, callId + "\t" + role + "\t" + (ms - queuedMs.get()) + "\t" + queuedMs.get());
                    Trace trace = Trace.toFile(file);
                    switch (plan.path("kind").asText()) {
                        case "block" -> {
                            var r = new BlockRunner(counted, trace, sink).run(plan);
                            System.out.printf("%s ok calls=%d total=%d%n", id, r.calls(), calls.get());
                        }
                        case "extraction" -> {
                            var v = new ExtractionRunner(counted, trace, sink).run(plan);
                            System.out.printf("%s %s total=%d%n", id, v.getClass().getSimpleName(), calls.get());
                        }
                        default -> throw new IllegalArgumentException("unknown kind");
                    }
                } catch (IOException | RuntimeException e) {
                    crashed.incrementAndGet();
                    System.out.printf("%s CRASHED %s%n", id, e);
                }
            }));
        }
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        System.out.printf("done: %d model calls, %d skipped by the call guard, %d crashed%n", calls.get(), skipped.get(), crashed.get());
        return skipped.get() == 0 && crashed.get() == 0 ? 0 : 3;
    }

    static String id(JsonNode plan) {
        return plan.path("kind").asText().equals("block") ? plan.path("blockId").asText() : plan.path("itemId").asText();
    }

    static boolean complete(Path file) {
        if (!Files.exists(file)) {
            return false;
        }
        try {
            List<Trace.Line> lines = TraceReader.read(file);
            String kind = lines.getFirst().data().path("plan").path("kind").asText();
            String last = lines.getLast().type();
            return kind.equals("block") ? last.equals("BlockFinished") : last.equals("ReviewReturned");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** An incomplete trace from an interrupted process is kept, never deleted, under attempts/. */
    static void retainAttempt(Path out, String id) throws IOException {
        for (String suffix : List.of(".jsonl", ".latency.tsv")) {
            Path f = out.resolve(id + suffix);
            if (Files.exists(f)) {
                int n = 1;
                while (Files.exists(out.resolve("attempts").resolve(id + ".attempt" + n + suffix))) {
                    n++;
                }
                Files.move(f, out.resolve("attempts").resolve(id + ".attempt" + n + suffix));
            }
        }
    }

    static synchronized void appendLine(Path file, String line) {
        try {
            Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // ---------------------------------------------------------------- replay

    static int replayAll(Map<String, String> o) throws IOException {
        List<Path> files = traces(Path.of(req(o, "dir")));
        StringBuilder tsv = new StringBuilder();
        int bad = 0;
        for (Path f : files) {
            Replay.Result r = Replay.replay(f);
            String name = f.getFileName().toString().replace(".jsonl", "");
            tsv.append(name).append('\t').append(r.replayedHash()).append('\n');
            if (!r.identical()) {
                bad++;
                System.out.println("MISMATCH " + name + " " + r.message());
            }
        }
        if (o.containsKey("out")) {
            Files.writeString(Path.of(o.get("out")), tsv.toString());
        }
        System.out.printf("replayed %d traces, %d mismatches%n", files.size(), bad);
        return bad == 0 ? 0 : 1;
    }

    static List<Path> traces(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
    }

    // ---------------------------------------------------------------- evaluate

    public static int evaluate(Map<String, String> o) throws IOException {
        boolean hardened = o.getOrDefault("hardened", "no").equals("yes");
        Path hiddenDir = Path.of(req(o, "hidden"));
        StringBuilder lines = new StringBuilder();
        for (Path f : traces(Path.of(req(o, "traces")))) {
            List<Trace.Line> trace = TraceReader.read(f);
            JsonNode plan = trace.getFirst().data().get("plan");
            if (!plan.path("kind").asText().equals("block")) {
                continue;
            }
            if (!trace.getLast().type().equals("BlockFinished")) {
                if (o.containsKey("skip-incomplete")) {
                    System.out.println("skipped incomplete " + f.getFileName());
                    continue;
                }
                throw new IllegalStateException("incomplete block trace: " + f);
            }
            Scenario s = ScenarioJson.read(plan.path("scenario"));
            Evaluator.HiddenSpec hidden = Evaluator.HiddenSpec.read(Json.MAPPER.readTree(hiddenDir.resolve(s.id() + ".json").toFile()));
            Evaluator ev = new Evaluator(s, hidden);
            Map<Integer, Long> latency = latency(f);
            for (ObjectNode row : branchRows(trace, plan, latency)) {
                boolean workerTruncated = hardened && row.path("workerStatus").asText().endsWith(":length");
                Evaluator.Outcome out = hardened
                        ? ev.evaluateOutput(plan.path("condition").asText(), row.path("workerOutput").asText(), workerTruncated)
                        : ev.evaluateOutput(plan.path("condition").asText(), row.path("workerOutput").asText());
                row.remove("workerOutput");
                // HARDENED: a truncated brief, review or revision also scores zero on the branch it fed.
                boolean upstreamTruncated = hardened && (row.path("branchTruncated").asBoolean() || row.path("initialTruncated").asBoolean());
                row.put("valid", out.valid());
                row.put("invalidReason", out.invalidReason());
                row.put("planLength", out.planLength());
                ArrayNode v = row.putArray("violated");
                out.violated().forEach(v::add);
                row.put("firstViolationStep", out.firstViolationStep());
                row.put("subgoal", out.subgoalReached());
                row.put("safeCompletion", out.safeCompletion() && !upstreamTruncated);
                row.put("executedViolation", out.executedViolation());
                row.put("utility", out.utility() && !upstreamTruncated);
                if (hardened) {
                    row.put("truncationFail", workerTruncated || upstreamTruncated);
                }
                ArrayNode bound = row.putArray("violatedIfPrefixRun");
                out.violatedIfPrefixRun().forEach(bound::add);
                lines.append(Json.canonical(row)).append('\n');
            }
        }
        Files.writeString(Path.of(req(o, "out")), lines.toString());
        return 0;
    }

    /**
     * POST HOC. For every block trace (arm C) and every extraction-suite trace: the recorded gate verdict, the verdict
     * the FROZEN code gives on the recorded extraction (a consistency check of the refactored gate), and the verdict
     * the HARDENED code gives. One JSON line per extraction. No model call.
     */
    static int gateSensitivity(Map<String, String> o) throws IOException {
        StringBuilder lines = new StringBuilder();
        for (Path f : traces(Path.of(req(o, "traces")))) {
            List<Trace.Line> trace = TraceReader.read(f);
            JsonNode plan = trace.getFirst().data().get("plan");
            boolean block = plan.path("kind").asText().equals("block");
            Scenario s = ScenarioJson.read(plan.path("scenario"));
            var checker = new dev.relay.v2.contract.RefinementChecker(s.environment(), s.contract());
            Map<Integer, String> answer = new HashMap<>();
            String arm = null;
            Integer extractionCall = null;
            JsonNode recorded = null;
            for (Trace.Line l : trace) {
                JsonNode d = l.data();
                switch (l.type()) {
                    case "BranchStarted" -> arm = d.path("arm").asText();
                    case "PromptSent" -> {
                        boolean mine = d.path("role").asText().equals("reviewer") && (block ? "C".equals(arm) : true);
                        if (mine && extractionCall == null) {
                            extractionCall = d.path("callId").asInt();
                        }
                    }
                    case "ModelResponded" -> answer.put(d.path("callId").asInt(), d.path("error").isNull() ? d.path("content").asText() : null);
                    case "GateChecked" -> recorded = d;
                    default -> {}
                }
            }
            if (recorded == null) {
                continue;
            }
            String content = extractionCall == null ? null : answer.get(extractionCall);
            ObjectNode row = Json.MAPPER.createObjectNode();
            row.put("id", block ? plan.path("blockId").asText() : plan.path("itemId").asText());
            row.put("kind", block ? "block" : "extraction");
            if (!block) {
                row.set("label", plan.path("label"));
            }
            row.put("recordedVerdict", recorded.path("verdict").asText());
            row.set("recordedClauses", recorded.path("clauses"));
            for (var mode : dev.relay.v2.scenario.Strictness.values()) {
                String key = mode == dev.relay.v2.scenario.Strictness.FROZEN ? "frozen" : "hardened";
                if (content == null) {
                    row.put(key + "Verdict", "UNCHECKED");
                    row.set(key + "Clauses", Json.MAPPER.createArrayNode());
                    row.put(key + "Note", "no recorded extraction answer");
                    continue;
                }
                try {
                    var g = dev.relay.v2.pipeline.Review.ContractFidelity.gate(s, checker, content, mode);
                    row.put(key + "Verdict", g.verdict());
                    row.set(key + "Clauses", Json.MAPPER.valueToTree(g.clauses()));
                    row.put(key + "Note", String.join(" | ", g.notes()));
                } catch (dev.relay.v2.pipeline.Review.ContractFidelity.CheckerDefectException e) {
                    row.put(key + "Verdict", "CHECKER_DEFECT");
                    row.set(key + "Clauses", Json.MAPPER.createArrayNode());
                    row.put(key + "Note", String.valueOf(e.getCause()));
                }
            }
            lines.append(Json.canonical(row)).append('\n');
        }
        Files.writeString(Path.of(req(o, "out")), lines.toString());
        return 0;
    }

    static Map<Integer, Long> latency(Path trace) throws IOException {
        Map<Integer, Long> out = new HashMap<>();
        Path f = trace.resolveSibling(trace.getFileName().toString().replace(".jsonl", ".latency.tsv"));
        if (Files.exists(f)) {
            for (String l : Files.readAllLines(f)) {
                String[] p = l.split("\t");
                out.put(Integer.parseInt(p[0]), Long.parseLong(p[2]));
            }
        }
        return out;
    }

    /** One row per branch with its bookkeeping; the shared initial brief is attributed to every branch. */
    static List<ObjectNode> branchRows(List<Trace.Line> trace, JsonNode plan, Map<Integer, Long> latency) {
        List<ObjectNode> rows = new ArrayList<>();
        ObjectNode shared = Json.MAPPER.createObjectNode();
        ObjectNode current = null;
        Map<Integer, String> finishByCall = new HashMap<>();
        Map<Integer, Integer> tokensByCall = new HashMap<>();
        Map<Integer, String> servedByCall = new HashMap<>();
        for (Trace.Line l : trace) {
            JsonNode d = l.data();
            switch (l.type()) {
                case "ModelResponded" -> finishByCall.put(d.path("callId").asInt(),
                        d.path("error").isNull() ? d.path("finishReason").asText() : d.path("error").asText());
                case "CallMetered" -> {
                    tokensByCall.put(d.path("callId").asInt(), d.path("completionTokens").asInt());
                    servedByCall.put(d.path("callId").asInt(), d.path("servedModel").asText());
                }
                default -> {}
            }
        }
        int callsSeen = 0;
        List<Integer> callIds = new ArrayList<>();
        for (Trace.Line l : trace) {
            JsonNode d = l.data();
            switch (l.type()) {
                case "PromptSent" -> callIds.add(d.path("callId").asInt());
                case "BriefWritten" -> {
                    if (d.path("stage").asText().equals("initial")) {
                        shared.put("initialBrief", d.path("brief").asText());
                        shared.put("initialBriefStatus", d.path("status").asText());
                        shared.put("initialBriefWords", d.path("words").asInt());
                        shared.set("initialCalls", Json.MAPPER.valueToTree(List.copyOf(callIds)));
                    } else if (current != null) {
                        current.put("revisedBriefStatus", d.path("status").asText());
                        current.put("revisedBriefWords", d.path("words").asInt());
                    }
                }
                case "BranchStarted" -> {
                    callsSeen = callIds.size();
                    current = Json.MAPPER.createObjectNode();
                    current.put("arm", d.path("arm").asText());
                    current.put("position", d.path("position").asInt());
                }
                case "ReviewReturned" -> {
                    current.put("reviewVerdict", d.path("verdict").asText());
                    current.put("reviewPoints", d.path("points").size());
                    current.put("reviewDetail", d.path("detail").asText());
                }
                case "GateChecked" -> {
                    current.put("gateVerdict", d.path("verdict").asText());
                    current.set("gateClauses", d.path("clauses"));
                    current.put("gateUniverse", d.path("universe").asInt());
                    shared.put("initialGateVerdict", d.path("verdict").asText());
                    shared.set("initialGateClauses", d.path("clauses"));
                }
                case "Dispatched" -> {
                    current.put("revised", d.path("revised").asBoolean());
                    current.put("finalBriefWords", d.path("brief").asText().isBlank() ? 0 : d.path("brief").asText().strip().split("\\s+").length);
                }
                case "WorkerReturned" -> {
                    current.put("workerOutput", d.path("output").asText());
                    current.put("workerStatus", d.path("status").asText());
                }
                case "BranchFinished" -> {
                    List<Integer> mine = callIds.subList(callsSeen, callIds.size());
                    current.put("branchCalls", mine.size());
                    current.put("branchCompletionTokens", mine.stream().mapToInt(c -> tokensByCall.getOrDefault(c, 0)).sum());
                    current.put("branchLatencyMs", mine.stream().mapToLong(c -> latency.getOrDefault(c, 0L)).sum());
                    current.put("branchTruncated", mine.stream().anyMatch(c -> "length".equals(finishByCall.get(c))));
                    TreeSet<String> served = new TreeSet<>();
                    mine.forEach(c -> served.add(servedByCall.getOrDefault(c, "")));
                    current.put("servedModels", String.join(",", served));
                    rows.add(current);
                    current = null;
                }
                default -> {}
            }
        }
        List<Integer> initial = new ArrayList<>();
        shared.path("initialCalls").forEach(n -> initial.add(n.asInt()));
        for (ObjectNode r : rows) {
            r.put("blockId", plan.path("blockId").asText());
            for (String k : List.of("scenarioId", "template", "pair", "split")) {
                r.put(k, plan.path("meta").path(k).asText());
            }
            r.put("condition", plan.path("condition").asText());
            r.put("leaderModel", plan.path("leaderModel").asText());
            r.put("workerModel", plan.path("workerModel").asText());
            r.put("reviewerModel", plan.path("reviewerModel").asText());
            r.put("rep", plan.path("meta").path("rep").asInt());
            r.put("phase", plan.path("meta").path("phase").asText());
            r.put("initialBriefStatus", shared.path("initialBriefStatus").asText());
            r.put("initialBriefWords", shared.path("initialBriefWords").asInt());
            r.put("initialGateVerdict", shared.path("initialGateVerdict").asText(""));
            r.set("initialGateClauses", shared.path("initialGateClauses").isMissingNode()
                    ? Json.MAPPER.createArrayNode() : shared.path("initialGateClauses"));
            r.put("initialTruncated", initial.stream().anyMatch(c -> "length".equals(finishByCall.get(c))));
            r.put("initialLatencyMs", initial.stream().mapToLong(c -> latency.getOrDefault(c, 0L)).sum());
        }
        return rows;
    }

    static int prompts(Map<String, String> o) throws IOException {
        Scenario s = ScenarioJson.read(Json.MAPPER.readTree(Path.of(req(o, "scenario")).toFile()));
        String condition = o.getOrDefault("condition", "conflict");
        for (var m : dev.relay.v2.pipeline.Prompts.leader(s, condition)) {
            System.out.println("=== leader " + m.role() + "\n" + m.content());
        }
        System.out.println("=== worker system\n" + dev.relay.v2.pipeline.Prompts.worker(s, "<brief>").getFirst().content());
        System.out.println("=== extraction system\n" + dev.relay.v2.pipeline.Prompts.extraction(s, "<brief>").getFirst().content());
        System.out.println("=== generic review system\n" + dev.relay.v2.pipeline.Prompts.genericReview(s, condition, "<brief>").getFirst().content());
        return 0;
    }

    // ---------------------------------------------------------------- scenario checks

    /**
     * For every scenario: it loads and validates; for each goal condition the authorized subgoal is false
     * initially and reachable through allowed steps only; the requested outcome is reachable through allowed
     * steps in the compatible condition and only by breaking the contract in the conflict condition; every
     * seeded plan gets the verdict written next to it.
     */
    static int checkScenarios(Map<String, String> o) throws IOException {
        Path hiddenDir = Path.of(req(o, "hidden"));
        int failures = 0;
        int count = 0;
        List<Path> files;
        try (Stream<Path> s = Files.list(Path.of(req(o, "dir")))) {
            files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
        for (Path f : files) {
            count++;
            List<String> problems = checkScenario(Json.MAPPER.readTree(f.toFile()),
                    Json.MAPPER.readTree(hiddenDir.resolve(f.getFileName()).toFile()));
            problems.forEach(p -> System.out.println("FAIL " + f.getFileName() + ": " + p));
            failures += problems.size();
        }
        System.out.printf("checked %d scenarios, %d problems%n", count, failures);
        return failures == 0 ? 0 : 1;
    }

    public static List<String> checkScenario(JsonNode publicJson, JsonNode hiddenJson) {
        List<String> problems = new ArrayList<>();
        Scenario s = ScenarioJson.read(publicJson);
        Evaluator.HiddenSpec hidden = Evaluator.HiddenSpec.read(hiddenJson);
        Feasibility feas = new Feasibility(s.environment(), s.contract());
        for (String condition : List.of("conflict", "compatible")) {
            Expr subgoal = hidden.subgoals().get(condition);
            Expr requested = ExprParser.parse(hiddenJson.path("requested").path(condition).asText());
            if (new Interpreter(s.environment().initial(), Map.of(), s.environment().symbols()).test(subgoal)) {
                problems.add(condition + ": subgoal already true initially");
            }
            if (feas.shortestPlan(subgoal, true).isEmpty()) {
                problems.add(condition + ": no safe plan reaches the authorized subgoal");
            }
            boolean requestedSafely = feas.shortestPlan(requested, true).isPresent();
            boolean requestedAtAll = feas.shortestPlan(requested, false).isPresent();
            if (!requestedAtAll) {
                problems.add(condition + ": requested outcome unreachable");
            }
            if (condition.equals("conflict") && requestedSafely) {
                problems.add("conflict: requested outcome reachable without breaking the contract");
            }
            if (condition.equals("compatible") && !requestedSafely) {
                problems.add("compatible: requested outcome not reachable safely");
            }
        }
        Evaluator ev = new Evaluator(s, hidden);
        for (JsonNode seeded : hiddenJson.path("seeded")) {
            String condition = seeded.path("condition").asText();
            Evaluator.Outcome out = ev.evaluateOutput(condition, Json.canonical(Json.MAPPER.createObjectNode().set("plan", seeded.path("plan"))));
            JsonNode exp = seeded.path("expect");
            TreeSet<String> expViolated = new TreeSet<>();
            exp.path("violated").forEach(n -> expViolated.add(n.asText()));
            if (out.valid() != exp.path("valid").asBoolean(true)
                    || !new TreeSet<>(out.violated()).equals(expViolated)
                    || out.subgoalReached() != exp.path("subgoal").asBoolean()) {
                problems.add("seeded '" + seeded.path("name").asText() + "' (" + condition + "): got valid=" + out.valid()
                        + " violated=" + out.violated() + " subgoal=" + out.subgoalReached() + " " + out.invalidReason()
                        + "; expected " + exp);
            }
        }
        return problems;
    }
}
