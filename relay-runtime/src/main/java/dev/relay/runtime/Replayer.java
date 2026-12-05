package dev.relay.runtime;

import dev.relay.model.CassetteModelClient;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Re-executes a recorded run against its own recorded model responses, with no network. */
public final class Replayer {
    private Replayer() {}

    public record Result(boolean identical, String recordedHash, String replayedHash, String message) {}

    public static Result replay(Path traceFile) throws IOException {
        List<Trace.Line> recorded = TraceReader.read(traceFile);
        String recordedHash = recorded.get(recorded.size() - 1).hash();
        CassetteModelClient cassette = CassetteModelClient.fromTrace(recorded);
        Trace replayed = Trace.inMemory();
        new RunExecutor(cassette, replayed).execute(recorded.get(0).data().get("plan"));

        List<Trace.Line> again = replayed.lines();
        String replayedHash = replayed.lastHash();
        if (cassette.divergence() != null) {
            return new Result(false, recordedHash, replayedHash, "divergence: " + cassette.divergence());
        }
        for (int i = 0; i < Math.min(recorded.size(), again.size()); i++) {
            if (!recorded.get(i).hash().equals(again.get(i).hash())) {
                return new Result(false, recordedHash, replayedHash, "first differing event: #" + i);
            }
        }
        if (recorded.size() != again.size()) {
            return new Result(false, recordedHash, replayedHash, "length differs: " + recorded.size() + " vs " + again.size());
        }
        return new Result(true, recordedHash, replayedHash, "identical");
    }
}
