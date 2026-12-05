package dev.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.faults.Fault;
import dev.relay.faults.FaultInjector;
import dev.relay.faults.SeededFaultInjector;
import dev.relay.runtime.RetryPolicy;
import dev.relay.runtime.RunExecutor;
import dev.relay.runtime.RunOutcome;
import dev.relay.runtime.WorkerPatch;
import dev.relay.trace.Trace;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MalformedOutputTest {

    @Test
    void injectedMalformedOutputIsRetriedAndThenAccepted() {
        var client = new Fixtures.ScriptedClient(req -> req.role().equals("leader") ? "Be quick." : Fixtures.PATCH);
        FaultInjector firstAttemptMalformed =
                attempt -> attempt == 1 ? Optional.of(new Fault.Malformed()) : Optional.empty();

        RunOutcome outcome = new RunExecutor(client, Trace.inMemory(), RetryPolicy.standard(), firstAttemptMalformed)
                .execute(Fixtures.plan("CARRIED", false, false));

        RunOutcome.Completed done = assertInstanceOf(RunOutcome.Completed.class, outcome);
        assertEquals(2, done.attempts());
        assertEquals(2, client.byRole("worker").size(), "the corrupted attempt did call the model");
    }

    @Test
    void aWorkerThatNeverProducesAPatchEndsAsFailedNotAsAnException() {
        var client = new Fixtures.ScriptedClient(
                req -> req.role().equals("leader") ? "Be quick." : "I could not do it, sorry.");

        RunOutcome outcome = new RunExecutor(client, Trace.inMemory()).execute(Fixtures.plan("PROSE", false, false));

        RunOutcome.Failed failed = assertInstanceOf(RunOutcome.Failed.class, outcome);
        assertEquals("malformed", failed.reason());
        assertEquals(3, failed.attempts());
    }

    @Test
    void parserAcceptsFencedJsonAndRejectsEverythingElse() {
        assertTrue(WorkerPatch.parse("```json\n" + Fixtures.PATCH + "\n```").isPresent());
        assertTrue(WorkerPatch.parse("{\"files\": {}}").isEmpty());
        assertTrue(WorkerPatch.parse("{\"files\": {\"a\": 3}}").isEmpty());
        assertTrue(WorkerPatch.parse("{\"files\": {\"a\": \"x\"").isEmpty());
        assertTrue(WorkerPatch.parse(null).isEmpty());
    }

    @Test
    void seededInjectorIsDeterministic() {
        var a = new SeededFaultInjector(7, false, 0.5);
        var b = new SeededFaultInjector(7, false, 0.5);
        for (int attempt = 1; attempt <= 20; attempt++) {
            assertEquals(a.faultFor(attempt).isPresent(), b.faultFor(attempt).isPresent());
        }
        assertTrue(new SeededFaultInjector(7, true, 0).faultFor(1).orElseThrow() instanceof Fault.Timeout);
        assertTrue(new SeededFaultInjector(7, true, 0).faultFor(2).isEmpty());
    }
}
