package dev.relay.runtime;

import dev.relay.faults.Fault;
import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.model.ModelResponse;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceEvent;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/** Every model call goes through here: prompt logged, deadline applied, fault injected, response logged verbatim. */
final class ModelCaller {

    sealed interface Outcome {
        record Answer(String content) implements Outcome {}

        record TimedOut() implements Outcome {}

        record Errored(String message) implements Outcome {}
    }

    private final ModelClient client;
    private final Scheduler scheduler;
    private final Trace trace;
    private final AtomicInteger callIds = new AtomicInteger();

    ModelCaller(ModelClient client, Scheduler scheduler, Trace trace) {
        this.client = client;
        this.scheduler = scheduler;
        this.trace = trace;
    }

    Outcome call(ModelRequest request, long deadlineMs, Optional<Fault> fault, int attempt) {
        if (fault.orElse(null) instanceof Fault.Timeout timeout) {
            // The worker is never contacted: a hung call, cut by the real deadline machinery.
            trace.append(new TraceEvent.FaultInjected(attempt, "TIMEOUT", "no answer within " + timeout.deadlineMs() + " ms"));
            scheduler.call(() -> new CompletableFuture<>(), timeout.deadlineMs());
            return new Outcome.TimedOut();
        }
        int callId = callIds.getAndIncrement();
        trace.append(new TraceEvent.PromptSent(
                callId,
                request.role(),
                request.model(),
                request.temperature(),
                request.seed(),
                request.maxTokens(),
                request.messages()));
        Scheduler.CallResult result = scheduler.call(() -> client.complete(request), deadlineMs);
        return switch (result) {
            case Scheduler.CallResult.TimedOut t -> {
                trace.append(new TraceEvent.ModelResponded(callId, "", "", "TIMEOUT"));
                yield new Outcome.TimedOut();
            }
            case Scheduler.CallResult.Failed f -> {
                trace.append(new TraceEvent.ModelResponded(callId, "", "", "ERROR: " + f.message()));
                yield new Outcome.Errored(f.message());
            }
            case Scheduler.CallResult.Answered a -> {
                ModelResponse r = a.response();
                trace.append(new TraceEvent.ModelResponded(callId, r.content(), r.finishReason(), null));
                if (fault.orElse(null) instanceof Fault.Malformed malformed) {
                    String corrupted = malformed.corrupt(r.content());
                    trace.append(new TraceEvent.FaultInjected(attempt, "MALFORMED", "output cut to half"));
                    yield new Outcome.Answer(corrupted);
                }
                yield new Outcome.Answer(r.content());
            }
        };
    }
}
