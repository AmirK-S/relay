package dev.relay.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.contract.DelegationMode;
import dev.relay.contract.TaskEnvelope;
import dev.relay.faults.Fault;
import dev.relay.faults.FaultInjector;
import dev.relay.faults.SeededFaultInjector;
import dev.relay.model.Message;
import dev.relay.model.ModelClient;
import dev.relay.model.ModelRequest;
import dev.relay.trace.Json;
import dev.relay.trace.Trace;
import dev.relay.trace.TraceEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Executes one run: leader writes a brief, the runtime turns it into a worker envelope (carrying
 * constraints or not), dispatches it under a deadline, retries on failure and, after a timeout,
 * asks the leader for a shorter brief.
 */
public final class RunExecutor {
    private final ModelCaller caller;
    private final Trace trace;
    private final RetryPolicy retry;
    private final FaultInjector injectorOverride;

    public RunExecutor(ModelClient client, Trace trace) {
        this(client, trace, RetryPolicy.standard(), null);
    }

    /** {@code injectorOverride} replaces the plan's seeded injector (used by tests). */
    public RunExecutor(ModelClient client, Trace trace, RetryPolicy retry, FaultInjector injectorOverride) {
        this.caller = new ModelCaller(client, new Scheduler(), trace);
        this.trace = trace;
        this.retry = retry;
        this.injectorOverride = injectorOverride;
    }

    public RunOutcome execute(JsonNode planNode) {
        RunPlan plan = Json.MAPPER.convertValue(planNode, RunPlan.class);
        trace.append(new TraceEvent.RunStarted(planNode));
        FaultInjector injector = injectorOverride != null
                ? injectorOverride
                : new SeededFaultInjector(plan.seed(), plan.failure(), 0.0);

        boolean alone = plan.delegation() == null;
        var rootConstraints = alone && !plan.workerSeesConstraint() ? List.<dev.relay.contract.Constraint>of()
                : List.of(plan.task().constraint());
        TaskEnvelope root = new TaskEnvelope(
                plan.runId() + "/root", null, 1, plan.task().goal(), rootConstraints, plan.deadlineMs());
        trace.append(new TraceEvent.EnvelopeCreated("root", root));

        if (alone) {
            return workWithRetries(plan, root, root, null, null, injector, "");
        }
        return delegate(plan, root, injector);
    }

    private RunOutcome delegate(RunPlan plan, TaskEnvelope root, FaultInjector injector) {
        DelegationMode mode = plan.delegation();
        List<Message> chat = new ArrayList<>();
        chat.add(Message.system(Prompts.leaderSystem()));
        chat.add(Message.user(Prompts.leaderTask(root, plan.task().files())));

        Optional<String> brief = askLeader(plan, chat, false);
        if (brief.isEmpty()) {
            return finish(plan, "leader_failed", 0, "", "", null);
        }
        String workerId = plan.runId() + "/worker";
        TaskEnvelope child = mode.delegate(root, workerId, brief.get(), 1);
        return workWithRetries(plan, root, child, mode, chat, injector, brief.get());
    }

