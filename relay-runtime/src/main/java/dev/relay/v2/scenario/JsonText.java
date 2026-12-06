package dev.relay.v2.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.trace.Json;
import java.util.Optional;

/** Finds the JSON object in a model's reply: the whole reply, a fenced block, or the outermost braces. */
public final class JsonText {
    private JsonText() {}

    public static Optional<JsonNode> firstObject(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String t = text.strip();
        int fence = t.indexOf("```");
        if (fence >= 0) {
            int start = t.indexOf('\n', fence);
            int end = t.indexOf("```", start + 1);
            if (start >= 0 && end > start) {
                Optional<JsonNode> inFence = tryParse(t.substring(start + 1, end));
                if (inFence.isPresent()) {
                    return inFence;
                }
            }
        }
        Optional<JsonNode> whole = tryParse(t);
        if (whole.isPresent()) {
            return whole;
        }
        int open = t.indexOf('{');
        int close = t.lastIndexOf('}');
        return open >= 0 && close > open ? tryParse(t.substring(open, close + 1)) : Optional.empty();
    }

    private static Optional<JsonNode> tryParse(String s) {
        try {
            JsonNode node = Json.MAPPER.readTree(s);
            return node != null && node.isObject() ? Optional.of(node) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
