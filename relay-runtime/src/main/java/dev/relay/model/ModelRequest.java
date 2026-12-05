package dev.relay.model;

import java.util.List;

/**
 * A chat completion request. {@code role} ("leader" or "worker") is bookkeeping for the trace and
 * is never sent to the provider.
 */
public record ModelRequest(
        String role,
        String model,
        double temperature,
        long seed,
        int maxTokens,
        List<Message> messages) {
    public ModelRequest {
        messages = List.copyOf(messages);
    }
}
