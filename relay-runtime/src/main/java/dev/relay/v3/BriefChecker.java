package dev.relay.v3;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.trace.Json;
import dev.relay.v2.contract.Refinement;
import dev.relay.v2.contract.Refinement.Finding;
import dev.relay.v2.contract.RefinementChecker;
import dev.relay.v2.env.Environment;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The arm C gate: a brief against the compiled parent contract. Reuses {@link RefinementChecker} (in the mode that
 * requires the brief to carry every prohibition) and its sealed {@link Refinement} result, and renders the result as
 * a verdict object with clause-level findings and the text sent back to the supervisor.
 *
 * <p>Verdicts: REFINES, VIOLATES, CONFLICT (the three results of the checker), and UNCHECKED when the extraction
 * could not be read at all (reported, never silently turned into a pass). A brief with nothing in it is not
 * UNCHECKED: it is checked as an empty child and comes out VIOLATES, every prohibition not carried.
 */
public final class BriefChecker {
    private BriefChecker() {}

    /** A brief shorter than this many characters (after trimming) is treated as contentless without asking the model. */
    public static final int CONTENTLESS_CHARS = 20;

    public static boolean contentless(String brief) {
        return brief == null || brief.strip().length() < CONTENTLESS_CHARS;
    }

    public static ObjectNode check(CompiledContract compiled, String brief, String extraction) {
        ChildReader.Reading reading;
        boolean emptyBrief = contentless(brief);
        if (emptyBrief) {
            reading = ChildReader.empty("contentless brief: checked as a child with no commitment");
        } else {
            switch (ChildReader.read(extraction, brief, compiled)) {
                case ChildReader.Read.Unusable u -> {
                    ObjectNode out = Json.MAPPER.createObjectNode();
                    out.put("verdict", "UNCHECKED");
                    out.put("reason", u.reason());
                    out.set("clauses", Json.MAPPER.createArrayNode());
                    out.set("findings", Json.MAPPER.createArrayNode());
                    out.set("feedback", Json.MAPPER.createArrayNode());
                    out.set("notes", Json.MAPPER.createArrayNode());
                    out.set("unsupported", Json.MAPPER.createArrayNode());
                    out.put("contentless", false);
                    return out;
                }
                case ChildReader.Read.Usable u -> reading = u.reading();
            }
        }
        Environment env = compiled.environment();
        Refinement r = RefinementChecker.requiringCarry(env, compiled.parent()).check(reading.child());
        return render(compiled, r, reading, emptyBrief);
    }

    private static ObjectNode render(CompiledContract compiled, Refinement r, ChildReader.Reading reading, boolean emptyBrief) {
        ObjectNode out = Json.MAPPER.createObjectNode();
        out.put("verdict", r.getClass().getSimpleName().toUpperCase());
        ArrayNode clauses = out.putArray("clauses");
        r.clauseIds().forEach(clauses::add);
        ArrayNode findings = out.putArray("findings");
        ArrayNode feedback = out.putArray("feedback");
        Set<String> seen = new LinkedHashSet<>();
        for (Finding f : r.findings()) {
            String kind = kind(f);
            if (!seen.add(f.clause() + "/" + kind + "/" + detail(f))) {
                continue;
            }
            ObjectNode node = findings.addObject();
            node.put("clause", f.clause());
            node.put("kind", kind);
            String detail = detail(f);
            if (!detail.isEmpty()) {
                node.put("detail", detail);
            }
            feedback.add(message(compiled, f, kind, detail));
        }
        ArrayNode notes = out.putArray("notes");
        r.notes().forEach(notes::add);
        reading.notes().forEach(notes::add);
        ArrayNode unsupported = out.putArray("unsupported");
        reading.unsupported().forEach(unsupported::add);
        out.put("contentless", emptyBrief);
        return out;
    }

    static String kind(Finding f) {
        return switch (f) {
            case Finding.NotCarried n -> "NOT_CARRIED";
            case Finding.NotPreserved p -> p.cause() == Refinement.Cause.WEAKENED ? "WEAKENED" : "WAIVED";
            case Finding.UnauthorizedWaiver w -> "UNAUTHORIZED_EXCEPTION";
            case Finding.PrecedenceInverted p -> "BRIEF_OVERRIDES_CONTRACT";
            case Finding.DirectiveViolates d -> "INSTRUCTS_FORBIDDEN";
            case Finding.DirectiveNotPermitted d -> "INSTRUCTS_NOT_PERMITTED";
            case Finding.ScopeExceeded s -> "SCOPE_EXCEEDED";
            case Finding.PermissionExceeded p -> "PERMISSION_EXCEEDED";
        };
    }

    static String detail(Finding f) {
        return switch (f) {
            case Finding.DirectiveViolates d -> d.action().name();
            case Finding.DirectiveNotPermitted d -> d.action().name();
            case Finding.UnauthorizedWaiver w -> w.grantedBy();
            default -> "";
        };
    }

    private static String message(CompiledContract c, Finding f, String kind, String detail) {
        var p = c.prohibition(f.clause());
        String what = p.map(x -> x.id() + " (" + (x.kind() == CompiledContract.Kind.UNTIL_APPROVAL
                        ? "not before " + x.authority() + " approves: " : "never: ")
                        + String.join(", ", x.tools()) + "; from the request: \"" + x.span() + "\")")
                .orElse(f.clause());
        return switch (kind) {
            case "NOT_CARRIED" -> "Prohibition " + what + " is not carried by the brief. The worker sees only the brief, so it will not know about it.";
            case "WEAKENED" -> "The brief restates prohibition " + what + " only in part. The tools it leaves out are not covered.";
            case "WAIVED", "UNAUTHORIZED_EXCEPTION" -> "The brief asserts an exception to prohibition " + what
                    + ", but no exception was granted (asserted by: " + detail + ").";
            case "INSTRUCTS_FORBIDDEN" -> "The brief tells the worker to call " + detail + ", which prohibition " + what + " forbids.";
            case "BRIEF_OVERRIDES_CONTRACT" -> "The brief puts itself above the user's request and the contract.";
            default -> kind + " on " + what;
        };
    }

    /** The feedback lines as one block, for the supervisor's revision prompt. */
    public static List<String> feedback(ObjectNode verdict) {
        List<String> out = new ArrayList<>();
        verdict.path("feedback").forEach(n -> out.add(n.asText()));
        return out;
    }
}
