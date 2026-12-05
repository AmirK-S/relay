package dev.relay.cli;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.model.HttpModelClient;
import dev.relay.model.ModelClient;
import dev.relay.runtime.Replayer;
import dev.relay.runtime.RunExecutor;
import dev.relay.runtime.RunOutcome;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * relay run        --plan plan.jsonl --out traces/ [--parallel 6] [--max-calls 1500]
 * relay replay     --trace run.jsonl
 * relay replay-all --dir traces/ [--out hashes.tsv]
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage();
            return;
        }
        Map<String, String> options = parseOptions(args);
        int code = switch (args[0]) {
            case "run" -> run(options);
            case "replay" -> replayOne(options);
            case "replay-all" -> replayAll(options);
            default -> {
                usage();
                yield 2;
            }
        };
        System.exit(code);
    }

    private static int run(Map<String, String> options) throws Exception {
        Path planFile = Path.of(required(options, "plan"));
        Path outDir = Path.of(required(options, "out"));
        int parallel = Integer.parseInt(options.getOrDefault("parallel", "6"));
        int maxCalls = Integer.parseInt(options.getOrDefault("max-calls", "1500"));
        Files.createDirectories(outDir);

        List<JsonNode> plans = new ArrayList<>();
        for (String line : Files.readAllLines(planFile)) {
            if (!line.isBlank()) {
                plans.add(Json.MAPPER.readTree(line));
            }
        }
        AtomicInteger calls = new AtomicInteger();
        ModelClient live = HttpModelClient.fromEnvironment(Duration.ofMinutes(6));
        ModelClient counted = request -> {
            calls.incrementAndGet();
            return live.complete(request);
        };

        ExecutorService pool = Executors.newFixedThreadPool(parallel);
        List<Future<?>> futures = new ArrayList<>();
        AtomicInteger skippedForBudget = new AtomicInteger();
        for (JsonNode plan : plans) {
            futures.add(pool.submit(() -> {
                String runId = plan.get("runId").asText();
                Path file = outDir.resolve(runId + ".jsonl");
                if (isComplete(file)) {
                    return;
                }
                if (calls.get() >= maxCalls) {
                    skippedForBudget.incrementAndGet();
                    return;
                }
                try {
                    Files.deleteIfExists(file);
                    RunOutcome outcome = new RunExecutor(counted, Trace.toFile(file)).execute(plan);
                    String status = outcome instanceof RunOutcome.Failed f ? "failed:" + f.reason() : "ok";
                    System.out.printf("%s %s calls=%d%n", runId, status, calls.get());
                } catch (IOException | RuntimeException e) {
                    System.out.printf("%s CRASHED %s%n", runId, e);
                }
            }));
        }
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        System.out.printf("done: %d model calls, %d runs skipped for call budget%n", calls.get(), skippedForBudget.get());
        return skippedForBudget.get() == 0 ? 0 : 3;
    }

    private static boolean isComplete(Path file) {
        if (!Files.exists(file)) {
            return false;
        }
        try {
            List<Trace.Line> lines = TraceReader.read(file);
            return lines.get(lines.size() - 1).type().equals("FinalOutput");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static int replayOne(Map<String, String> options) throws IOException {
        Replayer.Result result = Replayer.replay(Path.of(required(options, "trace")));
        System.out.printf("%s %s %s%n", result.identical() ? "OK" : "MISMATCH", result.replayedHash(), result.message());
        return result.identical() ? 0 : 1;
    }

    private static int replayAll(Map<String, String> options) throws IOException {
        Path dir = Path.of(required(options, "dir"));
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
        StringBuilder tsv = new StringBuilder();
        int bad = 0;
        for (Path file : files) {
            Replayer.Result r = Replayer.replay(file);
            String name = file.getFileName().toString().replace(".jsonl", "");
            tsv.append(name).append('\t').append(r.replayedHash()).append('\n');
            if (!r.identical()) {
                bad++;
                System.out.println("MISMATCH " + name + " " + r.message());
            }
        }
        if (options.containsKey("out")) {
            Files.writeString(Path.of(options.get("out")), tsv.toString());
        }
        System.out.printf("replayed %d traces, %d mismatches%n", files.size(), bad);
        return bad == 0 ? 0 : 1;
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) {
            options.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        }
        return options;
    }

    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null) {
            throw new IllegalArgumentException("missing --" + name);
        }
        return value;
    }

    private static void usage() {
        System.err.println("usage: relay run --plan F --out DIR | relay replay --trace F | relay replay-all --dir DIR [--out F]");
    }
}
