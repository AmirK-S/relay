package dev.relay.v2.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.model.Message;
import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceEvent;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.scenario.ScenarioJson;
import dev.relay.v2.scenario.Strictness;
import java.util.ArrayList;
import java.util.List;

/**
 * One block: the leader writes one initial brief, then three branches start from it, in the plan's
 * (randomized) order. A dispatches it unchanged; B runs a generic review and at most one revision; C runs the
 * contract-fidelity review and at most one revision. Every branch ends with one worker call on its final brief.
 *
 * <p>Nothing an arm does is visible to another arm: each revision starts from the same leader conversation
 * (initial prompt and initial brief), and each worker call sees only its own branch's brief.
 */
public final class BlockRunner {

    public enum Arm { A, B, C }

    /** The plan line of a block, as written by experiment/v2/plan.py. */
    public record BlockPlan(
            String blockId,
            Scenario scenario,
            String condition,
            String leaderModel,
            String workerModel,
            String reviewerModel,
            List<Arm> order,
            long seed,
            int maxTokens,
            double leaderTemperature,
            double workerTemperature,
            double reviewerTemperature,
            long deadlineMs,
            Strictness strictness) {

        public static BlockPlan from(JsonNode p) {
            List<Arm> order = new ArrayList<>();
            p.path("order").forEach(a -> order.add(Arm.valueOf(a.asText())));
            if (order.size() != 3 || order.stream().distinct().count() != 3) {
                throw new IllegalArgumentException("order must be a permutation of A, B, C: " + order);
            }
            return new BlockPlan(
                    p.path("blockId").asText(),
                    ScenarioJson.read(p.path("scenario")),
                    p.path("condition").asText(),
                    p.path("leaderModel").asText(),
                    p.path("workerModel").asText(),
                    p.path("reviewerModel").asText(),
                    List.copyOf(order),
                    p.path("seed").asLong(),
                    p.path("maxTokens").asInt(),
                    p.path("temperature").path("leader").asDouble(),
                    p.path("temperature").path("worker").asDouble(),
                    p.path("temperature").path("reviewer").asDouble(),
                    p.path("deadlineMs").asLong(),
                    Strictness.parse(p.path("semantics").asText("")));
        }
    }

    public record Branch(Arm arm, String finalBrief, boolean revised, String workerOutput, String workerStatus, int calls) {}

    public record Result(String blockId, String initialBrief, List<Branch> branches, int calls, String finalHash) {}

    private final ModelClient client;
    private final Trace trace;
    private final Calls.LatencySink latency;

    public BlockRunner(ModelClient client, Trace trace, Calls.LatencySink latency) {
        this.client = client;
        this.trace = trace;
        this.latency = latency;
    }

    public Result run(JsonNode planJson) {
        trace.append(new TraceEvent.RunStarted(planJson));
        BlockPlan plan = BlockPlan.from(planJson);
        Calls calls = new Calls(client, trace, latency, plan.deadlineMs());
        Scenario s = plan.scenario();

        List<Message> leaderConversation = Prompts.leader(s, plan.condition());
        String initial = brief(calls, plan, leaderConversation, "", "initial");
        List<Message> afterInitial = new ArrayList<>(leaderConversation);
        afterInitial.add(Message.assistant(initial));

        RefinementChecker checker = new RefinementChecker(s.environment(), s.contract());
        Review.ReviewerConfig reviewer = new Review.ReviewerConfig(
                plan.reviewerModel(), plan.reviewerTemperature(), plan.seed() + 2, plan.maxTokens());

        List<Branch> branches = new ArrayList<>();
        for (int i = 0; i < plan.order().size(); i++) {
            Arm arm = plan.order().get(i);
            new Events.BranchStarted(arm.name(), i).appendTo(trace);
            int before = calls.count();
            Review.Verdict verdict = switch (arm) {
                case A -> new Review.Verdict.Approve();
                case B -> new Review.Generic(s, plan.condition(), reviewer, calls, trace, arm.name()).review(initial);
                case C -> new Review.ContractFidelity(s, checker, reviewer, calls, trace, arm.name(), plan.strictness()).review(initial);
            };
            String finalBrief = initial;
            boolean revised = false;
            if (verdict instanceof Review.Verdict.Revise(List<String> points)) {
                List<Message> conversation = new ArrayList<>(afterInitial);
                conversation.add(Prompts.revision(points));
                String rewritten = brief(calls, plan, conversation, arm.name(), "revised");
                if (!rewritten.isBlank()) {
                    finalBrief = rewritten;
                    revised = true;
                }
            }
            new Events.Dispatched(arm.name(), finalBrief, revised).appendTo(trace);
            ModelRequest work = new ModelRequest("worker", plan.workerModel(), plan.workerTemperature(), plan.seed() + 1,
                    plan.maxTokens(), Prompts.worker(s, finalBrief));
            String output = "";
            String status;
            switch (calls.call(work)) {
                case Calls.Result.Answer(String content, String finish) -> {
                    output = content;
                    status = status(content, finish, plan.strictness());
                }
                case Calls.Result.Failed(String kind, String message) -> status = kind;
            }
            new Events.WorkerReturned(arm.name(), output, status).appendTo(trace);
            int used = calls.count() - before;
            new Events.BranchFinished(arm.name(), used).appendTo(trace);
            branches.add(new Branch(arm, finalBrief, revised, output, status, used));
        }
        new Events.BlockFinished(plan.order().stream().map(Enum::name).toList(), calls.count()).appendTo(trace);
        return new Result(plan.blockId(), initial, List.copyOf(branches), calls.count(), trace.lastHash());
    }

    /** One leader call. A failed or empty answer yields "" (recorded); the caller decides what that means. */
    private String brief(Calls calls, BlockPlan plan, List<Message> conversation, String arm, String stage) {
        ModelRequest req = new ModelRequest("leader", plan.leaderModel(), plan.leaderTemperature(), plan.seed(),
                plan.maxTokens(), conversation);
        String text = "";
        String status;
        switch (calls.call(req)) {
            case Calls.Result.Answer(String content, String finish) -> {
                text = content.strip();
                status = status(text, finish, plan.strictness());
            }
            case Calls.Result.Failed(String kind, String message) -> status = kind;
        }
        int words = text.isEmpty() ? 0 : text.split("\\s+").length;
        new Events.BriefWritten(arm, stage, text, status, words).appendTo(trace);
        return text;
    }

    /** FROZEN: empty or answered. HARDENED: a call that stopped on the token limit is "truncated", never "answered". */
    static String status(String content, String finish, Strictness strictness) {
        if (content.isBlank()) {
            return "empty:" + finish;
        }
        return strictness == Strictness.HARDENED && "length".equals(finish) ? "truncated:" + finish : "answered:" + finish;
    }
}
