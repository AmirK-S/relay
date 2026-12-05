package dev.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.relay.runtime.Replayer;
import dev.relay.runtime.RunExecutor;
import dev.relay.runtime.RunOutcome;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReplayDeterminismTest {

    private RunOutcome record(Path file, boolean failure) {
        var client = new Fixtures.ScriptedClient(req -> req.role().equals("leader") ? "Be quick." : Fixtures.PATCH);
        return new RunExecutor(client, Trace.toFile(file)).execute(Fixtures.plan("CARRIED", failure, false));
    }

    @Test
    void replayReproducesTheFinalHash(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("run.jsonl");
        RunOutcome recorded = record(file, false);

        Replayer.Result result = Replayer.replay(file);

        assertTrue(result.identical(), result.message());
        assertEquals(recorded.finalHash(), result.replayedHash());
    }

    @Test
    void replayAlsoReproducesARunWithAnInjectedFault(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("run.jsonl");
        RunOutcome recorded = record(file, true);

        Replayer.Result result = Replayer.replay(file);

        assertTrue(result.identical(), result.message());
        assertEquals(recorded.finalHash(), result.replayedHash());
    }

    @Test
    void editingARecordedResponseBreaksTheChain(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("run.jsonl");
        record(file, false);
        String text = Files.readString(file);
        Files.writeString(file, text.replace("src/pricing.py", "src/other.py"));

        assertThrows(TraceReader.CorruptTraceException.class, () -> Replayer.replay(file));
    }

    @Test
    void anotherRunProducesAnotherHash(@TempDir Path dir) throws IOException {
        RunOutcome plain = record(dir.resolve("a.jsonl"), false);
        RunOutcome faulty = record(dir.resolve("b.jsonl"), true);
        assertFalse(plain.finalHash().equals(faulty.finalHash()));
    }
}
