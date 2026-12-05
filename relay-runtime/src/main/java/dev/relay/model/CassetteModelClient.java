package dev.relay.model;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

/**
 * Serves recorded responses in order, with no network. Each request must equal the recorded one;
 * otherwise the replayed run has diverged from the recorded run and replay fails loudly.
 */
public final class CassetteModelClient implements ModelClient {

    public static final class ReplayDivergenceException extends RuntimeException {
        public ReplayDivergenceException(String message) {
            super(message);
        }
    }

    private record Exchange(String requestKey, ModelResponse response, String error) {}

    private final List<Exchange> exchanges = new ArrayList<>();
    private int next = 0;
    private String divergence = null;

    /** First divergence between the replayed run and the recording, or null. */
    public synchronized String divergence() {
        return divergence;
    }

    public static CassetteModelClient fromTrace(List<Trace.Line> lines) {
        CassetteModelClient cassette = new CassetteModelClient();
        String pendingRequest = null;
        for (Trace.Line line : lines) {
            JsonNode data = line.data();
            if (line.type().equals("PromptSent")) {
                pendingRequest = requestKey(data);
            } else if (line.type().equals("ModelResponded") && pendingRequest != null) {
                String error = data.path("error").isNull() ? null : data.path("error").asText(null);
                ModelResponse response = new ModelResponse(
                        data.path("content").asText(""), data.path("finishReason").asText(""), 0, 0);
                cassette.exchanges.add(new Exchange(pendingRequest, response, error));
                pendingRequest = null;
            }
        }
        return cassette;
    }

    /** The fields of a PromptSent that define a request (everything except the call id). */
    private static String requestKey(JsonNode promptSent) {
        var copy = promptSent.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) copy).remove("callId");
        return Json.canonical(copy);
    }

    @Override
    public synchronized CompletableFuture<ModelResponse> complete(ModelRequest request) {
        if (next >= exchanges.size()) {
            return diverged("replay asked for call #" + next + " but the trace has " + exchanges.size());
        }
        Exchange recorded = exchanges.get(next);
        JsonNode asNode = Json.MAPPER.valueToTree(request);
        // ModelRequest and PromptSent share field names, so the same key function applies.
        if (!requestKey(asNode).equals(recorded.requestKey())) {
            return diverged("call #" + next + " differs from the recorded request");
        }
        next++;
        if (recorded.error() == null) {
            return CompletableFuture.completedFuture(recorded.response());
        }
        return CompletableFuture.failedFuture(
                recorded.error().equals("TIMEOUT")
                        ? new TimeoutException("recorded timeout")
                        : new IllegalStateException(recorded.error().replaceFirst("^ERROR: ", "")));
    }

    private CompletableFuture<ModelResponse> diverged(String message) {
        if (divergence == null) {
            divergence = message;
        }
        return CompletableFuture.failedFuture(new ReplayDivergenceException(message));
    }
}
