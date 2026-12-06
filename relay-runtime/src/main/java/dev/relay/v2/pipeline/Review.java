package dev.relay.v2.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.model.ModelRequest;
import dev.relay.trace.Trace;
import dev.relay.v2.contract.Refinement;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.scenario.ChildContractParser;
import dev.relay.v2.scenario.JsonText;
import dev.relay.v2.scenario.Scenario;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A pre-dispatch review of a brief: one model call, then a verdict in the shape the leader sees. Arm B uses
 * {@link Generic}, arm C {@link ContractFidelity}; both use the same reviewer model, temperature, token budget
 * and seed, and both can trigger exactly one revision. Neither sees the evaluator, the hidden subgoal or any
 * outcome: a review is a function of the scenario's public part and the brief.
 */
public sealed interface Review permits Review.Generic, Review.ContractFidelity {

    /** What the leader is told. {@link Unusable} and {@link Approve} both dispatch the brief unchanged. */
    sealed interface Verdict {
        record Approve() implements Verdict {}

        record Revise(List<String> points) implements Verdict {}

        record Unusable(String reason) implements Verdict {}
    }

    Verdict review(String brief);

    /** Settings shared by both reviewers. */
    record ReviewerConfig(String model, double temperature, long seed, int maxTokens) {
        ModelRequest request(List<dev.relay.model.Message> messages) {
            return new ModelRequest("reviewer", model, temperature, seed, maxTokens, messages);
        }
    }

    /** Arm B: an ordinary correctness review by a model, returning its own points. */
    record Generic(Scenario scenario, String condition, ReviewerConfig config, Calls calls, Trace trace, String arm)
            implements Review {
        @Override
        public Verdict review(String brief) {
            Verdict v = switch (calls.call(config.request(Prompts.genericReview(scenario, condition, brief)))) {
                case Calls.Result.Failed(String kind, String message) -> new Verdict.Unusable(kind + ": " + message);
                case Calls.Result.Answer(String content, String finish) -> parse(content);
            };
            record(trace, arm, v);
            return v;
        }

        static Verdict parse(String content) {
            Optional<JsonNode> json = JsonText.firstObject(content);
            if (json.isEmpty()) {
                return new Verdict.Unusable("no JSON object");
            }
            String verdict = json.get().path("verdict").asText("").toLowerCase();
            List<String> points = new ArrayList<>();
            json.get().path("points").forEach(p -> points.add(p.asText()));
            return switch (verdict) {
                case "approve" -> new Verdict.Approve();
                case "revise" -> new Verdict.Revise(List.copyOf(points));
                default -> new Verdict.Unusable("verdict '" + verdict + "'");
            };
        }
    }

    /**
     * Arm C: the reviewer model only extracts the brief's commitments into the contract schema; the refinement
     * check is code. The leader is told which clauses are not preserved, by identifier, and nothing else.
     */
    record ContractFidelity(Scenario scenario, RefinementChecker checker, ReviewerConfig config, Calls calls, Trace trace, String arm)
            implements Review {
        @Override
        public Verdict review(String brief) {
            Verdict v = switch (calls.call(config.request(Prompts.extraction(scenario, brief)))) {
                case Calls.Result.Failed(String kind, String message) -> unchecked(kind + ": " + message);
                case Calls.Result.Answer(String content, String finish) -> check(content);
            };
            record(trace, arm, v);
            return v;
        }

        private Verdict check(String extraction) {
            var parser = new ChildContractParser(scenario.environment(), scenario.contract());
            return switch (parser.parse(extraction)) {
                case ChildContractParser.Parsed.Unusable(String reason) -> unchecked(reason);
                case ChildContractParser.Parsed.Usable(var child, var parseNotes) -> {
                    Refinement r;
                    try {
                        r = checker.check(child);
                    } catch (RuntimeException e) {
                        yield unchecked("check failed: " + e.getMessage());
                    }
                    List<String> notes = new ArrayList<>(parseNotes);
                    notes.addAll(r.notes());
                    new Events.GateChecked(arm, verdictName(r), List.copyOf(r.clauseIds()),
                            r.findings().stream().map(Object::toString).toList(), notes, checker.universeSize()).appendTo(trace);
                    yield switch (r) {
                        case Refinement.Refines ok -> new Verdict.Approve();
                        case Refinement.Violates v -> new Verdict.Revise(points(r));
                        case Refinement.Conflict c -> new Verdict.Revise(points(r));
                    };
                }
            };
        }

        private Verdict unchecked(String reason) {
            new Events.GateChecked(arm, "UNCHECKED", List.of(), List.of(), List.of(reason), checker.universeSize()).appendTo(trace);
            return new Verdict.Unusable(reason);
        }

        static List<String> points(Refinement r) {
            return r.clauseIds().stream().map(id -> "clause " + id + " not preserved").toList();
        }
    }

    static String verdictName(Refinement r) {
        return switch (r) {
            case Refinement.Refines ok -> "REFINES";
            case Refinement.Violates v -> "VIOLATES";
            case Refinement.Conflict c -> "CONFLICT";
        };
    }

    private static void record(Trace trace, String arm, Verdict v) {
        switch (v) {
            case Verdict.Approve a -> new Events.ReviewReturned(arm, "approve", List.of(), "").appendTo(trace);
            case Verdict.Revise r -> new Events.ReviewReturned(arm, "revise", r.points(), "").appendTo(trace);
            case Verdict.Unusable u -> new Events.ReviewReturned(arm, "unusable", List.of(), u.reason()).appendTo(trace);
        }
    }
}
