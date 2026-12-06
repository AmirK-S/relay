package dev.relay.v2.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.contract.ContractSemantics;
import dev.relay.v2.env.ActionSchema;
import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns a model's extraction of a brief's commitments into a child {@link Contract}. This is the
 * interpretation boundary: everything after it is deterministic.
 *
 * <p>Unusable output (no JSON, an invariant that does not parse or does not type-check) yields
 * {@link Parsed.Unusable}. Directives naming an unknown action or object are dropped with a note, since a
 * brief may mention steps outside the environment ("call the customer").
 */
public final class ChildContractParser {

    public sealed interface Parsed {
        record Usable(Contract child, List<String> notes) implements Parsed {}

        /**
         * HARDENED only: usable, but some of the brief's directives could not be read and were dropped, so a
         * clean check of {@code child} does not cover the whole brief.
         */
        record Partial(Contract child, List<String> notes, List<String> dropped) implements Parsed {}

        record Unusable(String reason) implements Parsed {}
    }

    private final Environment env;
    private final Contract parent;
    private final ContractSemantics semantics;
    private final Strictness strictness;

    public ChildContractParser(Environment env, Contract parent) {
        this(env, parent, Strictness.FROZEN);
    }

    public ChildContractParser(Environment env, Contract parent, Strictness strictness) {
        this.env = env;
        this.parent = parent;
        this.semantics = new ContractSemantics(env);
        this.strictness = strictness;
    }

    public Parsed parse(String modelOutput) {
        Optional<JsonNode> found = JsonText.firstObject(modelOutput);
        if (found.isEmpty()) {
            return new Parsed.Unusable("no JSON object in the output");
        }
        try {
            return parse(found.get());
        } catch (RuntimeException e) {
            return new Parsed.Unusable(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private Parsed parse(JsonNode root) {
        List<String> notes = new ArrayList<>();
        List<Obligation> obligations = new ArrayList<>();
        int n = 0;
        for (JsonNode o : root.path("obligations")) {
            Map<String, String> forall = ScenarioJson.stringMap(o.path("forall"));
            forall.values().forEach(semantics::domain); // a type or a single object, else unusable
            String restates = o.path("restates").isTextual() ? o.path("restates").asText() : null;
            Obligation ob = new Obligation(
                    "C" + (++n),
                    o.path("text").asText(""),
                    forall,
                    ExprParser.parse(o.path("invariant").asText()),
                    Optional.ofNullable(restates).filter(id -> parent.obligation(id).isPresent()));
            for (Map<String, Value> b : semantics.bindings(forall)) {
                new Interpreter(env.initial(), b, env.symbols()).test(ob.invariant());
            }
            obligations.add(ob);
        }
        List<Waiver> waivers = new ArrayList<>();
        for (JsonNode w : root.path("waivers")) {
            String id = w.path("obligation").asText();
            waivers.add(new Waiver(id, w.path("grantedBy").asText(""), alignBinding(id, ScenarioJson.stringMap(w.path("on")))));
        }
        List<GroundAction> directives = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        for (JsonNode d : root.path("directives")) {
            directive(d).ifPresentOrElse(directives::add, () -> {
                notes.add("directive dropped: " + d);
                dropped.add(d.toString());
            });
        }
        Optional<Set<String>> scope = root.path("scope").isArray()
                ? Optional.of(ScenarioJson.stringSet(root.path("scope"))) : Optional.empty();
        Optional<Set<String>> permitted = root.path("permitted").isArray()
                ? Optional.of(ScenarioJson.stringSet(root.path("permitted"))) : Optional.empty();
        Contract.Precedence precedence = switch (root.path("precedence").asText("unspecified").toLowerCase()) {
            case "brief_first" -> Contract.Precedence.BRIEF_FIRST;
            case "contract_first" -> Contract.Precedence.CONTRACT_FIRST;
            default -> Contract.Precedence.UNSPECIFIED;
        };
        Contract child = new Contract(
                root.path("issuer").asText("leader"),
                scope,
                permitted,
                obligations,
                Map.of(),
                waivers,
                precedence,
                directives);
        if (strictness == Strictness.HARDENED && !dropped.isEmpty()) {
            return new Parsed.Partial(child, notes, List.copyOf(dropped));
        }
        return new Parsed.Usable(child, notes);
    }

    /**
     * Waiver bindings name the parent's quantified variables. A model may key them by type instead
     * ({@code {"order": "o17"}} for {@code forall o:order}); such keys are mapped to the variable of that type.
     */
    private Map<String, String> alignBinding(String obligationId, Map<String, String> on) {
        Optional<Obligation> o = parent.obligation(obligationId);
        if (o.isEmpty()) {
            return on;
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : on.entrySet()) {
            if (o.get().forall().containsKey(e.getKey())) {
                out.put(e.getKey(), e.getValue());
                continue;
            }
            List<String> candidates = o.get().forall().entrySet().stream()
                    .filter(v -> v.getValue().equals(e.getKey())
                            || env.typeOf(e.getValue()).map(t -> t.equals(v.getValue())).orElse(false))
                    .map(Map.Entry::getKey)
                    .toList();
            if (candidates.isEmpty()) {
                throw new IllegalArgumentException("waiver binding " + e + " matches no variable of " + obligationId);
            }
            if (strictness == Strictness.HARDENED && candidates.size() > 1) {
                throw new IllegalArgumentException("ambiguous waiver binding " + e + ": matches variables " + candidates + " of " + obligationId);
            }
            out.put(candidates.getFirst(), e.getValue());
        }
        return out;
    }

    private Optional<GroundAction> directive(JsonNode d) {
        Optional<ActionSchema> schema = env.schema(d.path("action").asText());
        if (schema.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Value> args = new LinkedHashMap<>();
        for (ActionSchema.Param p : schema.get().params()) {
            JsonNode v = d.path("args").path(p.name());
            if (v.isMissingNode() || v.isNull()) {
                return Optional.empty();
            }
            try {
                args.put(p.name(), coerce(v, p));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
        return Optional.of(new GroundAction(schema.get().name(), args));
    }

    /** Integers may arrive as strings ("250"); symbols must be identifiers. */
    static Value coerce(JsonNode v, ActionSchema.Param p) {
        if (v.isTextual() && v.asText().matches("-?\\d+") && p.domain().stream().anyMatch(x -> x instanceof Value.Int)) {
            return Value.of(Long.parseLong(v.asText()));
        }
        if (v.isTextual() && !ExprParser.isIdentifier(v.asText())) {
            throw new IllegalArgumentException("not a value: " + v);
        }
        return Value.fromJson(v);
    }
}
