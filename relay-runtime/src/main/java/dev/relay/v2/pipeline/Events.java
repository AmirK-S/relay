package dev.relay.v2.pipeline;

import java.util.List;

/**
 * v2 trace events. Model calls reuse the v1 {@code PromptSent} and {@code ModelResponded} events, so the v1
 * cassette replays them; everything else is here. No wall-clock time is recorded in the hash chain.
 */
public sealed interface Events {

    default String type() {
        return getClass().getSimpleName();
    }

    default void appendTo(dev.relay.trace.Trace trace) {
        trace.append(type(), this);
    }

    /** Provider metadata for one call, after its ModelResponded. */
    record CallMetered(
            int callId,
            String servedModel,
            int promptTokens,
            int completionTokens,
            int reasoningTokens,
            int transportAttempts) implements Events {}

    /** A leader brief: the shared initial one ({@code arm} empty) or a branch's revision. */
    record BriefWritten(String arm, String stage, String brief, String status, int words) implements Events {}

    record BranchStarted(String arm, int position) implements Events {}

    /** What the branch's reviewer returned, in the common shape the leader would see. */
    record ReviewReturned(String arm, String verdict, List<String> points, String detail) implements Events {}

    /** The deterministic part of arm C: the verdict of the refinement check on the extracted commitments. */
    record GateChecked(
            String arm, String verdict, List<String> clauses, List<String> findings, List<String> notes, int universe)
            implements Events {}

    record Dispatched(String arm, String brief, boolean revised) implements Events {}

    record WorkerReturned(String arm, String output, String status) implements Events {}

    record BranchFinished(String arm, int calls) implements Events {}

    record BlockFinished(List<String> order, int calls) implements Events {}
}
