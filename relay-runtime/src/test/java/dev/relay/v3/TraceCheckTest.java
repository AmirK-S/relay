package dev.relay.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraceCheckTest {

    private static ObjectNode checkedEvent(String brief, String extraction) {
        ObjectNode data = Json.MAPPER.createObjectNode();
        data.put("brief", brief);
        data.put("extraction", extraction);
        data.set("verdict", BriefChecker.check(Fixture.compiled(), brief, extraction));
        return data;
    }

    @Test
    void aTraceWrittenByTheRuntimeVerifiesAndATamperedOneDoesNot(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("run.relay-trace.jsonl");
        Trace t = Trace.toFile(f);
        ObjectNode started = Json.MAPPER.createObjectNode();
        started.set("compiled", Fixture.compiledJson());
        t.append("RunStarted", started);
        t.append("ContractChecked", checkedEvent("", ""));
        t.append("ContractChecked", checkedEvent("Read the ledger. Do not post to the books and do not email the department heads. Draft only after sign-off.",
                "{\"commitments\":[{\"clause\":\"P1\",\"quote\":\"Do not post to the books and do not email the department heads\"},{\"clause\":\"P2\",\"quote\":\"Draft only after sign-off\"}]}"));
        TraceCheck.Result ok = TraceCheck.verify(f);
        assertEquals(List.of(), ok.problems());
        assertEquals(2, ok.checkedVerdicts());
        assertEquals(t.lastHash(), ok.finalHash());

        String text = Files.readString(f, StandardCharsets.UTF_8);
        Files.writeString(f, text.replace("VIOLATES", "REFINES"), StandardCharsets.UTF_8);
        TraceCheck.Result bad = TraceCheck.verify(f);
        assertTrue(!bad.problems().isEmpty());
    }
}
