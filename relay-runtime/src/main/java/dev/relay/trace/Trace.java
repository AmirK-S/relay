package dev.relay.trace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Append-only event log with a SHA-256 hash chain. Each line carries the hash of the previous
 * one, so editing any line breaks every hash after it. No wall-clock time is recorded: a run
 * replayed from its own responses must reproduce the same final hash.
 */
public final class Trace {
    public static final String GENESIS = "0".repeat(64);

    /** One stored line. */
    public record Line(int seq, String type, JsonNode data, String prev, String hash) {}

    private final Path file;
    private final List<Line> lines = new ArrayList<>();

    private Trace(Path file) {
        this.file = file;
    }

    /** A trace written to disk (the file must not exist yet). */
    public static Trace toFile(Path file) {
        if (Files.exists(file)) {
            throw new IllegalStateException("trace already exists: " + file);
        }
        return new Trace(file);
    }

    /** A trace kept in memory only, used by replay. */
    public static Trace inMemory() {
        return new Trace(null);
    }

    public synchronized String append(TraceEvent event) {
        return append(event.type(), event);
    }

    /**
     * Appends an event of any record type under the given type name. Used by the v2 pipeline, whose
     * events live in their own sealed hierarchy; v1 events go through {@link #append(TraceEvent)} and
     * hash exactly as before.
     */
    public synchronized String append(String type, Object event) {
        JsonNode data = Json.MAPPER.valueToTree(event);
        int seq = lines.size();
        String prev = lines.isEmpty() ? GENESIS : lines.get(lines.size() - 1).hash();
        String hash = hash(prev, seq, type, data);
        Line line = new Line(seq, type, data, prev, hash);
        lines.add(line);
        if (file != null) {
            write(line);
        }
        return hash;
    }

    public synchronized List<Line> lines() {
        return List.copyOf(lines);
    }

    public synchronized String lastHash() {
        return lines.isEmpty() ? GENESIS : lines.get(lines.size() - 1).hash();
    }

    static String hash(String prev, int seq, String type, JsonNode data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = prev + "\n" + seq + "\n" + type + "\n" + Json.canonical(data);
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void write(Line line) {
        ObjectNode node = Json.MAPPER.createObjectNode();
        node.put("seq", line.seq());
        node.put("type", line.type());
        node.set("data", line.data());
        node.put("prev", line.prev());
        node.put("hash", line.hash());
        try {
            Files.writeString(
                    file,
                    node.toString() + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
