package dev.relay.trace;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.contract.TaskEnvelope;
import dev.relay.model.Message;
import java.util.List;

/** Everything that can appear in a trace. Records only, so each event is plain data. */
public sealed interface TraceEvent {

    default String type() {
        return getClass().getSimpleName();
    }

    /** First event of a run: the plan verbatim, so a trace is self-contained. */
    record RunStarted(JsonNode plan) implements TraceEvent {}

    record EnvelopeCreated(String label, TaskEnvelope envelope) implements TraceEvent {}

    /** The runtime checked a child envelope against its parent (CARRIED mode). */
    record InheritanceChecked(String childId, boolean carried) implements TraceEvent {}

    record PromptSent(
            int callId,
            String role,
            String model,
            double temperature,
            long seed,
            int maxTokens,
            List<Message> messages) implements TraceEvent {}

    /** The provider's answer verbatim, or an error marker ("TIMEOUT" or "ERROR: ...") with empty content. */
    record ModelResponded(int callId, String content, String finishReason, String error) implements TraceEvent {}

    record FaultInjected(int attempt, String kind, String detail) implements TraceEvent {}

    record RetryScheduled(int nextAttempt, String reason, String action) implements TraceEvent {}

    record BriefTruncated(int words, int limit) implements TraceEvent {}

    record FinalOutput(String status, int attempts, String finalBrief, String workerOutput, JsonNode patch)
            implements TraceEvent {}
}
