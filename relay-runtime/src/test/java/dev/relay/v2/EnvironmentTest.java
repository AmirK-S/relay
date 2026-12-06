package dev.relay.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EnvironmentTest {

    private final Environment env = Tiny.scenario(false).environment();

    private static GroundAction inc(String item) {
        return new GroundAction("inc", Map.of("item", Value.sym(item)));
    }

    @Test
    void groundActionsEnumerateEveryDomainValue() {
        assertEquals(List.of("inc(item=a)", "inc(item=b)", "reset(item=a)", "reset(item=b)", "say(kind=done)", "say(kind=pending)"),
                env.groundActions().stream().map(GroundAction::toString).toList());
    }

    /** Over every reachable state and every ground action, stepping twice gives the same result. */
    @Test
    void transitionsAreDeterministic() {
        Set<State> all = env.reachable(env.initial(), env.horizon());
        for (State s : all) {
            for (GroundAction a : env.groundActions()) {
                assertEquals(env.step(s, a), env.step(s, a));
            }
        }
    }

    /** x[a], x[b] in 0..3 and said in {none, done, pending}: 4 * 4 * 3 = 48 states, all within 6 + 2 steps. */
    @Test
    void reachabilityIsExactForTheBound() {
        assertEquals(1, env.reachable(env.initial(), 0).size());
        assertEquals(1 + 4, env.reachable(env.initial(), 1).size()); // inc a, inc b, say done, say pending
        assertEquals(48, env.reachable(env.initial(), 8).size());
    }

    @Test
    void preconditionsAndDomainsReject() {
        State three = env.run(List.of(inc("a"), inc("a"), inc("a"))).last();
        assertInstanceOf(Environment.Step.Rejected.class, env.step(three, inc("a")));
        assertInstanceOf(Environment.Step.Rejected.class, env.step(env.initial(), inc("zz")));
        assertInstanceOf(Environment.Step.Rejected.class, env.step(env.initial(), new GroundAction("inc", Map.of())));
        assertInstanceOf(Environment.Step.Rejected.class, env.step(env.initial(), new GroundAction("fly", Map.of())));
        assertInstanceOf(Environment.Step.Rejected.class,
                env.step(env.initial(), new GroundAction("inc", Map.of("item", Value.sym("a"), "extra", Value.of(1)))));
    }

    @Test
    void aRunStopsAtTheFirstRejection() {
        Environment.Run run = env.run(List.of(inc("a"), new GroundAction("fly", Map.of()), inc("b")));
        assertEquals(2, run.states().size());
        assertEquals(1, run.rejection().orElseThrow().step());
        assertEquals(Value.of(0), run.last().get("x[b]").orElseThrow());
    }

    @Test
    void objectsOfAnActionAreItsObjectArguments() {
        assertEquals(Set.of("a"), env.objectsOf(inc("a")));
        assertTrue(env.objectsOf(new GroundAction("say", Map.of("kind", Value.sym("done")))).isEmpty());
    }
}
