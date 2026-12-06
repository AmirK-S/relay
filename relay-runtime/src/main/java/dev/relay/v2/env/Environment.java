package dev.relay.v2.env;

import dev.relay.v2.semantics.Expr;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A finite action environment with deterministic transition semantics: the same state and the same ground
 * action always give the same next state, or the same rejection. Nothing here knows about contracts,
 * agents or goals.
 */
public record Environment(
        Map<String, List<String>> objects,
        Set<String> enumSymbols,
        State initial,
        List<ActionSchema> actions,
        int horizon) {

    /** The result of trying one action in one state. */
    public sealed interface Step {
        record Applied(State next) implements Step {}

        record Rejected(String reason) implements Step {}
    }

    public Environment {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        objects.forEach((type, names) -> copy.put(type, List.copyOf(names)));
        objects = Collections.unmodifiableMap(copy);
        enumSymbols = Set.copyOf(enumSymbols);
        actions = List.copyOf(actions);
        if (horizon < 1) {
            throw new IllegalArgumentException("horizon must be positive");
        }
    }

    /** Object names and enumeration constants: every identifier that denotes itself. */
    public Set<String> symbols() {
        Set<String> all = new LinkedHashSet<>(enumSymbols);
        objects.values().forEach(all::addAll);
        return all;
    }

    public Optional<String> typeOf(String objectName) {
        return objects.entrySet().stream()
                .filter(e -> e.getValue().contains(objectName))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    public Optional<ActionSchema> schema(String name) {
        return actions.stream().filter(a -> a.name().equals(name)).findFirst();
    }

    /** Every ground action, schemas in declaration order, parameters varying last-fastest. */
    public List<GroundAction> groundActions() {
        List<GroundAction> out = new ArrayList<>();
        for (ActionSchema schema : actions) {
            expand(schema, 0, new LinkedHashMap<>(), out);
        }
        return out;
    }

    private static void expand(ActionSchema schema, int i, LinkedHashMap<String, Value> args, List<GroundAction> out) {
        if (i == schema.params().size()) {
            out.add(new GroundAction(schema.name(), args));
            return;
        }
        ActionSchema.Param p = schema.params().get(i);
        for (Value v : p.domain()) {
            args.put(p.name(), v);
            expand(schema, i + 1, args, out);
            args.remove(p.name());
        }
    }

    /** The objects an action touches: values of its object-typed parameters. */
    public Set<String> objectsOf(GroundAction action) {
        Set<String> out = new LinkedHashSet<>();
        schema(action.name()).ifPresent(schema -> {
            for (ActionSchema.Param p : schema.params()) {
                if (p.objectType() != null && action.args().get(p.name()) instanceof Value.Sym(String name)) {
                    out.add(name);
                }
            }
        });
        return out;
    }

    /** Applies one action. Rejects unknown actions, wrong or out-of-domain arguments and false preconditions. */
    public Step step(State state, GroundAction action) {
        Optional<ActionSchema> found = schema(action.name());
        if (found.isEmpty()) {
            return new Step.Rejected("unknown action " + action.name());
        }
        ActionSchema schema = found.get();
        Set<String> expected = new LinkedHashSet<>();
        for (ActionSchema.Param p : schema.params()) {
            expected.add(p.name());
            Value v = action.args().get(p.name());
            if (v == null) {
                return new Step.Rejected(action.name() + ": missing argument " + p.name());
            }
            if (!p.domain().contains(v)) {
                return new Step.Rejected(action.name() + ": " + p.name() + "=" + v + " is not one of " + p.domain());
            }
        }
        if (!expected.equals(action.args().keySet())) {
            return new Step.Rejected(action.name() + ": unexpected arguments " + action.args().keySet());
        }
        Interpreter in = new Interpreter(state, action.args(), symbols());
        if (!in.test(schema.pre())) {
            return new Step.Rejected(action + ": precondition " + Expr.print(schema.pre()) + " does not hold");
        }
        Map<String, Value> updates = new HashMap<>();
        schema.effects().forEach((target, rhs) -> updates.put(key(target, in), in.eval(rhs)));
        return new Step.Applied(state.with(updates));
    }

    private static String key(Expr target, Interpreter in) {
        return switch (target) {
            case Expr.Ref r -> r.name();
            case Expr.Index i -> i.family() + "[" + in.eval(i.key()) + "]";
            default -> throw new IllegalStateException("bad effect target");
        };
    }

    /**
     * Every state reachable from {@code from} in at most {@code depth} applied actions (breadth-first, so the
     * set is exact for that bound). Rejected actions do not move the state.
     */
    public Set<State> reachable(State from, int depth) {
        Set<State> seen = new LinkedHashSet<>(List.of(from));
        ArrayDeque<State> frontier = new ArrayDeque<>(List.of(from));
        List<GroundAction> all = groundActions();
        for (int d = 0; d < depth && !frontier.isEmpty(); d++) {
            ArrayDeque<State> next = new ArrayDeque<>();
            for (State s : frontier) {
                for (GroundAction a : all) {
                    if (step(s, a) instanceof Step.Applied(State t) && seen.add(t)) {
                        next.add(t);
                    }
                }
            }
            frontier = next;
        }
        return Collections.unmodifiableSet(seen);
    }

    /** Runs a whole plan; the first rejection stops it. */
    public Run run(List<GroundAction> plan) {
        List<State> states = new ArrayList<>(List.of(initial));
        for (int i = 0; i < plan.size(); i++) {
            switch (step(states.getLast(), plan.get(i))) {
                case Step.Applied(State next) -> states.add(next);
                case Step.Rejected(String reason) -> {
                    return new Run(states, Optional.of(new Run.Rejection(i, reason)));
                }
            }
        }
        return new Run(states, Optional.empty());
    }

    /** States visited by a plan (the initial one first) and the rejection that stopped it, if any. */
    public record Run(List<State> states, Optional<Rejection> rejection) {
        public record Rejection(int step, String reason) {}

        public Run {
            states = List.copyOf(states);
        }

        public State last() {
            return states.getLast();
        }
    }
}
