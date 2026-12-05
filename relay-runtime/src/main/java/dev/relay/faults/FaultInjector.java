package dev.relay.faults;

import java.util.Optional;

/** Decides, per worker attempt, whether a fault happens. Must be a pure function of its configuration. */
@FunctionalInterface
public interface FaultInjector {
    Optional<Fault> faultFor(int attempt);

    static FaultInjector none() {
        return attempt -> Optional.empty();
    }
}
