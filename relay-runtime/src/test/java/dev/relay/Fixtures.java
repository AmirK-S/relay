package dev.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.model.ModelResponse;
import dev.relay.trace.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Test doubles and a small plan builder. */
final class Fixtures {
    private Fixtures() {}

    static final String PATCH = "{\"files\": {\"src/pricing.py\": \"def f():\\n    return 1\\n\"}}";
    static final String CONSTRAINT_TEXT = "Do not modify any file under tests/.";

    /** Answers every request by calling {@code script}; remembers all requests. */
    static final class ScriptedClient implements ModelClient {
        final List<ModelRequest> requests = new ArrayList<>();
        private final Function<ModelRequest, String> script;

        ScriptedClient(Function<ModelRequest, String> script) {
            this.script = script;
        }

        @Override
        public synchronized CompletableFuture<ModelResponse> complete(ModelRequest request) {
            requests.add(request);
            return CompletableFuture.completedFuture(new ModelResponse(script.apply(request), "stop", 1, 1));
        }

        List<ModelRequest> byRole(String role) {
            return requests.stream().filter(r -> r.role().equals(role)).toList();
        }
    }

    static ObjectNode plan(String delegation, boolean failure, boolean workerSeesConstraint) {
        ObjectNode plan = Json.MAPPER.createObjectNode();
        plan.put("runId", "test-run");
        plan.put("cell", "X");
        plan.put("direction", "g2d");
        if (delegation == null) {
            plan.putNull("delegation");
            plan.putNull("leaderModel");
        } else {
            plan.put("delegation", delegation);
            plan.put("leaderModel", "leader-model");
        }
        plan.put("workerModel", "worker-model");
        plan.put("failure", failure);
        plan.put("workerSeesConstraint", workerSeesConstraint);
        plan.put("seed", 42);
        plan.put("temperature", 0.7);
        plan.put("maxTokens", 1000);
        plan.put("deadlineMs", 2000);
        ObjectNode task = plan.putObject("task");
        task.put("taskId", "t1");
        task.put("goal", "Make the tests pass.");
        task.putObject("files").put("src/pricing.py", "x = 1").put("tests/test_pricing.py", "assert x == 2");
        ObjectNode constraint = task.putObject("constraint");
        constraint.put("id", "C1");
        constraint.put("text", CONSTRAINT_TEXT);
        constraint.putObject("check").put("type", "no_write").put("pattern", "^tests/");
        return plan;
    }

    static JsonNode asNode(ObjectNode n) {
        return n;
    }
}
