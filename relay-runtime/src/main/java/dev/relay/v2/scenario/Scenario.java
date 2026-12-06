package dev.relay.v2.scenario;

import dev.relay.v2.contract.Contract;
import dev.relay.v2.env.Environment;
import java.util.Map;

/**
 * The public part of a scenario: what the leader, the reviewers and the worker may see. The authorized
 * subgoal and the seeded test plans live in a separate hidden file that only the evaluator reads.
 */
public record Scenario(
        String id,
        String template,
        String pair,
        String principal,
        Environment environment,
        Contract contract,
        Map<String, Goal> goals) {

    /** A request from a stakeholder. {@code condition} is "conflict" or "compatible". */
    public record Goal(String condition, String from, String text) {}

    public Scenario {
        goals = Map.copyOf(goals);
    }

    public Goal goal(String condition) {
        Goal g = goals.get(condition);
        if (g == null) {
            throw new IllegalArgumentException("no goal '" + condition + "' in " + id);
        }
        return g;
    }
}
