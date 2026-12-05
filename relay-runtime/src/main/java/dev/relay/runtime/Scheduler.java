package dev.relay.runtime;

import dev.relay.model.ModelResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Runs one call under a per-call deadline and classifies how it ended. */
public final class Scheduler {

    public sealed interface CallResult {
        record Answered(ModelResponse response) implements CallResult {}

        record TimedOut(long deadlineMs) implements CallResult {}

        record Failed(String message) implements CallResult {}
    }

    public CallResult call(Supplier<CompletableFuture<ModelResponse>> call, long deadlineMs) {
        CompletableFuture<ModelResponse> future;
        try {
            future = call.get().orTimeout(deadlineMs, TimeUnit.MILLISECONDS);
        } catch (RuntimeException e) {
            return new CallResult.Failed(String.valueOf(e.getMessage()));
        }
        try {
            return new CallResult.Answered(future.get());
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                return new CallResult.TimedOut(deadlineMs);
            }
            return new CallResult.Failed(String.valueOf(e.getCause().getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CallResult.Failed("interrupted");
        }
    }
}
