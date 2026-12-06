package dev.relay.v2.semantics;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * An immutable assignment of values to state keys ({@code "budget"}, {@code "refunded[o17]"}). Two states
 * are equal when they assign the same values to the same keys, which is what bounded search deduplicates on.
 */
public record State(SortedMap<String, Value> vars) {

    public State {
        vars = Collections.unmodifiableSortedMap(new TreeMap<>(vars));
    }

    public static State of(Map<String, Value> vars) {
        return new State(new TreeMap<>(vars));
    }

    public Optional<Value> get(String key) {
        return Optional.ofNullable(vars.get(key));
    }

    public boolean has(String key) {
        return vars.containsKey(key);
    }

    /** A new state with the given keys reassigned. Every key must already exist: effects never create variables. */
    public State with(Map<String, Value> updates) {
        TreeMap<String, Value> next = new TreeMap<>(vars);
        updates.forEach((k, v) -> {
            if (!next.containsKey(k)) {
                throw new IllegalArgumentException("unknown state key: " + k);
            }
            next.put(k, v);
        });
        return new State(next);
    }

    @Override
    public String toString() {
        return vars.toString();
    }
}
