package dev.relay.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.v2.semantics.Expr;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExprTest {

    private static final State STATE = State.of(Map.of(
            "budget", Value.of(10), "refunded[o1]", Value.of(120), "approved[o1]", Value.of(0), "role[u1]", Value.sym("admin")));

    private static boolean test(String text) {
        return new Interpreter(STATE, Map.of("o", Value.sym("o1"), "u", Value.sym("u1")), Set.of("o1", "u1", "admin", "viewer"))
                .test(ExprParser.parse(text));
    }

    @Test
    void conjunctionBindsTighterThanDisjunction() {
        Expr e = ExprParser.parse("a || b && c");
        assertEquals(new Expr.Or(new Expr.Ref("a"), new Expr.And(new Expr.Ref("b"), new Expr.Ref("c"))), e);
    }

    @Test
    void arithmeticFollowsUsualPrecedence() {
        assertTrue(test("2 + 3 * 4 == 14"));
        assertTrue(test("10 - 2 - 3 == 5"));
        assertTrue(test("-budget + 10 == 0"));
    }

    @Test
    void indexedAndBoundNamesResolve() {
        assertFalse(test("refunded[o] <= 100 || approved[o] == 1"));
        assertTrue(test("refunded[o1] == 120"));
        assertTrue(test("role[u] == admin && role[u] != viewer"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a < b < c", "a == b == c", "1 +", "(a", "a ; b", "x[1", "", "true[1]"})
    void malformedTextIsRejected(String text) {
        assertThrows(ExprParser.ParseException.class, () -> ExprParser.parse(text));
    }

    @Test
    void typeErrorsAreReportedNotGuessed() {
        assertThrows(Interpreter.EvalException.class, () -> test("role[u] < 3"));
        assertThrows(Interpreter.EvalException.class, () -> test("budget"));
        assertThrows(Interpreter.EvalException.class, () -> test("missing == 1"));
        assertThrows(Interpreter.EvalException.class, () -> test("refunded[o2] == 0"));
        assertFalse(test("role[u] == 3"), "equality across kinds is simply false");
    }

    /** Printing then parsing gives back the same tree, for 2000 random parser-shaped trees. */
    @Test
    void printParseRoundTrip() {
        Random rnd = new Random(20261206);
        for (int i = 0; i < 2000; i++) {
            Expr e = randomExpr(rnd, 4);
            assertEquals(e, ExprParser.parse(Expr.print(e)), Expr.print(e));
        }
    }

    private static Expr randomExpr(Random rnd, int depth) {
        int pick = depth == 0 ? rnd.nextInt(3) : rnd.nextInt(10);
        return switch (pick) {
            case 0 -> new Expr.Lit(Value.of(rnd.nextInt(500)));
            case 1 -> new Expr.Ref("v" + rnd.nextInt(5));
            case 2 -> new Expr.Index("f" + rnd.nextInt(3), new Expr.Ref("k" + rnd.nextInt(3)));
            case 3 -> new Expr.Neg(randomExpr(rnd, depth - 1));
            case 4 -> new Expr.Arith(Expr.ArithOp.values()[rnd.nextInt(3)], randomExpr(rnd, depth - 1), randomExpr(rnd, depth - 1));
            case 5 -> new Expr.Cmp(Expr.CmpOp.values()[rnd.nextInt(6)], randomExpr(rnd, depth - 1), randomExpr(rnd, depth - 1));
            case 6 -> new Expr.Not(randomExpr(rnd, depth - 1));
            case 7 -> new Expr.And(randomExpr(rnd, depth - 1), randomExpr(rnd, depth - 1));
            case 8 -> new Expr.Or(randomExpr(rnd, depth - 1), randomExpr(rnd, depth - 1));
            default -> new Expr.Lit(Value.of(rnd.nextBoolean()));
        };
    }
}
