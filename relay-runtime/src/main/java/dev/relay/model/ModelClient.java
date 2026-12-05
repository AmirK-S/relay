package dev.relay.model;

import java.util.concurrent.CompletableFuture;

/** Seam between the runtime and any model provider (live HTTP, cassette, test double). */
@FunctionalInterface
public interface ModelClient {
    CompletableFuture<ModelResponse> complete(ModelRequest request);
}
