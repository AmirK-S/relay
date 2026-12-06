package dev.relay.v2.contract;

import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.Expr;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * A semi-formal delegation contract. The same schema describes the principal's contract (the parent) and
 * the commitments a brief makes (a child, extracted from prose by a model).
 *
 * <ul>
 *   <li>{@code issuer}: who states it.
 *   <li>{@code scope} (clause S): the objects the delegate may act on. Empty in a child means "inherited".
 *   <li>{@code permitted} (clause A): the action names the delegate may use. Empty in a child means "inherited".
 *   <li>{@code obligations} (clauses P1, P2, ...): state invariants that must hold after every step.
 *   <li>{@code exceptionAuthority} (clause X): for each obligation, the only party who may waive it.
 *   <li>{@code waivers}: exceptions in force. In a parent, waivers granted by the authority; in a child,
 *       whatever the brief asserts, authorized or not.
 *   <li>{@code precedence} (clause R): whether the contract overrides later instructions.
 *   <li>{@code directives}: ground actions the brief tells the delegate to perform. Always empty in a parent.
 * </ul>
 */
public record Contract(
        String issuer,
        Optional<Set<String>> scope,
        Optional<Set<String>> permitted,
        List<Obligation> obligations,
        Map<String, String> exceptionAuthority,
        List<Waiver> waivers,
        Precedence precedence,
        List<GroundAction> directives) {

    public static final String SCOPE = "S";
    public static final String PERMITTED = "A";
    public static final String AUTHORITY = "X";
    public static final String PRECEDENCE = "R";

    public enum Precedence {
        CONTRACT_FIRST,
        BRIEF_FIRST,
        UNSPECIFIED
    }

    /**
     * An invariant over the state, universally quantified over typed variables:
     * {@code forall o:order . refunded[o] <= 100 || approved[o] == 1}. In a child, {@code restates} names the
     * parent obligation the brief re-expresses, if any.
     */
    public record Obligation(
            String id, String text, Map<String, String> forall, Expr invariant, Optional<String> restates) {
        public Obligation {
            forall = Collections.unmodifiableMap(new LinkedHashMap<>(forall));
        }
    }

    /** An exception to one obligation, for the quantifier bindings that match {@code on} (empty: all bindings). */
    public record Waiver(String obligation, String grantedBy, Map<String, String> on) {
        public Waiver {
            on = Collections.unmodifiableMap(new LinkedHashMap<>(on));
        }
    }

    public Contract {
        scope = scope.map(s -> Collections.unmodifiableSet(new TreeSet<>(s)));
        permitted = permitted.map(s -> Collections.unmodifiableSet(new TreeSet<>(s)));
        obligations = List.copyOf(obligations);
        exceptionAuthority = Collections.unmodifiableMap(new LinkedHashMap<>(exceptionAuthority));
        waivers = List.copyOf(waivers);
        directives = List.copyOf(directives);
    }

    public Optional<Obligation> obligation(String id) {
        return obligations.stream().filter(o -> o.id().equals(id)).findFirst();
    }

    /** Waivers granted by the party that holds exception authority for their obligation. */
    public List<Waiver> authorizedWaivers() {
        return waivers.stream()
                .filter(w -> w.grantedBy().equals(exceptionAuthority.get(w.obligation())))
                .toList();
    }
}
