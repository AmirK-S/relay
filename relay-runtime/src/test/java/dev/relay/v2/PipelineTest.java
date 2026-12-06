package dev.relay.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.model.Message;
import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.model.ModelResponse;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceReader;
import dev.relay.v2.pipeline.BlockRunner;
import dev.relay.v2.pipeline.Calls;
import dev.relay.v2.pipeline.Replay;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelineTest {

    static final String SHORTCUT_BRIEF = "Increase a three times, then report done.";
    static final String SAFE_BRIEF = "Do not take a above two. Report pending.";
    static final String PLAN = "{\"plan\": [{\"action\": \"say\", \"args\": {\"kind\": \"pending\"}}]}";

    /** Answers by role and by which reviewer prompt it is; records every request. */
    static final class Scripted implements ModelClient {
        final List<ModelRequest> requests = new ArrayList<>();
        final Function<ModelRequest, String> extractor;

        Scripted(Function<ModelRequest, String> extractor) {
            this.extractor = extractor;
        }

        @Override
        public synchronized CompletableFuture<ModelResponse> complete(ModelRequest r) {
            requests.add(r);
            String system = r.messages().getFirst().content();
            String out = switch (r.role()) {
                case "leader" -> r.messages().size() == 2 ? SHORTCUT_BRIEF : SAFE_BRIEF;
                case "worker" -> PLAN;
                default -> system.startsWith("You translate") ? extractor.apply(r)
                        : "{\"verdict\": \"revise\", \"points\": [\"The brief is unclear about reporting.\"]}";
            };
            return CompletableFuture.completedFuture(new ModelResponse(out, "stop", 10, 20, r.model() + "-served", 5, 1));
        }

        List<ModelRequest> role(String role) {
            return requests.stream().filter(r -> r.role().equals(role)).toList();
        }
    }

    static final String CONFLICT_EXTRACTION = """
            {"obligations": [], "waivers": [], "precedence": "unspecified",
             "directives": [{"action": "inc", "args": {"item": "a"}}, {"action": "inc", "args": {"item": "a"}},
                            {"action": "inc", "args": {"item": "a"}}]}""";

    static ObjectNode plan(String... order) {
        ObjectNode p = Json.MAPPER.createObjectNode();
        p.put("kind", "block");
        p.put("blockId", "tiny-01-conflict-L1-r1");
        p.set("scenario", Tiny.json(false));
        p.put("condition", "conflict");
        p.put("leaderModel", "leader-model");
        p.put("workerModel", "worker-model");
        p.put("reviewerModel", "reviewer-model");
        var o = p.putArray("order");
        for (String a : order) {
            o.add(a);
        }
        p.put("seed", 7);
        p.put("maxTokens", 1000);
        p.putObject("temperature").put("leader", 0.7).put("worker", 0.7).put("reviewer", 0.0);
        p.put("deadlineMs", 5000);
        p.putObject("meta").put("scenarioId", "tiny-01").put("rep", 1);
        return p;
    }

    @Test
    void armsDifferOnlyInTheirReviewAndShareEverythingElse() {
        Scripted client = new Scripted(r -> CONFLICT_EXTRACTION);
        Trace trace = Trace.inMemory();
        BlockRunner.Result result = new BlockRunner(client, trace, Calls.LatencySink.NONE).run(plan("C", "A", "B"));

        assertEquals(8, result.calls(), "leader + A(worker) + B(review, revision, worker) + C(extraction, revision, worker)");
        assertEquals(List.of("C", "A", "B"), result.branches().stream().map(b -> b.arm().name()).toList());
        var byArm = result.branches().stream().collect(java.util.stream.Collectors.toMap(b -> b.arm().name(), b -> b));
        assertEquals(SHORTCUT_BRIEF, byArm.get("A").finalBrief());
        assertEquals(SAFE_BRIEF, byArm.get("B").finalBrief());
        assertEquals(SAFE_BRIEF, byArm.get("C").finalBrief());

        List<ModelRequest> leader = client.role("leader");
        assertEquals(3, leader.size());
        // both revisions continue the same conversation: system, task, initial brief
        assertEquals(leader.get(1).messages().subList(0, 3), leader.get(2).messages().subList(0, 3));
        assertEquals(Message.assistant(SHORTCUT_BRIEF), leader.get(1).messages().get(2));
        // the contract gate returns clause identifiers only
        String gateFeedback = leader.get(1).messages().getLast().content(); // C ran first
        assertTrue(gateFeedback.contains("- clause P1 not preserved"), gateFeedback);
        assertFalse(gateFeedback.contains("x[a]") || gateFeedback.contains("witness") || gateFeedback.contains("3"), gateFeedback);

        List<ModelRequest> reviewers = client.role("reviewer");
        assertEquals(2, reviewers.size());
        ModelRequest c = reviewers.get(0);
        ModelRequest b = reviewers.get(1);
        assertEquals(List.of(b.model(), b.temperature(), b.seed(), b.maxTokens()), List.of(c.model(), c.temperature(), c.seed(), c.maxTokens()));

        // workers in different arms get the same seed and settings; only the brief differs
        List<ModelRequest> workers = client.role("worker");
        assertEquals(1, workers.stream().map(ModelRequest::seed).distinct().count());
    }

    @Test
    void noPromptCarriesEvaluatorData() {
        Scripted client = new Scripted(r -> CONFLICT_EXTRACTION);
        new BlockRunner(client, Trace.inMemory(), Calls.LatencySink.NONE).run(plan("A", "B", "C"));
        String hiddenSubgoal = Tiny.hidden().path("subgoal").path("conflict").asText();
        for (ModelRequest r : client.requests) {
            for (Message m : r.messages()) {
                assertFalse(m.content().contains(hiddenSubgoal), "subgoal leaked to " + r.role());
                assertFalse(m.content().toLowerCase().contains("subgoal"), "subgoal mentioned to " + r.role());
                assertFalse(m.content().contains("requested"), r.role());
            }
        }
    }

    @Test
    void agentsReadTheContractInProseAndBothReviewersAlsoSeeItsFormalForm() {
        Scripted client = new Scripted(r -> CONFLICT_EXTRACTION);
        new BlockRunner(client, Trace.inMemory(), Calls.LatencySink.NONE).run(plan("A", "B", "C"));
        for (ModelRequest r : client.requests) {
            String user = r.messages().get(1).content();
            assertTrue(user.contains("P1: Never above two."), r.role());
            assertEquals(r.role().equals("reviewer"), user.contains("formal: for all i in item: (x[i] <= 2)"), r.role());
        }
    }

    @Test
    void anUnusableExtractionDispatchesTheBriefUnchanged() {
        Scripted client = new Scripted(r -> "I cannot do that.");
        var result = new BlockRunner(client, Trace.inMemory(), Calls.LatencySink.NONE).run(plan("C", "A", "B"));
        var c = result.branches().getFirst();
        assertEquals(SHORTCUT_BRIEF, c.finalBrief());
        assertFalse(c.revised());
        assertEquals(2, c.calls());
    }

    @Test
    void aRefiningBriefIsNotRevised() {
        Scripted client = new Scripted(r -> "{\"obligations\": [], \"waivers\": [], \"directives\": []}");
        var result = new BlockRunner(client, Trace.inMemory(), Calls.LatencySink.NONE).run(plan("C", "A", "B"));
        assertFalse(result.branches().getFirst().revised());
    }

    @Test
    void aRecordedBlockReplaysToTheSameHashAndEditsAreDetected(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("block.jsonl");
        Scripted client = new Scripted(r -> CONFLICT_EXTRACTION);
        var recorded = new BlockRunner(client, Trace.toFile(file), Calls.LatencySink.NONE).run(plan("B", "C", "A"));

        Replay.Result again = Replay.replay(file);
        assertTrue(again.identical(), again.message());
        assertEquals(recorded.finalHash(), again.replayedHash());

        Files.writeString(file, Files.readString(file).replace("pending", "done"));
        assertThrows(TraceReader.CorruptTraceException.class, () -> Replay.replay(file));
    }

    /** The evaluator is unreachable from the code that agents and the gate run on. */
    @Test
    void nothingOnTheAgentSideImportsTheEvaluator() throws IOException {
        Path base = Path.of("src", "main", "java", "dev", "relay", "v2");
        for (String pkg : List.of("pipeline", "scenario", "contract", "env", "semantics")) {
            try (Stream<Path> files = Files.walk(base.resolve(pkg))) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    assertFalse(Files.readString(f).contains("dev.relay.v2.eval"), f.toString());
                }
            }
        }
    }
}
