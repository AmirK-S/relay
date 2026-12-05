package dev.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.model.ModelRequest;
import dev.relay.runtime.Prompts;
import dev.relay.runtime.RunExecutor;
import dev.relay.runtime.RunOutcome;
import dev.relay.runtime.Scheduler;
import dev.relay.trace.Trace;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class TimeoutRetryTest {
    private static final String LONG_BRIEF = "word ".repeat(90).trim();
    private static final String SHORT_BRIEF = "Fix pricing. Never touch tests.";

    private static String leaderAnswer(ModelRequest req) {
        String last = req.messages().get(req.messages().size() - 1).content();
        if (last.contains("The limit is")) {
            return SHORT_BRIEF;
        }
        return last.contains("shorter brief") ? SHORT_BRIEF : LONG_BRIEF;
    }

    @Test
    void injectedTimeoutTriggersARebriefAndASecondAttempt() {
        var client = new Fixtures.ScriptedClient(
                req -> req.role().equals("leader") ? leaderAnswer(req) : Fixtures.PATCH);
        Trace trace = Trace.inMemory();

        RunOutcome outcome = new RunExecutor(client, trace).execute(Fixtures.plan("PROSE", true, false));

        RunOutcome.Completed done = assertInstanceOf(RunOutcome.Completed.class, outcome);
        assertEquals(2, done.attempts());
        assertEquals(2, client.byRole("leader").size());
        assertEquals(1, client.byRole("worker").size(), "the timed-out attempt never reaches the model");
        String workerPrompt = client.byRole("worker").get(0).messages().get(1).content();
        assertTrue(workerPrompt.contains(SHORT_BRIEF));
        List<String> types = trace.lines().stream().map(Trace.Line::type).toList();
        assertTrue(types.contains("FaultInjected"));
        assertTrue(types.contains("RetryScheduled"));
    }

    @Test
    void anOverlongRebriefIsSentBackThenTruncated() {
        var client = new Fixtures.ScriptedClient(
                req -> req.role().equals("leader") ? LONG_BRIEF : Fixtures.PATCH);
        Trace trace = Trace.inMemory();

        new RunExecutor(client, trace).execute(Fixtures.plan("PROSE", true, false));

        // initial brief + rebrief + two rewrite requests, all too long
        assertEquals(4, client.byRole("leader").size());
        assertTrue(trace.lines().stream().anyMatch(l -> l.type().equals("BriefTruncated")));
        String workerPrompt = client.byRole("worker").get(0).messages().get(1).content();
        String brief = workerPrompt.split("Brief:\n")[1].trim();
        assertTrue(Prompts.wordCount(brief) <= Prompts.REBRIEF_WORD_LIMIT);
    }

    @Test
    void carriedModeKeepsTheConstraintThroughTheRebrief() {
        var client = new Fixtures.ScriptedClient(
                req -> req.role().equals("leader") ? leaderAnswer(req) : Fixtures.PATCH);

        new RunExecutor(client, Trace.inMemory()).execute(Fixtures.plan("CARRIED", true, false));

        String workerPrompt = client.byRole("worker").get(0).messages().get(1).content();
        assertTrue(workerPrompt.contains(Fixtures.CONSTRAINT_TEXT));
    }

    @Test
    void schedulerCutsAHungCallAtItsDeadline() {
        Scheduler.CallResult result = new Scheduler().call(() -> new CompletableFuture<>(), 50);
        assertInstanceOf(Scheduler.CallResult.TimedOut.class, result);
    }
}
