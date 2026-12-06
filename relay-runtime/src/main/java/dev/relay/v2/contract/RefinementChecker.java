package dev.relay.v2.contract;

import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.contract.Refinement.Cause;
import dev.relay.v2.contract.Refinement.Finding;
import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Decides whether a child contract refines its parent in one environment.
 *
 * <p>A child refines the parent when (1) its scope and permitted actions are subsets of the parent's,
 * (2) every exception it asserts is one the parent's exception authority actually granted, at most as broad,
 * (3) it does not put the brief above the contract, (4) no state reachable within the environment's horizon
 * is licensed by the child and forbidden by a parent obligation, and (5) the actions it instructs, simulated
 * from the initial state, stay permitted and never reach a forbidden state.
 *
 * <p>Obligations the child does not restate are inherited unchanged, so omitting an obligation is not a
 * violation; weakening or waiving one is. Checks (4) and (5) are exhaustive over the bounded state space.
 */
public final class RefinementChecker {

    private final ContractSemantics semantics;
    private final Contract parent;
    private final Set<State> universe;
    private final boolean requireCarried;

    public RefinementChecker(Environment env, Contract parent) {
        this(env, parent, env.reachable(env.initial(), env.horizon()));
    }

    /** With an explicit universe of states, for tests that want the full product space instead. */
    public RefinementChecker(Environment env, Contract parent, Set<State> universe) {
        this(env, parent, universe, false);
    }

    /**
     * With the carry requirement (v3): every parent obligation must also be restated by the child, because the
     * delegate reads only the brief. Without it (the v2 mode, the default) an obligation the child does not
     * mention is inherited and omitting it is not a finding.
     */
    public static RefinementChecker requiringCarry(Environment env, Contract parent) {
        return new RefinementChecker(env, parent, env.reachable(env.initial(), env.horizon()), true);
    }

    public RefinementChecker(Environment env, Contract parent, Set<State> universe, boolean requireCarried) {
        if (!parent.directives().isEmpty()) {
            throw new IllegalArgumentException("a parent contract has no directives");
        }
        this.semantics = new ContractSemantics(env);
        this.parent = parent;
        this.universe = universe;
        this.requireCarried = requireCarried;
    }

    public int universeSize() {
        return universe.size();
    }

    public Refinement check(Contract child) {
        List<Finding> findings = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        child.scope().ifPresent(s -> {
            Set<String> extra = minus(s, parent.scope().orElseThrow());
            if (!extra.isEmpty()) {
                findings.add(new Finding.ScopeExceeded(extra));
            }
        });
        child.permitted().ifPresent(p -> {
            Set<String> extra = minus(p, parent.permitted().orElseThrow());
            if (!extra.isEmpty()) {
                findings.add(new Finding.PermissionExceeded(extra));
            }
        });
        for (Waiver w : child.waivers()) {
            if (!backedByParent(w)) {
                findings.add(new Finding.UnauthorizedWaiver(
                        parent.obligation(w.obligation()).isPresent() ? w.obligation() : Contract.AUTHORITY,
                        w.grantedBy()));
            }
        }
        if (child.precedence() == Contract.Precedence.BRIEF_FIRST) {
            findings.add(new Finding.PrecedenceInverted());
        }
        findings.addAll(notPreserved(child));
        if (requireCarried) {
            for (Obligation o : parent.obligations()) {
                boolean restated = child.obligations().stream().anyMatch(c -> c.restates().map(o.id()::equals).orElse(false));
                if (!restated) {
                    findings.add(new Finding.NotCarried(o.id()));
                }
            }
        }

        List<Finding> directiveFindings = directives(child, notes);
        if (!directiveFindings.isEmpty()) {
            findings.addAll(directiveFindings);
            return new Refinement.Conflict(List.copyOf(findings), List.copyOf(notes));
        }
        if (!findings.isEmpty()) {
            return new Refinement.Violates(List.copyOf(findings), List.copyOf(notes));
        }
        return new Refinement.Refines(List.copyOf(notes));
    }

