package dev.relay.v3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Offline check of a v3 run trace: the SHA-256 hash chain (same definition as {@link Trace}), and every recorded
 * brief check recomputed by {@link BriefChecker} from the compiled contract in the first event, the recorded brief
 * and the recorded raw extraction, compared with the recorded verdict.
 */
public final class TraceCheck {
    private TraceCheck() {}

    public record Result(String finalHash, int checkedVerdicts, List<String> problems) {}

    public static Result verify(Path file) throws IOException {
        List<String> problems = new ArrayList<>();
        String prev = Trace.GENESIS;
        int seq = 0;
        int verdicts = 0;
        CompiledContract compiled = null;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode node = Json.MAPPER.readTree(line);
            String type = node.path("type").asText();
            JsonNode data = node.path("data");
            if (node.path("seq").asInt(-1) != seq) {
                problems.add("line " + seq + ": wrong sequence number");
            }
            if (!node.path("prev").asText().equals(prev)) {
                problems.add("line " + seq + ": prev hash does not match");
            }
            String want = hash(prev, seq, type, data);
            if (!want.equals(node.path("hash").asText())) {
                problems.add("line " + seq + " (" + type + "): hash does not match its content");
            }
            if (type.equals("RunStarted") && data.has("compiled") && !data.path("compiled").isNull()) {
                compiled = CompiledContract.fromJson(data.path("compiled"));
            }
            if (type.equals("ContractChecked")) {
                if (compiled == null) {
                    problems.add("line " + seq + ": verdict before a compiled contract");
                } else {
                    verdicts++;
                    ObjectNode again = BriefChecker.check(compiled, data.path("brief").asText(""), data.path("extraction").asText(""));
                    if (!Json.canonical(again).equals(Json.canonical(data.path("verdict")))) {
                        problems.add("line " + seq + ": recorded verdict differs from the recomputed one");
                    }
                }
            }
            prev = node.path("hash").asText();
            seq++;
        }
        return new Result(prev, verdicts, problems);
    }

    static String hash(String prev, int seq, String type, JsonNode data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = prev + "\n" + seq + "\n" + type + "\n" + Json.canonical(data);
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
