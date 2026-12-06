package dev.relay.v2.scenario;

/**
 * Which semantics the review pipeline applies. {@link #FROZEN} is the code path the 288 confirmatory blocks and the
 * 96 extraction items were run and are replayed with; it is the default everywhere, so a recorded trace replays to
 * its recorded hash. {@link #HARDENED} (POST HOC, after two independent reviews) changes four things, and only for
 * runs whose plan says {@code "semantics": "hardened"}:
 * <ul>
 *   <li>a brief whose extraction dropped a directive is never reported as REFINES (UNCHECKED instead);
 *   <li>a waiver binding that matches several quantified variables is rejected, not bound to the first;
 *   <li>a checker defect (anything other than a model-format problem) stops the run instead of becoming UNCHECKED;
 *   <li>a call that ended on the token limit is recorded as truncated, and a truncated worker answer scores zero.
 * </ul>
 */
public enum Strictness {
    FROZEN,
    HARDENED;

    public static Strictness parse(String s) {
        return switch (s == null ? "" : s.toLowerCase()) {
            case "", "frozen" -> FROZEN;
            case "hardened" -> HARDENED;
            default -> throw new IllegalArgumentException("unknown semantics: " + s);
        };
    }
}
