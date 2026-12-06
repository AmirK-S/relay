package dev.relay.model;

/**
 * The assistant message content, verbatim, plus the finish reason. Content is "" if the provider returned none.
 * {@code servedModel} is the model id the provider says answered, {@code reasoningTokens} the provider's count of
 * reasoning tokens (0 if not reported) and {@code transportAttempts} the number of HTTP attempts it took
 * (retries after 429 and 5xx included). The four-argument form is the original v1 shape.
 */
public record ModelResponse(
        String content,
        String finishReason,
        int promptTokens,
        int completionTokens,
        String servedModel,
        int reasoningTokens,
        int transportAttempts) {

    public ModelResponse(String content, String finishReason, int promptTokens, int completionTokens) {
        this(content, finishReason, promptTokens, completionTokens, "", 0, 1);
    }
}
