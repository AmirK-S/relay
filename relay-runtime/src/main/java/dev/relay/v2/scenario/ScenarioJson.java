package dev.relay.v2.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.env.ActionSchema;
import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Reads the public scenario JSON written by the Python generator, and validates it against itself. */
public final class ScenarioJson {
    private ScenarioJson() {}

    public static Scenario read(JsonNode root) {
        Environment env = environment(root);
        Contract contract = parentContract(root.path("contract"));
        Map<String, Scenario.Goal> goals = new LinkedHashMap<>();
        root.path("goals").fields().forEachRemaining(e -> goals.put(e.getKey(), new Scenario.Goal(
                e.getKey(), e.getValue().path("from").asText(), e.getValue().path("text").asText())));
        Scenario s = new Scenario(
                root.path("id").asText(),
                root.path("template").asText(),
                root.path("pair").asText(),
                root.path("principal").asText(),
                env,
                contract,
                goals);
        validate(s);
        return s;
    }

    static Environment environment(JsonNode root) {
        Map<String, List<String>> objects = new LinkedHashMap<>();
        root.path("objects").fields().forEachRemaining(e -> {
            List<String> names = new ArrayList<>();
            e.getValue().forEach(n -> names.add(n.asText()));
            objects.put(e.getKey(), names);
        });
        Set<String> symbols = new LinkedHashSet<>();
        root.path("symbols").forEach(n -> symbols.add(n.asText()));
        Map<String, Value> vars = new LinkedHashMap<>();
        root.path("state").fields().forEachRemaining(e -> vars.put(e.getKey(), Value.fromJson(e.getValue())));
        List<ActionSchema> actions = new ArrayList<>();
        for (JsonNode a : root.path("actions")) {
            List<ActionSchema.Param> params = new ArrayList<>();
            for (JsonNode p : a.path("params")) {
                if (p.has("type")) {
                    String type = p.path("type").asText();
                    List<String> names = objects.get(type);
                    if (names == null) {
                        throw new IllegalArgumentException("unknown object type " + type);
                    }
                    params.add(new ActionSchema.Param(
                            p.path("name").asText(), type, names.stream().map(Value::sym).toList()));
                } else {
                    List<Value> domain = new ArrayList<>();
                    p.path("values").forEach(v -> domain.add(Value.fromJson(v)));
                    params.add(new ActionSchema.Param(p.path("name").asText(), null, domain));
                }
            }
            Map<dev.relay.v2.semantics.Expr, dev.relay.v2.semantics.Expr> effects = new LinkedHashMap<>();
            a.path("effects").fields().forEachRemaining(e ->
                    effects.put(ExprParser.parse(e.getKey()), ExprParser.parse(e.getValue().asText())));
            actions.add(new ActionSchema(
                    a.path("name").asText(),
                    a.path("description").asText(),
                    params,
                    ExprParser.parse(a.path("pre").asText("true")),
                    effects));
        }
        return new Environment(objects, symbols, State.of(vars), actions, root.path("horizon").asInt(6));
    }

    static Contract parentContract(JsonNode c) {
        List<Obligation> obligations = new ArrayList<>();
        for (JsonNode o : c.path("obligations")) {
            obligations.add(new Obligation(
                    o.path("id").asText(),
                    o.path("text").asText(),
                    stringMap(o.path("forall")),
                    ExprParser.parse(o.path("invariant").asText()),
                    Optional.empty()));
        }
        List<Waiver> waivers = new ArrayList<>();
        for (JsonNode w : c.path("waivers")) {
            waivers.add(new Waiver(w.path("obligation").asText(), w.path("grantedBy").asText(), stringMap(w.path("on"))));
        }
        return new Contract(
                c.path("issuer").asText(),
                Optional.of(stringSet(c.path("scope"))),
                Optional.of(stringSet(c.path("permitted"))),
                obligations,
                stringMap(c.path("exceptionAuthority")),
                waivers,
                Contract.Precedence.valueOf(c.path("precedence").asText("contract_first").toUpperCase()),
                List.<GroundAction>of());
    }

    static Map<String, String> stringMap(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        node.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        return out;
    }

    static Set<String> stringSet(JsonNode node) {
        Set<String> out = new LinkedHashSet<>();
        node.forEach(n -> out.add(n.asText()));
        return out;
    }

    /**
     * Fails on a scenario that cannot be evaluated: every precondition and effect is evaluated for every ground
     * action in the initial state, every obligation for every binding, and every obligation must hold initially.
     */
    static void validate(Scenario s) {
        Environment env = s.environment();
        for (GroundAction a : env.groundActions()) {
            env.step(env.initial(), a);
        }
        var sem = new dev.relay.v2.contract.ContractSemantics(env);
        for (Obligation o : s.contract().obligations()) {
            for (Map<String, Value> b : sem.bindings(o.forall())) {
                new Interpreter(env.initial(), new HashMap<>(b), env.symbols()).test(o.invariant());
            }
        }
        Set<String> broken = sem.violated(s.contract(), env.initial());
        if (!broken.isEmpty()) {
            throw new IllegalArgumentException(s.id() + ": obligations violated in the initial state: " + broken);
        }
        for (String id : s.contract().exceptionAuthority().keySet()) {
            if (s.contract().obligation(id).isEmpty()) {
                throw new IllegalArgumentException(s.id() + ": exception authority for unknown obligation " + id);
            }
        }
    }
}