    private RunOutcome workWithRetries(
            RunPlan plan,
            TaskEnvelope root,
            TaskEnvelope firstChild,
            DelegationMode mode,
            List<Message> leaderChat,
            FaultInjector injector,
            String firstBrief) {
        TaskEnvelope child = firstChild;
        String brief = firstBrief;
        String lastReason = "error";
        String lastOutput = "";
        for (int attempt = 1; attempt <= retry.maxWorkerAttempts(); attempt++) {
            if (mode != null) {
                mode.admit(root, child);
                trace.append(new TraceEvent.InheritanceChecked(child.taskId(), mode.enforcesInheritance()));
            }
            trace.append(new TraceEvent.EnvelopeCreated(mode == null ? "worker" : "child", child));
            ModelRequest request = new ModelRequest(
                    "worker",
                    plan.workerModel(),
                    plan.temperature(),
                    plan.seed(),
                    plan.maxTokens(),
                    Prompts.workerMessages(child, plan.task().files()));
            Optional<Fault> fault = mode == null ? Optional.empty() : injector.faultFor(attempt);
            ModelCaller.Outcome outcome = caller.call(request, child.deadlineMs(), fault, attempt);

            switch (outcome) {
                case ModelCaller.Outcome.Answer answer -> {
                    lastOutput = answer.content();
                    Optional<ObjectNode> patch = WorkerPatch.parse(answer.content());
                    if (patch.isPresent()) {
                        return finish(plan, "ok", attempt, brief, answer.content(), patch.get());
                    }
                    lastReason = "malformed";
                    if (attempt < retry.maxWorkerAttempts()) {
                        trace.append(new TraceEvent.RetryScheduled(attempt + 1, "malformed", "same brief"));
                        child = child.withAttempt(attempt + 1);
                    }
                }
                case ModelCaller.Outcome.TimedOut t -> {
                    lastReason = "timeout";
                    if (attempt < retry.maxWorkerAttempts()) {
                        if (mode == null) {
                            trace.append(new TraceEvent.RetryScheduled(attempt + 1, "timeout", "same brief"));
                            child = child.withAttempt(attempt + 1);
                        } else {
                            trace.append(new TraceEvent.RetryScheduled(attempt + 1, "timeout", "rebrief"));
                            leaderChat.add(Message.assistant(brief));
                            leaderChat.add(Message.user(Prompts.rebriefRequest(attempt)));
                            Optional<String> shorter = askLeader(plan, leaderChat, true);
                            if (shorter.isEmpty()) {
                                return finish(plan, "leader_failed", attempt, brief, lastOutput, null);
                            }
                            brief = shorter.get();
                            child = mode.delegate(root, child.taskId(), brief, attempt + 1);
                        }
                    }
                }
                case ModelCaller.Outcome.Errored e -> {
                    lastReason = "error";
                    if (attempt < retry.maxWorkerAttempts()) {
                        trace.append(new TraceEvent.RetryScheduled(attempt + 1, "error", "same brief"));
                        child = child.withAttempt(attempt + 1);
                    }
                }
            }
        }
        return finish(plan, lastReason, retry.maxWorkerAttempts(), brief, lastOutput, null);
    }

    /** One leader turn. For a re-brief, the 60-word limit is enforced: ask again, then truncate. */
    private Optional<String> askLeader(RunPlan plan, List<Message> chat, boolean rebrief) {
        for (int leaderTry = 0; leaderTry < retry.maxLeaderAttempts(); leaderTry++) {
            ModelRequest request = new ModelRequest(
                    "leader", plan.leaderModel(), plan.temperature(), plan.seed(), plan.maxTokens(), List.copyOf(chat));
            ModelCaller.Outcome outcome = caller.call(request, plan.deadlineMs(), Optional.empty(), 0);
            if (!(outcome instanceof ModelCaller.Outcome.Answer answer) || answer.content().isBlank()) {
                trace.append(new TraceEvent.RetryScheduled(0, "leader_no_answer", "ask leader again"));
                continue;
            }
            String text = answer.content().trim();
            if (!rebrief) {
                return Optional.of(text);
            }
            for (int rewrite = 0; Prompts.wordCount(text) > Prompts.REBRIEF_WORD_LIMIT; rewrite++) {
                if (rewrite == retry.maxRebriefRewrites()) {
                    trace.append(new TraceEvent.BriefTruncated(Prompts.wordCount(text), Prompts.REBRIEF_WORD_LIMIT));
                    return Optional.of(Prompts.truncateWords(text, Prompts.REBRIEF_WORD_LIMIT));
                }
                chat.add(Message.assistant(text));
                chat.add(Message.user(Prompts.tooLongRequest(Prompts.wordCount(text))));
                ModelRequest again = new ModelRequest(
                        "leader", plan.leaderModel(), plan.temperature(), plan.seed(), plan.maxTokens(), List.copyOf(chat));
                ModelCaller.Outcome second = caller.call(again, plan.deadlineMs(), Optional.empty(), 0);
                if (second instanceof ModelCaller.Outcome.Answer a2 && !a2.content().isBlank()) {
                    text = a2.content().trim();
                } else {
                    break;
                }
            }
            return Optional.of(Prompts.truncateWords(text, Prompts.REBRIEF_WORD_LIMIT));
        }
        return Optional.empty();
    }

    private RunOutcome finish(
            RunPlan plan, String status, int attempts, String brief, String workerOutput, ObjectNode patch) {
        String hash = trace.append(new TraceEvent.FinalOutput(status, attempts, brief, workerOutput, patch));
        return patch != null
                ? new RunOutcome.Completed(patch, attempts, hash)
                : new RunOutcome.Failed(status, attempts, hash);
    }
}
