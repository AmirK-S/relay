package dev.relay.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.trace.Json;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;

/** Parses a worker answer of the form {"files": {"path": "content"}}. */
public final class WorkerPatch {
    private WorkerPatch() {}

    /**
     * Accepts the object anywhere in the text (models like to add code fences or a sentence),
     * from the first '{' to the last '}'. Returns empty if it is not a valid patch.
     */
    public static Optional<ObjectNode> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return Optional.empty();
        }
        try {
            JsonNode root = Json.MAPPER.readTree(raw.substring(start, end + 1));
            JsonNode files = root.get("files");
            if (files == null || !files.isObject() || files.isEmpty()) {
                return Optional.empty();
            }
            Iterator<Map.Entry<String, JsonNode>> fields = files.fields();
            while (fields.hasNext()) {
                if (!fields.next().getValue().isTextual()) {
                    return Optional.empty();
                }
            }
            ObjectNode normalized = Json.MAPPER.createObjectNode();
            normalized.set("files", files);
            return Optional.of(normalized);
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
