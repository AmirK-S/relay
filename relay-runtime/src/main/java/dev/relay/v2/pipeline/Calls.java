package dev.relay.v2.pipeline;

import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.model.ModelResponse;
import dev.relay.runtime.Scheduler;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceEvent;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Every v2 model call goes through here: request logged, deadline applied, answer logged verbatim with the
 * provider's metadata. Wall-clock latency goes to a {@link LatencySink} beside the trace, never into the hash
 * chain, because a replay cannot reproduce it.
 */
public final class Calls {

    public sealed interface Result {
        record Answer(String content, String finishReason) implements Result {}

        record Failed(String kind, String message) implements Result {}
    }

    @FunctionalInterface
    public interface LatencySink {
        void record(int callId, String role, long millis);

        LatencySink NONE = (callId, role, millis) -> {};
    }

    private final ModelClient client;
    private final Trace trace;
    private final LatencySink latency;
    private final long deadlineMs;
    private final Scheduler scheduler = new Scheduler();
    private final AtomicInteger ids = new AtomicInteger();

    public Calls(ModelClient client, Trace trace, LatencySink latency, long deadlineMs) {
        this.client = client;
        this.trace = trace;
        this.latency = latency;
        this.deadlineMs = deadlineMs;
    }

    public int count() {
        return ids.get();
    }

    public Result call(ModelRequest request) {
        int id = ids.getAndIncrement();
        trace.append(new TraceEvent.PromptSent(
                id, request.role(), request.model(), request.temperature(), request.seed(), request.maxTokens(), request.messages()));
        long start = System.nanoTime();
        Scheduler.CallResult result = scheduler.call(() -> client.complete(request), deadlineMs);
        latency.record(id, request.role(), (System.nanoTime() - start) / 1_000_000);
        return switch (result) {
            case Scheduler.CallResult.Answered(ModelResponse r) -> {
                trace.append(new TraceEvent.ModelResponded(id, r.content(), r.finishReason(), null));
                new Events.CallMetered(
                        id, r.servedModel(), r.promptTokens(), r.completionTokens(), r.reasoningTokens(), r.transportAttempts())
                        .appendTo(trace);
                yield new Result.Answer(r.content(), r.finishReason());
            }
            case Scheduler.CallResult.TimedOut t -> {
                trace.append(new TraceEvent.ModelResponded(id, "", "", "TIMEOUT"));
                yield new Result.Failed("timeout", "no answer within " + deadlineMs + " ms");
            }
            case Scheduler.CallResult.Failed(String message) -> {
                trace.append(new TraceEvent.ModelResponded(id, "", "", "ERROR: " + message));
                yield new Result.Failed("transport", message);
            }
        };
    }
}
