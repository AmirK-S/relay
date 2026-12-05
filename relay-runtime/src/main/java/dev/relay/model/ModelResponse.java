package dev.relay.model;

/** The assistant message content, verbatim, plus the finish reason. Content is "" if the provider returned none. */
public record ModelResponse(String content, String finishReason, int promptTokens, int completionTokens) {}
