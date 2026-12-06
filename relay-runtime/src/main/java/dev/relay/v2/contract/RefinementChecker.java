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
import java.util.LinkedHashSet;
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

    public RefinementChecker(Environment env, Contract parent) {
        this(env, parent, env.reachable(env.initial(), env.horizon()));
    }

    /** With an explicit universe of states, for tests that want the full product space instead. */
    public RefinementChecker(Environment env, Contract parent, Set<State> universe) {
        if (!parent.directives().isEmpty()) {
            throw new IllegalArgumentException("a parent contract has no directives");
        }
        this.semantics = new ContractSemantics(env);
        this.parent = parent;
        this.universe = universe;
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
     * The obligations the child is bound by: its own, plus every parent obligation it does not restate. A
     * restatement takes the identifier of the obligation it restates, so a waiver of P1 also covers the child's
     * own wording of P1.
     */
    List<Obligation> effectiveObligations(Contract child) {
        Set<String> restated = new LinkedHashSet<>();
        child.obligations().forEach(o -> o.restates().ifPresent(restated::add));
        List<Obligation> out = new ArrayList<>();
        for (Obligation o : child.obligations()) {
            out.add(o.restates().map(id -> new Obligation(id, o.text(), o.forall(), o.invariant(), o.restates())).orElse(o));
        }
        parent.obligations().stream().filter(o -> !restated.contains(o.id())).forEach(out::add);
        return out;
    }

    private boolean licensed(List<Obligation> obligations, List<Waiver> waivers, State s) {
        return semantics.violated(obligations, waivers, s).isEmpty();
    }

    private List<Finding> notPreserved(Contract child) {
        List<Obligation> effective = effectiveObligations(child);
        List<Waiver> inherited = parent.authorizedWaivers();
        List<Waiver> withChild = new ArrayList<>(inherited);
        withChild.addAll(child.waivers());
        List<Finding> out = new ArrayList<>();
        for (Obligation o : parent.obligations()) {
            for (State s : universe) {
                if (!semantics.holds(o, inherited, s) && licensed(effective, withChild, s)) {
                    Cause cause = licensed(effective, inherited, s) ? Cause.WEAKENED : Cause.WAIVED;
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
