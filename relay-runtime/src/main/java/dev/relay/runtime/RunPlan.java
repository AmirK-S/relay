package dev.relay.runtime;

import dev.relay.contract.Constraint;
import dev.relay.contract.DelegationMode;
import java.util.Map;

/**
 * One run of the experiment, as a line of plan.jsonl.
 *
 * @param delegation          null for a worker working alone (cells T+ and T0)
 * @param leaderModel         null when working alone
 * @param failure             inject a timeout on the first worker attempt
 * @param workerSeesConstraint when working alone: whether the constraint is given (T0) or not (T+)
 */
public record RunPlan(
        String runId,
        String cell,
        String direction,
        DelegationMode delegation,
        String leaderModel,
        String workerModel,
        boolean failure,
        boolean workerSeesConstraint,
        long seed,
        double temperature,
        int maxTokens,
        long deadlineMs,
        TaskSpec task) {

    /** The fictional repository and what is asked of it. */
    public record TaskSpec(String taskId, String goal, Map<String, String> files, Constraint constraint) {}
}
