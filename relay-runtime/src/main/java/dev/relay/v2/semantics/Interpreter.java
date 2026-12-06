package dev.relay.v2.semantics;

import java.util.Map;
import java.util.Set;

/**
 * Evaluates expressions against a state, a set of bound names (quantified variables or action parameters)
 * and the declared symbols. Evaluation is total on well-typed input and throws {@link EvalException} on
 * anything else (unknown name, arithmetic on a symbol, comparison of a symbol with an integer by order).
 */
public final class Interpreter {

    public static final class EvalException extends RuntimeException {
        public EvalException(String message) {
            super(message);
        }
    }

    private final State state;
    private final Map<String, Value> bound;
    private final Set<String> symbols;

    public Interpreter(State state, Map<String, Value> bound, Set<String> symbols) {
        this.state = state;
        this.bound = bound;
        this.symbols = symbols;
    }

    public boolean test(Expr e) {
        return switch (eval(e)) {
            case Value.Bool b -> b.value();
            case Value other -> throw new EvalException("not a condition: " + Expr.print(e) + " = " + other);
        };
    }

    public Value eval(Expr e) {
        return switch (e) {
            case Expr.Lit l -> l.value();
            case Expr.Ref r -> resolve(r.name());
            case Expr.Index i -> {
                String key = i.family() + "[" + eval(i.key()) + "]";
                yield state.get(key).orElseThrow(() -> new EvalException("unknown state key: " + key));
            }
            case Expr.Neg n -> Value.of(-integer(n.operand()));
            case Expr.Arith a -> {
                long l = integer(a.left());
                long r = integer(a.right());
                yield Value.of(switch (a.op()) {
                    case ADD -> Math.addExact(l, r);
                    case SUB -> Math.subtractExact(l, r);
                    case MUL -> Math.multiplyExact(l, r);
                });
            }
            case Expr.Cmp c -> Value.of(compare(c));
            case Expr.Not n -> Value.of(!test(n.operand()));
            case Expr.And a -> Value.of(test(a.left()) && test(a.right()));
            case Expr.Or o -> Value.of(test(o.left()) || test(o.right()));
        };
    }

    private boolean compare(Expr.Cmp c) {
        Value l = eval(c.left());
        Value r = eval(c.right());
        return switch (c.op()) {
            case EQ -> l.equals(r);
            case NE -> !l.equals(r);
            case LT, LE, GT, GE -> {
                if (!(l instanceof Value.Int(long a)) || !(r instanceof Value.Int(long b))) {
                    throw new EvalException("order comparison needs integers: " + Expr.print(c));
                }
                yield switch (c.op()) {
                    case LT -> a < b;
                    case LE -> a <= b;
                    case GT -> a > b;
                    case GE -> a >= b;
                    default -> throw new AssertionError();
                };
            }
        };
    }

    private long integer(Expr e) {
        return switch (eval(e)) {
            case Value.Int(long n) -> n;
            case Value other -> throw new EvalException("not an integer: " + Expr.print(e) + " = " + other);
        };
    }

    private Value resolve(String name) {
        Value v = bound.get(name);
        if (v != null) {
            return v;
        }
        var scalar = state.get(name);
        if (scalar.isPresent()) {
            return scalar.get();
        }
        if (symbols.contains(name)) {
            return Value.sym(name);
        }
        throw new EvalException("unknown name: " + name);
    }
}