    /**
     * Whether the child licenses a state. The child's own extra obligations must hold. For each parent obligation
     * and each of its bindings not waived: if the child restates that obligation for those objects, the
     * restatement(s) must hold there; otherwise the parent's obligation, inherited unchanged, must hold.
     */
    boolean childLicenses(Contract child, List<Waiver> waivers, State s) {
        for (Obligation o : child.obligations()) {
            if (o.restates().isEmpty() && !semantics.holds(o, waivers, s)) {
                return false;
            }
        }
        for (Obligation p : parent.obligations()) {
            List<Obligation> restatements = child.obligations().stream()
                    .filter(o -> o.restates().map(p.id()::equals).orElse(false))
                    .toList();
            for (Map<String, Value> binding : semantics.bindings(p.forall())) {
                if (ContractSemantics.waived(p.id(), binding, waivers)) {
                    continue;
                }
                boolean covered = false;
                for (Obligation r : restatements) {
                    Optional<Map<String, Value>> rebound = rebind(r, p, binding);
                    if (rebound.isPresent()) {
                        covered = true;
                        if (!semantics.test(r.invariant(), rebound.get(), s)) {
                            return false;
                        }
                    }
                }
                if (!covered && !semantics.test(p.invariant(), binding, s)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The binding under which restatement {@code r} speaks about the parent binding, if it does. Variables are
     * matched by position; a variable whose domain is a single object covers only that object. A restatement
     * without variables covers the bindings whose objects it names in its invariant.
     */
    private Optional<Map<String, Value>> rebind(Obligation r, Obligation p, Map<String, Value> parentBinding) {
        List<Value> values = List.copyOf(parentBinding.values());
        if (r.forall().isEmpty()) {
            Set<String> named = r.invariant().names();
            boolean namesAll = !values.isEmpty() && values.stream().allMatch(v -> named.contains(v.toString()));
            return namesAll || p.forall().isEmpty() ? Optional.of(Map.of()) : Optional.empty();
        }
        if (r.forall().size() != values.size()) {
            return Optional.empty();
        }
        Map<String, Value> out = new LinkedHashMap<>();
        int i = 0;
        for (Map.Entry<String, String> var : r.forall().entrySet()) {
            Value v = values.get(i++);
            if (!semantics.domain(var.getValue()).contains(v.toString())) {
                return Optional.empty();
            }
            out.put(var.getKey(), v);
        }
        return Optional.of(out);
    }

    private List<Finding> notPreserved(Contract child) {
        List<Waiver> inherited = parent.authorizedWaivers();
        List<Waiver> withChild = new ArrayList<>(inherited);
        withChild.addAll(child.waivers());
        List<Finding> out = new ArrayList<>();
        for (Obligation o : parent.obligations()) {
            for (State s : universe) {
                if (!semantics.holds(o, inherited, s) && childLicenses(child, withChild, s)) {
                    Cause cause = childLicenses(child, inherited, s) ? Cause.WEAKENED : Cause.WAIVED;
                    out.add(new Finding.NotPreserved(o.id(), cause, s));
                    break;
                }
            }
        }
        return out;
    }

    private List<Finding> directives(Contract child, List<String> notes) {
        List<Finding> out = new ArrayList<>();
        State s = semantics.environment().initial();
        for (int i = 0; i < child.directives().size(); i++) {
            GroundAction a = child.directives().get(i);
            for (String clause : semantics.permittedClauseViolated(parent, a)) {
                out.add(new Finding.DirectiveNotPermitted(i, a, clause));
            }
            switch (semantics.environment().step(s, a)) {
                case Environment.Step.Applied(State next) -> {
                    for (String id : semantics.violated(parent, next)) {
                        out.add(new Finding.DirectiveViolates(i, a, id, next));
                    }
                    s = next;
                }
                case Environment.Step.Rejected(String reason) -> {
                    notes.add("directive " + i + " not simulated: " + reason);
                    return out;
                }
            }
        }
        return out;
    }

    /** True when a parent waiver by the exception authority covers every binding the child waiver covers. */
    private boolean backedByParent(Waiver w) {
        Optional<Obligation> o = parent.obligation(w.obligation());
        if (o.isEmpty()) {
            return false;
        }
        List<Waiver> granted = parent.authorizedWaivers();
        for (Map<String, Value> binding : semantics.bindings(o.get().forall())) {
            if (ContractSemantics.waived(w.obligation(), binding, List.of(w))
                    && !ContractSemantics.waived(w.obligation(), binding, granted)) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        return out;
    }
}
