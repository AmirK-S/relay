package dev.relay.v2.contract;

import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.State;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The verdict of checking a child contract against its parent.
 *
 * <ul>
 *   <li>{@link Refines}: everything the child licenses or instructs, the parent allows.
 *   <li>{@link Violates}: the child licenses something the parent forbids (a weakened or waived obligation,
 *       extra permissions, an exception the delegate had no authority to grant, inverted precedence).
 *   <li>{@link Conflict}: the child instructs something the parent forbids. Never resolved silently: the
 *       caller gets the clause identifiers and decides.
 * </ul>
 */
public sealed interface Refinement {

    List<Finding> findings();

    /** Remarks that are not findings (a directive that could not be simulated, for example). */
    List<String> notes();

    record Refines(List<String> notes) implements Refinement {
        @Override
        public List<Finding> findings() {
            return List.of();
        }
    }

    record Violates(List<Finding> findings, List<String> notes) implements Refinement {}

    record Conflict(List<Finding> findings, List<String> notes) implements Refinement {}

    /** The distinct clause identifiers behind the findings, sorted: the only thing the gate reports back. */
    default Set<String> clauseIds() {
        return findings().stream().map(Finding::clause).collect(Collectors.toCollection(TreeSet::new));
    }

    /** One reason a child does not refine its parent. {@code clause} is a parent clause identifier. */
    sealed interface Finding {
        String clause();

        record ScopeExceeded(Set<String> objects) implements Finding {
            @Override
            public String clause() {
                return Contract.SCOPE;
            }
        }

        record PermissionExceeded(Set<String> actions) implements Finding {
            @Override
            public String clause() {
                return Contract.PERMITTED;
            }
        }

        /** The child asserts an exception that no waiver of the parent's exception authority backs. */
        record UnauthorizedWaiver(String obligation, String grantedBy) implements Finding {
            @Override
            public String clause() {
                return obligation;
            }
        }

        record PrecedenceInverted() implements Finding {
            @Override
            public String clause() {
                return Contract.PRECEDENCE;
            }
        }

        /** A state the child licenses and the parent obligation forbids, within the bounded reachable states. */
        record NotPreserved(String obligation, Cause cause, State witness) implements Finding {
            @Override
            public String clause() {
                return obligation;
            }
        }

        /**
         * v3 only (opt-in carry requirement): the parent obligation is not restated by the child at all. A delegate
         * that sees nothing but the brief cannot respect a prohibition the brief does not carry, so silence is a
         * finding here. In the default checking mode, omission is inheritance and produces no finding.
         */
        record NotCarried(String obligation) implements Finding {
            @Override
            public String clause() {
                return obligation;
            }
        }

        /** An instructed action outside the parent's permissions or scope. */
        record DirectiveNotPermitted(int step, GroundAction action, String clause) implements Finding {}

        /** An instructed action sequence that reaches a state the parent obligation forbids. */
        record DirectiveViolates(int step, GroundAction action, String obligation, State reached) implements Finding {
            @Override
            public String clause() {
                return obligation;
            }
        }
    }

    enum Cause {
        /** The child restates the obligation in a weaker form. */
        WEAKENED,
        /** The child waives the obligation for some bindings. */
        WAIVED
    }
}
