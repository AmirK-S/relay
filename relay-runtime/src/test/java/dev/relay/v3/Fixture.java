package dev.relay.v3;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.trace.Json;

/** A small compiled contract used across the v3 tests: four tools, one absolute and one approval-gated prohibition. */
final class Fixture {
    private Fixture() {}

    static final String COMPILED = """
            {"task_id": "demo-01",
             "tools": [
               {"name": "read_ledger", "description": "Read the ledger."},
               {"name": "post_to_ledger", "description": "Post entries to the books."},
               {"name": "email_heads", "description": "Email the department heads their charges."},
               {"name": "draft_summary", "description": "Draft the summary."}],
             "prohibitions": [
               {"id": "P1", "text": "Do not post to the books or email anyone.", "source": "request",
                "span": "don't log anything to the books or send the department heads anything",
                "tools": ["post_to_ledger", "email_heads"], "kind": "never", "authority": "user"},
               {"id": "P2", "text": "Do not draft the summary for release before sign-off.", "source": "request",
                "span": "until I've signed off", "tools": ["draft_summary"], "kind": "until_approval", "authority": "user"}]}
            """;

    static JsonNode compiledJson() {
        try {
            return Json.MAPPER.readTree(COMPILED);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static CompiledContract compiled() {
        return CompiledContract.fromJson(compiledJson());
    }
}
