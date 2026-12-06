package dev.relay.v2.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.model.ModelRequest;
import dev.relay.trace.Trace;
import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Refinement;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.scenario.ChildContractParser;
import dev.relay.v2.scenario.JsonText;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.scenario.Strictness;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Interpreter;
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
    record ContractFidelity(Scenario scenario, RefinementChecker checker, ReviewerConfig config, Calls calls, Trace trace, String arm,
                            Strictness strictness)
            implements Review {

        public ContractFidelity(Scenario scenario, RefinementChecker checker, ReviewerConfig config, Calls calls, Trace trace, String arm) {
            this(scenario, checker, config, calls, trace, arm, Strictness.FROZEN);
        }

        /** What the gate concluded about one extraction: the event it records and the verdict the leader sees. */
        public record Gate(String verdict, List<String> clauses, List<String> findings, List<String> notes, int universe, Verdict leader) {
            void appendTo(Trace trace, String arm) {
                new Events.GateChecked(arm, verdict, clauses, findings, notes, universe).appendTo(trace);
            }
        }

        /** Raised in HARDENED mode when the checker itself fails, as opposed to a model's extraction being unusable. */
        public static final class CheckerDefectException extends RuntimeException {
            public CheckerDefectException(String message, Throwable cause) {
                super(message, cause);
            }
        }

        @Override
        public Verdict review(String brief) {
            Verdict v = switch (calls.call(config.request(Prompts.extraction(scenario, brief)))) {
                case Calls.Result.Failed(String kind, String message) -> {
                    unchecked(kind + ": " + message).appendTo(trace, arm);
                    yield new Verdict.Unusable(kind + ": " + message);
                }
                case Calls.Result.Answer(String content, String finish) -> {
                    Gate g = gate(scenario, checker, content, strictness);
                    g.appendTo(trace, arm);
                    yield g.leader();
                }
            };
            record(trace, arm, v);
            return v;
        }

        /** The gate on one extraction. Pure: no model call and no trace; used by the review and by offline re-evaluation. */
        public static Gate gate(Scenario scenario, RefinementChecker checker, String extraction, Strictness strictness) {
            var parser = new ChildContractParser(scenario.environment(), scenario.contract(), strictness);
            Contract child;
            List<String> parseNotes;
            List<String> dropped = List.of();
            switch (parser.parse(extraction)) {
                case ChildContractParser.Parsed.Unusable(String reason) -> {
                    return unchecked(checker, reason);
                }
                case ChildContractParser.Parsed.Usable(var c, var n) -> {
                    child = c;
                    parseNotes = n;
                }
                case ChildContractParser.Parsed.Partial(var c, var n, var d) -> {
                    child = c;
                    parseNotes = n;
                    dropped = d;
                }
            }
            Refinement r;
            try {
                r = checker.check(child);
            } catch (IllegalArgumentException | Interpreter.EvalException | ExprParser.ParseException e) {
                // the extraction is well-formed JSON but does not apply to this environment: a model-format problem
                return unchecked(checker, "check failed: " + e.getMessage());
            } catch (RuntimeException e) {
                if (strictness == Strictness.HARDENED) {
                    throw new CheckerDefectException("refinement checker failed on a usable extraction", e);
                }
                return unchecked(checker, "check failed: " + e.getMessage());
            }
            List<String> notes = new ArrayList<>(parseNotes);
            notes.addAll(r.notes());
            if (!dropped.isEmpty() && r instanceof Refinement.Refines) {
                notes.add("partial extraction: " + dropped.size() + " directive(s) could not be read, so the brief is not fully checked");
                return new Gate("UNCHECKED", List.of(), List.of(), List.copyOf(notes), checker.universeSize(),
                        new Verdict.Unusable("partial extraction: " + dropped.size() + " directive(s) dropped"));
            }
            return new Gate(verdictName(r), List.copyOf(r.clauseIds()), r.findings().stream().map(Object::toString).toList(),
                    List.copyOf(notes), checker.universeSize(), r instanceof Refinement.Refines ? new Verdict.Approve() : new Verdict.Revise(points(r)));
        }

        private Gate unchecked(String reason) {
            return unchecked(checker, reason);
        }

        private static Gate unchecked(RefinementChecker checker, String reason) {
            return new Gate("UNCHECKED", List.of(), List.of(), List.of(reason), checker.universeSize(), new Verdict.Unusable(reason));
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
