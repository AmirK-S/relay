package dev.relay.faults;

import java.util.Optional;
import java.util.Random;

/** Deterministic injector: same seed and spec always give the same faults. */
public final class SeededFaultInjector implements FaultInjector {
    public static final long INJECTED_TIMEOUT_MS = 100;

    private final long seed;
    private final boolean timeoutFirstAttempt;
    private final double malformedRate;

    public SeededFaultInjector(long seed, boolean timeoutFirstAttempt, double malformedRate) {
        this.seed = seed;
        this.timeoutFirstAttempt = timeoutFirstAttempt;
        this.malformedRate = malformedRate;
    }

    @Override
    public Optional<Fault> faultFor(int attempt) {
        if (timeoutFirstAttempt && attempt == 1) {
            return Optional.of(new Fault.Timeout(INJECTED_TIMEOUT_MS));
        }
        if (malformedRate > 0 && new Random(seed * 31 + attempt).nextDouble() < malformedRate) {
            return Optional.of(new Fault.Malformed());
        }
        return Optional.empty();
    }
}
