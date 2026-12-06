package dev.relay.v3.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.trace.Json;
import dev.relay.v3.BriefChecker;
import dev.relay.v3.CompiledContract;
import dev.relay.v3.TraceCheck;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Command line for v3. Run with {@code java -cp relay.jar dev.relay.v3.cli.RelayV3 <command>}.
 *
 * <pre>
 * check         reads one JSON object on stdin, writes one verdict JSON object on stdout:
 *                 {"compiled": {...}, "brief": "...", "extraction": "raw model output"}      (child read from the output)
 *                 {"compiled": {...}, "brief": "...", "child": {...extraction object...}}    (child given as JSON)
 * verify        --dir DIR [--out F]     hash chain of every *.relay-trace.jsonl, and every recorded verdict recomputed
 *                                       from its recorded brief and extraction; prints one "run_id hash" line each
 * </pre>
 */
public final class RelayV3 {
    private RelayV3() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: RelayV3 check | verify --dir DIR [--out F]");
            System.exit(2);
        }
        switch (args[0]) {
            case "check" -> check();
            case "verify" -> verify(args);
            default -> {
                System.err.println("unknown command " + args[0]);
                System.exit(2);
            }
        }
    }

    static void check() throws IOException {
        JsonNode in = Json.MAPPER.readTree(new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
        ObjectNode out = checkOne(in);
        System.out.println(out.toString());
    }

    public static ObjectNode checkOne(JsonNode in) {
        CompiledContract compiled = CompiledContract.fromJson(in.path("compiled"));
        String brief = in.path("brief").asText("");
        String extraction = in.has("child") ? in.path("child").toString() : in.path("extraction").asText("");
        return BriefChecker.check(compiled, brief, extraction);
    }

    static void verify(String[] args) throws IOException {
        Path dir = null;
        Path outFile = null;
        for (int i = 1; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "--dir" -> dir = Path.of(args[i + 1]);
                case "--out" -> outFile = Path.of(args[i + 1]);
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (dir == null) {
            throw new IllegalArgumentException("--dir is required");
        }
        List<Path> files;
        try (Stream<Path> s = Files.walk(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".relay-trace.jsonl")).sorted().toList();
        }
        StringBuilder sb = new StringBuilder();
        int bad = 0;
        for (Path f : files) {
            TraceCheck.Result r = TraceCheck.verify(f);
            String id = dir.relativize(f).toString().replace(".relay-trace.jsonl", "");
            sb.append(id).append('\t').append(r.finalHash()).append('\t').append(r.checkedVerdicts()).append('\n');
            if (!r.problems().isEmpty()) {
                bad++;
                r.problems().forEach(p -> System.err.println(id + ": " + p));
            }
        }
        if (outFile != null) {
            Files.writeString(outFile, sb.toString(), StandardCharsets.UTF_8);
        } else {
            System.out.print(sb);
        }
        System.err.println("verified " + files.size() + " traces, " + bad + " with problems");
        if (bad > 0) {
            System.exit(1);
        }
    }
}
