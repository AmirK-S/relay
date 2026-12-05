package dev.relay.contract;

import java.util.List;

/** Thrown when a child envelope does not carry every constraint of its parent. */
public final class ConstraintDroppedException extends RuntimeException {
    private final transient List<String> missingIds;

    public ConstraintDroppedException(String parentId, String childId, List<String> missingIds) {
        super("child " + childId + " dropped constraint(s) " + missingIds + " of parent " + parentId);
        this.missingIds = List.copyOf(missingIds);
    }

    public List<String> missingIds() {
        return missingIds;
    }
}
