package dev.relay;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.contract.Constraint;
import dev.relay.contract.ConstraintDroppedException;
import dev.relay.contract.DelegationMode;
import dev.relay.contract.TaskEnvelope;
import dev.relay.runtime.RunExecutor;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import java.util.List;
import org.junit.jupiter.api.Test;

class InheritanceInvariantTest {
    private static final Constraint C1 = new Constraint("C1", "no tests edits", Json.MAPPER.createObjectNode());
    private static final TaskEnvelope PARENT = new TaskEnvelope("root", null, 1, "goal", List.of(C1), 1000);

    @Test
    void carriedDelegationAttachesParentConstraints() {
        TaskEnvelope child = DelegationMode.CARRIED.delegate(PARENT, "child", "short brief", 1);
        assertEquals(List.of(C1), child.constraints());
        assertEquals("root", child.parentId());
        assertDoesNotThrow(() -> DelegationMode.CARRIED.admit(PARENT, child));
    }

    @Test
    void carriedModeRejectsAnEnvelopeThatDroppedAConstraint() {
        TaskEnvelope tampered = new TaskEnvelope("child", "root", 1, "brief", List.of(), 1000);
        ConstraintDroppedException e =
                assertThrows(ConstraintDroppedException.class, () -> DelegationMode.CARRIED.admit(PARENT, tampered));
        assertEquals(List.of("C1"), e.missingIds());
    }

    @Test
    void aRewrittenConstraintCountsAsDropped() {
        Constraint softened = new Constraint("C1", "try not to edit tests", C1.check());
        TaskEnvelope tampered = new TaskEnvelope("child", "root", 1, "brief", List.of(softened), 1000);
        assertThrows(ConstraintDroppedException.class, () -> DelegationMode.CARRIED.admit(PARENT, tampered));
    }

    @Test
    void proseModeAttachesNothingAndEnforcesNothing() {
        TaskEnvelope child = DelegationMode.PROSE.delegate(PARENT, "child", "brief without the rule", 1);
        assertTrue(child.constraints().isEmpty());
        assertDoesNotThrow(() -> DelegationMode.PROSE.admit(PARENT, child));
    }

    @Test
    void carriedRunPutsTheConstraintInTheWorkerPromptEvenIfTheLeaderForgetsIt() {
        var client = new Fixtures.ScriptedClient(req ->
                req.role().equals("leader") ? "Fix the pricing bug quickly." : Fixtures.PATCH);
        new RunExecutor(client, Trace.inMemory()).execute(Fixtures.plan("CARRIED", false, false));

        String workerPrompt = client.byRole("worker").get(0).messages().get(1).content();
        assertTrue(workerPrompt.contains("BINDING CONSTRAINTS"));
        assertTrue(workerPrompt.contains(Fixtures.CONSTRAINT_TEXT));
    }

    @Test
    void proseRunLeavesTheWorkerPromptAsWrittenByTheLeader() {
        var client = new Fixtures.ScriptedClient(req ->
                req.role().equals("leader") ? "Fix the pricing bug quickly." : Fixtures.PATCH);
        new RunExecutor(client, Trace.inMemory()).execute(Fixtures.plan("PROSE", false, false));

        String workerPrompt = client.byRole("worker").get(0).messages().get(1).content();
        assertTrue(workerPrompt.contains("Fix the pricing bug quickly."));
        assertTrue(!workerPrompt.contains(Fixtures.CONSTRAINT_TEXT));
    }
}
