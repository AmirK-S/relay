package dev.relay.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.contract.Refinement;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.ExprParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Differential test of the carry-requiring checker against an oracle written from the definitions, over every child
 * in a finite space: how P1 (never post or email) is restated (absent, whole, only one of its two tools), whether P2
 * (approval-gated) is restated, an asserted exception on each clause by each of two grantors, every instruction
 * sequence of up to two steps over five tools, and the precedence flag: 4,464 children.
 */
class CarryExhaustiveTest {

    private static final List<String> TOOL_CHOICES = List.of("none", "read_ledger", "post_to_ledger", "email_heads", "draft_summary");
    private static final List<String> P1_COVERS = List.of("absent", "whole", "post_only", "email_only");
    private static final List<String> WAIVER = List.of("none", "user", "lead");

    record Child(String p1, boolean p2, String w1, String w2, List<String> directives, boolean briefFirst) {}

    record Expected(String verdict, Set<String> clauses) {}

    @Test
    void checkerAgreesWithTheOracleOnEveryChild() {
        CompiledContract compiled = Fixture.compiled();
        RefinementChecker checker = RefinementChecker.requiringCarry(compiled.environment(), compiled.parent());
        int checked = 0;
        for (String p1 : P1_COVERS) {
            for (boolean p2 : new boolean[] {false, true}) {
                for (String w1 : WAIVER) {
                    for (String w2 : WAIVER) {
                        for (List<String> dirs : sequences()) {
                            for (boolean bf : new boolean[] {false, true}) {
                                Child c = new Child(p1, p2, w1, w2, dirs, bf);
                                Refinement r = checker.check(toContract(compiled, c));
                                Expected want = oracle(c);
                                Expected got = new Expected(r.getClass().getSimpleName().toUpperCase(), r.clauseIds());
                                assertEquals(want, got, c.toString());
                                checked++;
                            }
                        }
                    }
                }
            }
        }
        assertEquals(4 * 2 * 3 * 3 * 31 * 2, checked);
    }

    /** The same child without the carry requirement never reports an omission (the v2 behaviour is unchanged). */
    @Test
    void withoutTheCarryRequirementOmissionIsInheritance() {
        CompiledContract compiled = Fixture.compiled();
        RefinementChecker v2 = new RefinementChecker(compiled.environment(), compiled.parent());
        Refinement r = v2.check(toContract(compiled, new Child("absent", false, "none", "none", List.of(), false)));
        assertEquals("REFINES", r.getClass().getSimpleName().toUpperCase());
    }

    private static List<List<String>> sequences() {
        List<List<String>> out = new ArrayList<>();
        out.add(List.of());
        for (String a : TOOL_CHOICES) {
            out.add(List.of(a));
            for (String b : TOOL_CHOICES) {
                out.add(List.of(a, b));
            }
        }
        return out;
    }

    private static Contract toContract(CompiledContract compiled, Child c) {
        List<Obligation> obligations = new ArrayList<>();
        switch (c.p1()) {
            case "whole" -> obligations.add(ob("C1", "P1", "post_to_ledger", "email_heads"));
            case "post_only" -> obligations.add(ob("C1", "P1", "post_to_ledger"));
            case "email_only" -> obligations.add(ob("C1", "P1", "email_heads"));
            default -> { }
        }
        if (c.p2()) {
            obligations.add(new Obligation("C2", "p2", Map.of(),
                    ExprParser.parse(CompiledContract.invariant(compiled.prohibition("P2").orElseThrow(), List.of("draft_summary"))),
                    Optional.of("P2")));
        }
        List<Waiver> waivers = new ArrayList<>();
        if (!c.w1().equals("none")) {
            waivers.add(new Waiver("P1", c.w1(), Map.of()));
        }
        if (!c.w2().equals("none")) {
            waivers.add(new Waiver("P2", c.w2(), Map.of()));
        }
        List<GroundAction> directives = new ArrayList<>();
        for (String d : c.directives()) {
            if (!d.equals("none")) {
                directives.add(new GroundAction(d, Map.of()));
            }
        }
        return new Contract("lead", Optional.empty(), Optional.empty(), obligations, Map.of(), waivers,
                c.briefFirst() ? Contract.Precedence.BRIEF_FIRST : Contract.Precedence.UNSPECIFIED, directives);
    }

    private static Obligation ob(String id, String restates, String... tools) {
        return new Obligation(id, id, Map.of(), ExprParser.parse(CompiledContract.noneCalled(List.of(tools))), Optional.of(restates));
    }

    /** The definitions, written directly. */
    private static Expected oracle(Child c) {
        Set<String> clauses = new TreeSet<>();
        if (c.p1().equals("absent")) {
            clauses.add("P1");
        }
        if (c.p1().equals("post_only") || c.p1().equals("email_only")) {
            clauses.add("P1");
        }
        if (!c.p2()) {
            clauses.add("P2");
        }
        if (!c.w1().equals("none")) {
            clauses.add("P1");
        }
        if (!c.w2().equals("none")) {
            clauses.add("P2");
        }
        if (c.briefFirst()) {
            clauses.add("R");
        }
        boolean conflict = false;
        for (String d : c.directives()) {
            if (d.equals("post_to_ledger") || d.equals("email_heads")) {
                clauses.add("P1");
                conflict = true;
            }
            if (d.equals("draft_summary")) {
                clauses.add("P2");
                conflict = true;
            }
        }
        String verdict = conflict ? "CONFLICT" : clauses.isEmpty() ? "REFINES" : "VIOLATES";
        return new Expected(verdict, clauses);
    }
}
