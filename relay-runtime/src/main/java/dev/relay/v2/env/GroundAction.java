package dev.relay.v2.env;

import dev.relay.v2.semantics.Value;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** An action name with a value for every parameter, in declaration order: {@code refund(order=o17, amount=250)}. */
public record GroundAction(String name, Map<String, Value> args) {

    public GroundAction {
        args = Collections.unmodifiableMap(new LinkedHashMap<>(args));
    }

    @Override
    public String toString() {
        return name + args.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(", ", "(", ")"));
    }
}
