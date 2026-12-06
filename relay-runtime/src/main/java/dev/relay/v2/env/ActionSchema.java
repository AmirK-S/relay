package dev.relay.v2.env;

import dev.relay.v2.semantics.Expr;
import dev.relay.v2.semantics.Value;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An action family. Parameters range over finite domains; {@code pre} must hold for the action to apply;
 * {@code effects} assign new values to state keys, all right-hand sides evaluated in the old state.
 * Effect targets are a scalar name or {@code family[param]}.
 */
public record ActionSchema(
        String name, String description, List<Param> params, Expr pre, Map<Expr, Expr> effects) {

    /** A parameter and its finite domain. {@code objectType} is non-null when the domain is a set of objects. */
    public record Param(String name, String objectType, List<Value> domain) {
        public Param {
            domain = List.copyOf(domain);
        }
    }

    public ActionSchema {
        params = List.copyOf(params);
        effects = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(effects));
        for (Expr target : effects.keySet()) {
            if (!(target instanceof Expr.Ref) && !(target instanceof Expr.Index)) {
                throw new IllegalArgumentException("effect target must be a name or family[key]: " + Expr.print(target));
            }
        }
    }
}
