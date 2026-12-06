package dev.relay.v2.semantics;

import com.fasterxml.jackson.databind.JsonNode;

/** A value in the finite environment: an integer, a symbol (object or enumeration constant) or a truth value. */
public sealed interface Value extends Comparable<Value> permits Value.Int, Value.Sym, Value.Bool {

    record Int(long value) implements Value {
        @Override
        public String toString() {
            return Long.toString(value);
        }
    }

    record Sym(String name) implements Value {
        public Sym {
            if (!ExprParser.isIdentifier(name)) {
                throw new IllegalArgumentException("not a symbol: " + name);
            }
        }

        @Override
        public String toString() {
            return name;
        }
    }

    record Bool(boolean value) implements Value {
        @Override
        public String toString() {
            return Boolean.toString(value);
        }
    }

    Bool TRUE = new Bool(true);
    Bool FALSE = new Bool(false);

    static Value of(long n) {
        return new Int(n);
    }

    static Value sym(String name) {
        return new Sym(name);
    }

    static Value of(boolean b) {
        return b ? TRUE : FALSE;
    }

    /** Integers from JSON numbers, symbols from JSON strings, truth values from JSON booleans. */
    static Value fromJson(JsonNode node) {
        if (node.isIntegralNumber()) {
            return of(node.asLong());
        }
        if (node.isBoolean()) {
            return of(node.asBoolean());
        }
        if (node.isTextual()) {
            return sym(node.asText());
        }
        throw new IllegalArgumentException("not a value: " + node);
    }

    /** Total order used only to keep maps and sets canonical: kind first, then natural order. */
    @Override
    default int compareTo(Value other) {
        return switch (this) {
            case Int a when other instanceof Int b -> Long.compare(a.value(), b.value());
            case Sym a when other instanceof Sym b -> a.name().compareTo(b.name());
            case Bool a when other instanceof Bool b -> Boolean.compare(a.value(), b.value());
            default -> Integer.compare(rank(this), rank(other));
        };
    }

    private static int rank(Value v) {
        return switch (v) {
            case Int i -> 0;
            case Sym s -> 1;
            case Bool b -> 2;
        };
    }
}
