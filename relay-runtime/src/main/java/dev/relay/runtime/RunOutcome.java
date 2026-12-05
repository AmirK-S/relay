package dev.relay.runtime;

import com.fasterxml.jackson.databind.JsonNode;

/** How a run ended, and the hash that seals its trace. */
public sealed interface RunOutcome {
    String finalHash();

    /** The worker produced a parseable patch. */
    record Completed(JsonNode patch, int attempts, String finalHash) implements RunOutcome {}

    /** No usable patch: the reason is one of "malformed", "timeout", "error", "leader_failed". */
    record Failed(String reason, int attempts, String finalHash) implements RunOutcome {}
}
