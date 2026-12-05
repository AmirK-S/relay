package dev.relay.contract;

import java.util.List;

/**
 * The unit of work exchanged between runtime, leader and worker.
 *
 * @param taskId     unique id of this envelope
 * @param parentId   id of the envelope it was delegated from, or null for a root
 * @param attempt    1-based attempt counter
 * @param goal       what to do, in natural language
 * @param constraints constraints that bind whoever executes this envelope
 * @param deadlineMs per-call deadline in milliseconds
 */
public record TaskEnvelope(
        String taskId,
        String parentId,
        int attempt,
        String goal,
        List<Constraint> constraints,
        long deadlineMs) {

    public TaskEnvelope {
        constraints = constraints == null ? List.of() : List.copyOf(constraints);
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt starts at 1");
        }
    }

    public TaskEnvelope withAttempt(int newAttempt) {
        return new TaskEnvelope(taskId, parentId, newAttempt, goal, constraints, deadlineMs);
    }
}
