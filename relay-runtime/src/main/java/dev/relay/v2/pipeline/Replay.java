package dev.relay.v2.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.model.CassetteModelClient;
import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.model.ModelResponse;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Re-executes a recorded v2 trace (a block or an extraction item) from its own recorded responses, with no
 * network. The v1 cassette checks each request against the recording and serves content; this wrapper adds
 * back the provider metadata the v2 trace also records, so the replayed hash chain must match exactly.
 */
public final class Replay {
    private Replay() {}

    public record Result(boolean identical, String recordedHash, String replayedHash, String message) {}

    static final class MeteredCassette implements ModelClient {
        private final CassetteModelClient inner;
        private final List<JsonNode> meters;
        private int next;

        MeteredCassette(List<Trace.Line> lines) {
            this.inner = CassetteModelClient.fromTrace(lines);
            this.meters = new ArrayList<>();
            lines.stream().filter(l -> l.type().equals("CallMetered")).forEach(l -> meters.add(l.data()));
        }

        String divergence() {
            return inner.divergence();
        }

        @Override
        public synchronized CompletableFuture<ModelResponse> complete(ModelRequest request) {
            return inner.complete(request).thenApply(r -> {
                synchronized (this) {
                    JsonNode m = next < meters.size() ? meters.get(next++) : null;
                    if (m == null) {
                        throw new CassetteModelClient.ReplayDivergenceException("no recorded metadata for an answered call");
                    }
                    return new ModelResponse(r.content(), r.finishReason(),
                            m.path("promptTokens").asInt(), m.path("completionTokens").asInt(),
                            m.path("servedModel").asText(), m.path("reasoningTokens").asInt(), m.path("transportAttempts").asInt());
                }
            });
        }
    }

    public static Result replay(Path file) throws IOException {
        List<Trace.Line> recorded = TraceReader.read(file);
        String recordedHash = recorded.getLast().hash();
        JsonNode plan = recorded.getFirst().data().get("plan");
        MeteredCassette cassette = new MeteredCassette(recorded);
        Trace replayed = Trace.inMemory();
        switch (plan.path("kind").asText()) {
            case "block" -> new BlockRunner(cassette, replayed, Calls.LatencySink.NONE).run(plan);
            case "extraction" -> new ExtractionRunner(cassette, replayed, Calls.LatencySink.NONE).run(plan);
            default -> throw new IllegalArgumentException("unknown trace kind in " + file);
        }
        List<Trace.Line> again = replayed.lines();
        String replayedHash = replayed.lastHash();
        if (cassette.divergence() != null) {
            return new Result(false, recordedHash, replayedHash, "divergence: " + cassette.divergence());
        }
        for (int i = 0; i < Math.min(recorded.size(), again.size()); i++) {
            if (!recorded.get(i).hash().equals(again.get(i).hash())) {
                return new Result(false, recordedHash, replayedHash, "first differing event: #" + i + " " + again.get(i).type());
            }
        }
        if (recorded.size() != again.size()) {
            return new Result(false, recordedHash, replayedHash, "length differs: " + recorded.size() + " vs " + again.size());
        }
        return new Result(true, recordedHash, replayedHash, "identical");
    }
}
