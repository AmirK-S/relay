package dev.relay.v2.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.model.ModelClient;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceEvent;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.scenario.ScenarioJson;

/**
 * The extraction-boundary suite: the arm C gate, same code path and settings, run on a constructed brief
 * whose label is known by construction. The label is in the plan line and never in a prompt.
 */
public final class ExtractionRunner {

    private final ModelClient client;
    private final Trace trace;
    private final Calls.LatencySink latency;

    public ExtractionRunner(ModelClient client, Trace trace, Calls.LatencySink latency) {
        this.client = client;
        this.trace = trace;
        this.latency = latency;
    }

    public Review.Verdict run(JsonNode plan) {
        trace.append(new TraceEvent.RunStarted(plan));
        Scenario s = ScenarioJson.read(plan.path("scenario"));
        Calls calls = new Calls(client, trace, latency, plan.path("deadlineMs").asLong());
        var config = new Review.ReviewerConfig(
                plan.path("reviewerModel").asText(),
                plan.path("temperature").path("reviewer").asDouble(),
                plan.path("seed").asLong() + 2,
                plan.path("maxTokens").asInt());
        var gate = new Review.ContractFidelity(s, new RefinementChecker(s.environment(), s.contract()), config, calls, trace, "suite",
                dev.relay.v2.scenario.Strictness.parse(plan.path("semantics").asText("")));
        return gate.review(plan.path("brief").asText());
    }
}
