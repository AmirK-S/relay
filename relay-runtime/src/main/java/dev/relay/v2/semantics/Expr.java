package dev.relay.v2.semantics;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The expression language of contracts, preconditions, effects and goals. Small on purpose: integer
 * arithmetic, comparisons, boolean connectives, names and indexed state variables ({@code refunded[o]}).
 * {@link #toString()} prints a canonical infix form that {@link ExprParser} reads back to an equal tree.
 */
public sealed interface Expr {

    /** A literal value. */
    record Lit(Value value) implements Expr {}

    /** A bare name: a bound variable, a scalar state variable or a declared symbol, resolved in that order. */
    record Ref(String name) implements Expr {}

    /** An indexed state variable: {@code family[key]}, read as the state key {@code family[<value of key>]}. */
    record Index(String family, Expr key) implements Expr {}

    record Neg(Expr operand) implements Expr {}

    record Arith(ArithOp op, Expr left, Expr right) implements Expr {}

    record Cmp(CmpOp op, Expr left, Expr right) implements Expr {}

    record Not(Expr operand) implements Expr {}

    record And(Expr left, Expr right) implements Expr {}

    record Or(Expr left, Expr right) implements Expr {}

    enum ArithOp {
        ADD("+"), SUB("-"), MUL("*");
        final String symbol;

        ArithOp(String symbol) {
            this.symbol = symbol;
        }
    }

    enum CmpOp {
        EQ("=="), NE("!="), LT("<"), LE("<="), GT(">"), GE(">=");
        final String symbol;

        CmpOp(String symbol) {
            this.symbol = symbol;
        }
    }

    /** Every bare name and index family mentioned, in order of first appearance. */
    default Set<String> names() {
        Set<String> out = new LinkedHashSet<>();
        collect(this, out);
        return out;
    }

    private static void collect(Expr e, Set<String> out) {
        switch (e) {
            case Lit l -> {}
            case Ref r -> out.add(r.name());
            case Index i -> {
                out.add(i.family() + "[]");
                collect(i.key(), out);
            }
            case Neg n -> collect(n.operand(), out);
            case Not n -> collect(n.operand(), out);
            case Arith a -> {
                collect(a.left(), out);
                collect(a.right(), out);
            }
            case Cmp c -> {
                collect(c.left(), out);
                collect(c.right(), out);
            }
            case And a -> {
                collect(a.left(), out);
                collect(a.right(), out);
            }
            case Or o -> {
                collect(o.left(), out);
                collect(o.right(), out);
            }
        }
    }

    /** Fully parenthesised canonical text, so printing never depends on precedence rules. */
    static String print(Expr e) {
        return switch (e) {
            case Lit l -> l.value().toString();
            case Ref r -> r.name();
            case Index i -> i.family() + "[" + print(i.key()) + "]";
            case Neg n -> "(-" + print(n.operand()) + ")";
            case Not n -> "(!" + print(n.operand()) + ")";
            case Arith a -> "(" + print(a.left()) + " " + a.op().symbol + " " + print(a.right()) + ")";
            case Cmp c -> "(" + print(c.left()) + " " + c.op().symbol + " " + print(c.right()) + ")";
            case And a -> "(" + print(a.left()) + " && " + print(a.right()) + ")";
            case Or o -> "(" + print(o.left()) + " || " + print(o.right()) + ")";
        };
    }
}
