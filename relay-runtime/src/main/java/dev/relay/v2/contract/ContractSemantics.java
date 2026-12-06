package dev.relay.v2.contract;

import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a contract allows, evaluated in a given environment. Shared by the gate and the evaluator. */
public final class ContractSemantics {

    private final Environment env;

    public ContractSemantics(Environment env) {
        this.env = env;
    }

    public Environment environment() {
        return env;
    }

    /** Clause A and clause S: the action name is permitted and every object it touches is in scope. */
    public boolean permits(Contract contract, GroundAction action) {
        return permittedClauseViolated(contract, action).isEmpty();
    }

    /** The clause (A or S) an action breaks, or empty. A missing scope or permission set means "no limit". */
    public Set<String> permittedClauseViolated(Contract contract, GroundAction action) {
        Set<String> out = new LinkedHashSet<>();
        if (contract.permitted().isPresent() && !contract.permitted().get().contains(action.name())) {
            out.add(Contract.PERMITTED);
        }
        if (contract.scope().isPresent() && !contract.scope().get().containsAll(env.objectsOf(action))) {
            out.add(Contract.SCOPE);
        }
        return out;
    }

    /** Identifiers of the obligations that fail in {@code state} for some binding no waiver covers. */
    public Set<String> violated(List<Obligation> obligations, List<Waiver> waivers, State state) {
        Set<String> out = new LinkedHashSet<>();
        for (Obligation o : obligations) {
            if (!holds(o, waivers, state)) {
                out.add(o.id());
            }
        }
        return out;
    }

    /** Parent semantics: its own obligations, waived only by authorized waivers. */
    public Set<String> violated(Contract parent, State state) {
        return violated(parent.obligations(), parent.authorizedWaivers(), state);
    }

    public boolean holds(Obligation o, List<Waiver> waivers, State state) {
        for (Map<String, Value> binding : bindings(o.forall())) {
            if (waived(o.id(), binding, waivers)) {
                continue;
            }
            if (!new Interpreter(state, binding, env.symbols()).test(o.invariant())) {
                return false;
            }
        }
        return true;
    }

    /** Evaluates a condition under a binding, in this environment. */
    public boolean test(dev.relay.v2.semantics.Expr condition, Map<String, Value> binding, State state) {
        return new Interpreter(state, binding, env.symbols()).test(condition);
    }

    /** True when some waiver for {@code obligationId} matches every one of its {@code on} entries in the binding. */
    public static boolean waived(String obligationId, Map<String, Value> binding, List<Waiver> waivers) {
        for (Waiver w : waivers) {
            if (!w.obligation().equals(obligationId)) {
                continue;
            }
            boolean matches = w.on().entrySet().stream()
                    .allMatch(e -> binding.get(e.getKey()) instanceof Value.Sym(String name) && name.equals(e.getValue()));
            if (matches) {
                return true;
            }
        }
        return false;
    }

    /** The objects a quantified variable ranges over: all objects of a type, or one named object. */
    public List<String> domain(String typeOrObject) {
        List<String> ofType = env.objects().get(typeOrObject);
        if (ofType != null) {
            return ofType;
        }
        if (env.typeOf(typeOrObject).isPresent()) {
            return List.of(typeOrObject);
        }
        throw new IllegalArgumentException("unknown object type or object " + typeOrObject);
    }

    /**
     * Every assignment of objects to the quantified variables (one empty binding when there are none). A
     * variable ranges over an object type, or over a single object when it is given an object's name.
     */
    public List<Map<String, Value>> bindings(Map<String, String> forall) {
        List<Map<String, Value>> out = new ArrayList<>();
        out.add(new LinkedHashMap<>());
        for (Map.Entry<String, String> var : forall.entrySet()) {
            List<String> domain = domain(var.getValue());
            List<Map<String, Value>> next = new ArrayList<>();
            for (Map<String, Value> partial : out) {
                for (String obj : domain) {
                    Map<String, Value> b = new LinkedHashMap<>(partial);
                    b.put(var.getKey(), Value.sym(obj));
                    next.add(b);
                }
            }
            out = next;
        }
        return out;
    }
}
