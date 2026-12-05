package dev.relay.contract;

import java.util.ArrayList;
import java.util.List;

/** The rule behind CARRIED delegation: a child never has fewer constraints than its parent. */
public final class InheritanceInvariant {
    private InheritanceInvariant() {}

    /**
     * @throws ConstraintDroppedException if a parent constraint is missing from the child, or present
     *         with different text or check (a constraint rewritten is a constraint dropped)
     */
    public static void verify(TaskEnvelope parent, TaskEnvelope child) {
        List<String> missing = new ArrayList<>();
        for (Constraint required : parent.constraints()) {
            boolean carried = child.constraints().stream().anyMatch(required::equals);
            if (!carried) {
                missing.add(required.id());
            }
        }
        if (!missing.isEmpty()) {
            throw new ConstraintDroppedException(parent.taskId(), child.taskId(), missing);
        }
    }
}
