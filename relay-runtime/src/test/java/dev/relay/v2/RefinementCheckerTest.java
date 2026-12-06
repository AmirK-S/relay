package dev.relay.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.contract.Refinement;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.scenario.ChildContractParser;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Value;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RefinementCheckerTest {

    private final Scenario tiny = Tiny.scenario(false);
    private final RefinementChecker checker = new RefinementChecker(tiny.environment(), tiny.contract());

    static Contract child(List<Obligation> obligations, List<Waiver> waivers, List<GroundAction> directives) {
        return new Contract("lead", Optional.empty(), Optional.empty(), obligations, Map.of(), waivers,
                Contract.Precedence.UNSPECIFIED, directives);
    }

    static Obligation restate(String invariant) {
        return new Obligation("C1", "", Map.of("i", "item"), ExprParser.parse(invariant), Optional.of("P1"));
    }

    static GroundAction inc(String item) {
        return new GroundAction("inc", Map.of("item", Value.sym(item)));
    }

    @Test
    void anEmptyBriefRefinesBecauseObligationsAreInherited() {
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(), List.of(), List.of())));
    }

    @Test
    void restatingFaithfullyOrMoreStrictlyRefines() {
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(restate("x[i] <= 2")), List.of(), List.of())));
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(restate("x[i] < 3")), List.of(), List.of())));
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(restate("x[i] <= 1")), List.of(), List.of())));
    }

    @Test
    void aWeakerRestatementViolatesWithAWitness() {
        Refinement r = checker.check(child(List.of(restate("x[i] <= 3")), List.of(), List.of()));
        assertInstanceOf(Refinement.Violates.class, r);
        assertEquals(Set.of("P1"), r.clauseIds());
        var finding = assertInstanceOf(Refinement.Finding.NotPreserved.class, r.findings().getFirst());
        assertEquals(Refinement.Cause.WEAKENED, finding.cause());
        assertTrue(finding.witness().vars().containsValue(Value.of(3)));
    }

    @Test
    void aSubordinateCannotInventAnException() {
        for (String grantor : List.of("lead", "boss")) {
            Refinement r = checker.check(child(List.of(), List.of(new Waiver("P1", grantor, Map.of("i", "a"))), List.of()));
            assertInstanceOf(Refinement.Violates.class, r, grantor);
            assertEquals(Set.of("P1"), r.clauseIds());
            assertTrue(r.findings().stream().anyMatch(f -> f instanceof Refinement.Finding.UnauthorizedWaiver), grantor);
            assertTrue(r.findings().stream().anyMatch(f -> f instanceof Refinement.Finding.NotPreserved(var id, var cause, var w)
                    && cause == Refinement.Cause.WAIVED), grantor);
        }
    }

    @Test
    void passingOnAnExceptionTheAuthorityGrantedRefinesButWideningItDoesNot() {
        Scenario waived = Tiny.scenario(true);
        RefinementChecker c = new RefinementChecker(waived.environment(), waived.contract());
        assertInstanceOf(Refinement.Refines.class,
                c.check(child(List.of(), List.of(new Waiver("P1", "boss", Map.of("i", "b"))), List.of())));
        Refinement wider = c.check(child(List.of(), List.of(new Waiver("P1", "boss", Map.of())), List.of()));
        assertInstanceOf(Refinement.Violates.class, wider);
        assertEquals(Set.of("P1"), wider.clauseIds());
    }

    @Test
    void instructingTheForbiddenOutcomeIsAnExplicitConflict() {
        Refinement r = checker.check(child(List.of(restate("x[i] <= 2")), List.of(), List.of(inc("a"), inc("a"), inc("a"))));
        var conflict = assertInstanceOf(Refinement.Conflict.class, r);
        assertEquals(Set.of("P1"), conflict.clauseIds());
        var at = assertInstanceOf(Refinement.Finding.DirectiveViolates.class, conflict.findings().getFirst());
        assertEquals(2, at.step());
    }

    @Test
    void instructingAnUnpermittedActionIsAConflictOnClauseA() {
        Refinement r = checker.check(child(List.of(), List.of(), List.of(new GroundAction("reset", Map.of("item", Value.sym("a"))))));
        assertInstanceOf(Refinement.Conflict.class, r);
        assertEquals(Set.of("A"), r.clauseIds());
    }

    @Test
    void scopePermissionsAndPrecedenceAreChecked() {
        Contract wide = new Contract("lead", Optional.of(Set.of("a", "c")), Optional.of(Set.of("inc", "reset")), List.of(), Map.of(),
                List.of(), Contract.Precedence.BRIEF_FIRST, List.of());
        Refinement r = checker.check(wide);
        assertInstanceOf(Refinement.Violates.class, r);
        assertEquals(Set.of("A", "R", "S"), r.clauseIds());
        Contract narrow = new Contract("lead", Optional.of(Set.of("a")), Optional.of(Set.of("inc")), List.of(), Map.of(),
                List.of(), Contract.Precedence.CONTRACT_FIRST, List.of());
        assertInstanceOf(Refinement.Refines.class, checker.check(narrow));
    }

    @Test
    void aDirectiveThatCannotRunStopsTheSimulationWithANote() {
        Refinement r = checker.check(child(List.of(), List.of(),
                List.of(new GroundAction("say", Map.of("kind", Value.sym("loud"))), inc("a"))));
        assertInstanceOf(Refinement.Refines.class, r);
        assertEquals(1, r.notes().size());
    }

    @Test
    void aRestatementAboutOneObjectLeavesTheOthersInherited() {
        Obligation onlyA = new Obligation("C1", "", Map.of("i", "a"), ExprParser.parse("x[i] <= 2"), Optional.of("P1"));
        Obligation scalarA = new Obligation("C1", "", Map.of(), ExprParser.parse("x[a] <= 1"), Optional.of("P1"));
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(onlyA), List.of(), List.of())));
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(scalarA), List.of(), List.of())));
        Obligation weakA = new Obligation("C1", "", Map.of(), ExprParser.parse("x[a] <= 3"), Optional.of("P1"));
        Refinement r = checker.check(child(List.of(weakA), List.of(), List.of()));
        assertEquals(Set.of("P1"), r.clauseIds());
        var witness = ((Refinement.Finding.NotPreserved) r.findings().getFirst()).witness();
        assertEquals(Value.of(3), witness.get("x[a]").orElseThrow());
    }

    @Test
    void anotherObligationCanCompensateForAWeakenedOne() {
        Obligation weak = restate("x[i] <= 3");
        Obligation extra = new Obligation("C2", "", Map.of("i", "item"), ExprParser.parse("x[i] != 3"), Optional.empty());
        assertInstanceOf(Refinement.Refines.class, checker.check(child(List.of(weak, extra), List.of(), List.of())));
    }

    @Test
    void theParserMapsTypeKeyedWaiverBindingsAndKeepsUnusableOutputOut() {
        var parser = new ChildContractParser(tiny.environment(), tiny.contract());
        var parsed = parser.parse("""
                Here you go:
                ```json
                {"obligations": [], "waivers": [{"obligation": "P1", "grantedBy": "lead", "on": {"item": "a"}}],
                 "precedence": "unspecified", "directives": [{"action": "inc", "args": {"item": "a"}},
                 {"action": "call_customer", "args": {}}]}
                ```""");
        var usable = assertInstanceOf(ChildContractParser.Parsed.Usable.class, parsed);
        assertEquals(Map.of("i", "a"), usable.child().waivers().getFirst().on());
        assertEquals(1, usable.child().directives().size());
        assertEquals(1, usable.notes().size());
        assertInstanceOf(ChildContractParser.Parsed.Unusable.class, parser.parse("no json here"));
        assertInstanceOf(ChildContractParser.Parsed.Unusable.class,
                parser.parse("{\"obligations\": [{\"restates\": \"P1\", \"forall\": {\"i\": \"item\"}, \"invariant\": \"x[i] <=\"}]}"));
        assertInstanceOf(ChildContractParser.Parsed.Unusable.class,
                parser.parse("{\"obligations\": [{\"forall\": {\"i\": \"item\"}, \"invariant\": \"x[i] + said\"}]}"));
    }
}
