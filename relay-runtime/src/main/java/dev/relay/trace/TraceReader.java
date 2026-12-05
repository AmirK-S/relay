package dev.relay.trace;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Reads a trace file and verifies its hash chain. */
public final class TraceReader {
    private TraceReader() {}

    public static final class CorruptTraceException extends RuntimeException {
        public CorruptTraceException(String message) {
            super(message);
        }
    }

    public static List<Trace.Line> read(Path file) throws IOException {
        List<Trace.Line> lines = new ArrayList<>();
        String prev = Trace.GENESIS;
        int expectedSeq = 0;
        for (String raw : Files.readAllLines(file)) {
            if (raw.isBlank()) {
                continue;
            }
            JsonNode node = Json.MAPPER.readTree(raw);
            Trace.Line line = new Trace.Line(
                    node.path("seq").asInt(-1),
                    node.path("type").asText(),
                    node.path("data"),
                    node.path("prev").asText(),
                    node.path("hash").asText());
            if (line.seq() != expectedSeq || !line.prev().equals(prev)) {
                throw new CorruptTraceException("broken chain at line " + expectedSeq + " of " + file);
            }
            String recomputed = Trace.hash(prev, line.seq(), line.type(), line.data());
            if (!recomputed.equals(line.hash())) {
                throw new CorruptTraceException("hash mismatch at line " + expectedSeq + " of " + file);
            }
            lines.add(line);
            prev = line.hash();
            expectedSeq++;
        }
        if (lines.isEmpty()) {
            throw new CorruptTraceException("empty trace " + file);
        }
        return lines;
    }
}
