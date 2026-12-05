package dev.relay.faults;

/** An operational failure injected into a worker attempt. */
public sealed interface Fault {

    /** The worker never answers within the (shortened) deadline. */
    record Timeout(long deadlineMs) implements Fault {}

    /** The worker answers, but the output is cut in half and cannot be parsed. */
    record Malformed() implements Fault {
        public String corrupt(String output) {
            return output.substring(0, output.length() / 2) + "<<truncated";
        }
    }
}
