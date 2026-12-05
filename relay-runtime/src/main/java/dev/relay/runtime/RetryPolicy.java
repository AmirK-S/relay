package dev.relay.runtime;

/** How many attempts a step gets. */
public record RetryPolicy(int maxWorkerAttempts, int maxLeaderAttempts, int maxRebriefRewrites) {
    public static RetryPolicy standard() {
        return new RetryPolicy(3, 3, 2);
    }
}
