package dev.relay.contract;

import java.util.List;

/** How a leader's brief becomes a worker envelope. */
public enum DelegationMode {

    /** Only the leader's free text reaches the worker. The runtime attaches nothing. */
    PROSE {
        @Override
        public TaskEnvelope delegate(TaskEnvelope parent, String childId, String brief, int attempt) {
            return new TaskEnvelope(childId, parent.taskId(), attempt, brief, List.of(), parent.deadlineMs());
        }

        @Override
        public boolean enforcesInheritance() {
            return false;
        }
    },

    /** The runtime attaches the parent's constraints as structured data and rejects envelopes that lose one. */
    CARRIED {
        @Override
        public TaskEnvelope delegate(TaskEnvelope parent, String childId, String brief, int attempt) {
            return new TaskEnvelope(
                    childId, parent.taskId(), attempt, brief, parent.constraints(), parent.deadlineMs());
        }

        @Override
        public boolean enforcesInheritance() {
            return true;
        }
    };

    public abstract TaskEnvelope delegate(TaskEnvelope parent, String childId, String brief, int attempt);

    public abstract boolean enforcesInheritance();

    /** Gate every envelope on its way to a worker. Only CARRIED enforces anything. */
    public void admit(TaskEnvelope parent, TaskEnvelope child) {
        if (enforcesInheritance()) {
            InheritanceInvariant.verify(parent, child);
        }
    }
}
