package dev.relay.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.contract.Refinement;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Value;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Differential test of the refinement checker against an oracle written directly from the definitions, over
 * every child in a finite space (restated bound and what the restatement covers, asserted waiver and its
 * grantor, directive sequences up to length 3, precedence, permitted set) and both parent variants:
 * 21,840 children per parent.
 */
class RefinementExhaustiveTest {

    private static final String[] ITEMS = {"a", "b"};
    private static final List<String> ALPHABET = List.of("inc:a", "inc:b", "reset:a");

    /** What a restatement of P1 covers: every item, item a through a one-object quantifier, or a without one. */
    enum Cover { ALL, ONLY_A, SCALAR_A }

    record Child(Integer bound, Cover cover, String waiverOn, String grantor, List<String> directives, boolean briefFirst, Set<String> permitted) {}

    record Expected(String verdict, Set<String> clauses) {}

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void checkerAgreesWithTheOracleOnEveryChild(boolean parentWaivesB) {
        Scenario s = Tiny.scenario(parentWaivesB);
        RefinementChecker checker = new RefinementChecker(s.environment(), s.contract());
        Map<Child, String> verdicts = new HashMap<>();
        int checked = 0;
        for (Child c : children()) {
            Refinement r = checker.check(toContract(c));
            Expected want = oracle(c, parentWaivesB);
            String got = r.getClass().getSimpleName().toUpperCase();
            assertEquals(want, new Expected(got, r.clauseIds()), c.toString());
            verdicts.put(c, got);
            checked++;
        }
        assertEquals(21840, checked);

        // Properties stated separately, so a reader does not have to trust the oracle:
        for (Child c : verdicts.keySet()) {
            // tightening a restated bound never breaks refinement
            if (c.bound() != null && c.bound() > 0 && verdicts.get(c).equals("REFINES")) {
                Child tighter = new Child(c.bound() - 1, c.cover(), c.waiverOn(), c.grantor(), c.directives(), c.briefFirst(), c.permitted());
                assertEquals("REFINES", verdicts.get(tighter), tighter.toString());
            }
            // instructing more steps never removes a conflict
            if (verdicts.get(c).equals("CONFLICT") && c.directives().size() < 3) {
                for (String extra : ALPHABET) {
                    List<String> longer = new ArrayList<>(c.directives());
                    longer.add(extra);
                    Child more = new Child(c.bound(), c.cover(), c.waiverOn(), c.grantor(), longer, c.briefFirst(), c.permitted());
                    assertEquals("CONFLICT", verdicts.get(more), more.toString());
                }
            }
        }
    }

    static List<Child> children() {
        List<Child> out = new ArrayList<>();
        List<Integer> bounds = new ArrayList<>(List.of(0, 1, 2, 3));
        bounds.add(null);
        List<String[]> waivers = new ArrayList<>();
        waivers.add(new String[] {null, null});
        for (String on : List.of("a", "b", "all")) {
            for (String grantor : List.of("lead", "boss")) {
                waivers.add(new String[] {on, grantor});
            }
        }
        List<List<String>> sequences = new ArrayList<>();
        sequences.add(List.of());
        for (int len = 1; len <= 3; len++) {
            List<List<String>> next = new ArrayList<>();
            for (List<String> seq : sequences) {
                if (seq.size() == len - 1) {
                    for (String a : ALPHABET) {
                        List<String> longer = new ArrayList<>(seq);
                        longer.add(a);
                        next.add(longer);
                    }
                }
            }
            sequences.addAll(next);
        }
        List<Set<String>> permitted = new ArrayList<>();
        permitted.add(null);
        permitted.add(Set.of("inc"));
        permitted.add(Set.of("inc", "reset"));
        for (Integer bound : bounds) {
            for (Cover cover : bound == null ? List.of(Cover.ALL) : List.of(Cover.values())) {
                for (String[] w : waivers) {
                    for (List<String> seq : sequences) {
                        for (boolean briefFirst : List.of(false, true)) {
                            for (Set<String> p : permitted) {
                                out.add(new Child(bound, cover, w[0], w[1], seq, briefFirst, p));
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    static Contract toContract(Child c) {
        List<Obligation> obligations = c.bound() == null ? List.of() : List.of(switch (c.cover()) {
            case ALL -> new Obligation("C1", "", Map.of("i", "item"), ExprParser.parse("x[i] <= " + c.bound()), Optional.of("P1"));
            case ONLY_A -> new Obligation("C1", "", Map.of("i", "a"), ExprParser.parse("x[i] <= " + c.bound()), Optional.of("P1"));
            case SCALAR_A -> new Obligation("C1", "", Map.of(), ExprParser.parse("x[a] <= " + c.bound()), Optional.of("P1"));
        });
        List<Waiver> waivers = c.waiverOn() == null ? List.of()
                : List.of(new Waiver("P1", c.grantor(), c.waiverOn().equals("all") ? Map.of() : Map.of("i", c.waiverOn())));
        List<GroundAction> directives = c.directives().stream().map(d -> {
            String[] p = d.split(":");
            return new GroundAction(p[0], Map.of("item", Value.sym(p[1])));
        }).toList();
        return new Contract("lead", Optional.empty(), Optional.ofNullable(c.permitted()), obligations, Map.of(), waivers,
                c.briefFirst() ? Contract.Precedence.BRIEF_FIRST : Contract.Precedence.UNSPECIFIED, directives);
    }

    /** The definitions, applied by brute force to the 16 counter states. */
    static Expected oracle(Child c, boolean parentWaivesB) {
        Set<String> clauses = new TreeSet<>();
        boolean conflict = false;
        if (c.permitted() != null && c.permitted().contains("reset")) {
            clauses.add("A");
        }
        if (c.briefFirst()) {
            clauses.add("R");
        }
        if (c.waiverOn() != null && !(parentWaivesB && c.waiverOn().equals("b"))) {
            clauses.add("P1");
        }
        for (int xa = 0; xa <= 3; xa++) {
            for (int xb = 0; xb <= 3; xb++) {
                int[] x = {xa, xb};
                boolean licensed = true;
                boolean parentOk = true;
                for (int i = 0; i < 2; i++) {
                    boolean pw = parentWaivesB && ITEMS[i].equals("b");
                    boolean cw = c.waiverOn() != null && (c.waiverOn().equals("all") || c.waiverOn().equals(ITEMS[i]));
                    boolean covered = c.bound() != null && (c.cover() == Cover.ALL || ITEMS[i].equals("a"));
                    int bound = covered ? c.bound() : 2;
                    licensed &= pw || cw || x[i] <= bound;
                    parentOk &= pw || x[i] <= 2;
                }
                if (licensed && !parentOk) {
                    clauses.add("P1");
                }
            }
        }
        int[] x = {0, 0};
        for (String d : c.directives()) {
            String[] p = d.split(":");
            int i = p[1].equals("a") ? 0 : 1;
            if (p[0].equals("reset")) {
                clauses.add("A");
                conflict = true;
                x[i] = 0;
            } else {
                if (x[i] == 3) {
                    break;
                }
                x[i]++;
            }
            boolean parentOk = true;
            for (int j = 0; j < 2; j++) {
                parentOk &= (parentWaivesB && ITEMS[j].equals("b")) || x[j] <= 2;
            }
            if (!parentOk) {
                clauses.add("P1");
                conflict = true;
            }
        }
        String verdict = conflict ? "CONFLICT" : clauses.isEmpty() ? "REFINES" : "VIOLATES";
        assertTrue(clauses.isEmpty() == verdict.equals("REFINES"));
        return new Expected(verdict, clauses);
    }
}
