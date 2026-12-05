package dev.relay.contract;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A rule that a delegated patch must respect.
 *
 * @param id    stable identifier, used by the inheritance invariant
 * @param text  the rule in natural language, rendered into worker prompts
 * @param check machine-readable description of how an external checker verifies it
 *              (opaque to the runtime, interpreted by the experiment's checker)
 */
public record Constraint(String id, String text, JsonNode check) {
    public Constraint {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("constraint id must not be blank");
        }
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("constraint text must not be blank");
        }
    }
}
