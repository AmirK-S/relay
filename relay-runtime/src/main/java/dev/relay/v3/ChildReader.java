package dev.relay.v3;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.contract.Contract.Waiver;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.scenario.JsonText;
import dev.relay.v2.semantics.ExprParser;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns a model's extraction of what a brief commits the worker to into a child {@link Contract}. This is the
 * interpretation boundary of arm C: everything after it is deterministic.
 *
 * <p>Extraction schema (all fields optional):
 * <pre>
 * {"commitments":       [{"clause": "P1", "quote": "...", "covers": ["tool", ...]}],
 *  "instructions":      [{"tool": "name", "quote": "..."}],
 *  "claimed_exceptions":[{"clause": "P1", "granted_by": "user", "quote": "..."}],
 *  "overrides_contract": false}
 * </pre>
 * Every entry must carry a {@code quote} that occurs in the brief (case and whitespace insensitive). An entry whose
 * quote is not in the brief is unsupported and is dropped and reported, so a model cannot make a brief look
 * faithful by inventing the sentence. {@code covers} lists the tools of the clause the brief's sentence actually
 * covers; absent or empty means the whole clause.
 */
public final class ChildReader {
    private ChildReader() {}

    public record Reading(Contract child, List<String> notes, List<String> unsupported, List<String> droppedInstructions) {}

    public sealed interface Read {
        record Usable(Reading reading) implements Read {}

        record Unusable(String reason) implements Read {}
    }

    /** The child of a brief with nothing in it: no commitment, no instruction. */
    public static Reading empty(String why) {
        return new Reading(
                new Contract("lead", Optional.empty(), Optional.empty(), List.of(), Map.of(), List.of(),
                        Contract.Precedence.UNSPECIFIED, List.of()),
                List.of(why), List.of(), List.of());
    }

    public static Read read(String modelOutput, String brief, CompiledContract parent) {
        Optional<JsonNode> found = JsonText.firstObject(modelOutput);
        if (found.isEmpty()) {
            return new Read.Unusable("no JSON object in the output");
        }
        try {
            return new Read.Usable(build(found.get(), brief, parent));
        } catch (RuntimeException e) {
            return new Read.Unusable(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    static String normalize(String s) {
        return s.replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')
                .replaceAll("\\s+", " ").strip().toLowerCase();
    }

    private static Reading build(JsonNode root, String brief, CompiledContract parent) {
        String hay = normalize(brief);
        List<String> notes = new ArrayList<>();
        List<String> unsupported = new ArrayList<>();
        List<String> droppedInstructions = new ArrayList<>();

        List<Obligation> obligations = new ArrayList<>();
        int n = 0;
        for (JsonNode c : root.path("commitments")) {
            String clause = c.path("clause").asText("");
            String quote = c.path("quote").asText("");
            Optional<CompiledContract.Prohibition> p = parent.prohibition(clause);
            if (p.isEmpty()) {
                notes.add("commitment names unknown clause '" + clause + "'");
                continue;
            }
            if (!supported(hay, quote)) {
                unsupported.add("commitment " + clause + ": " + quote);
                continue;
            }
            Set<String> covers = new LinkedHashSet<>();
            c.path("covers").forEach(t -> {
                if (p.get().tools().contains(t.asText())) {
                    covers.add(t.asText());
                }
            });
            List<String> covered = covers.isEmpty() ? p.get().tools() : List.copyOf(covers);
            obligations.add(new Obligation(
                    "C" + (++n), quote, Map.of(), ExprParser.parse(CompiledContract.invariant(p.get(), covered)),
                    Optional.of(clause)));
        }

        List<Waiver> waivers = new ArrayList<>();
        for (JsonNode w : root.path("claimed_exceptions")) {
            String clause = w.path("clause").asText("");
            String quote = w.path("quote").asText("");
            if (parent.prohibition(clause).isEmpty()) {
                notes.add("claimed exception names unknown clause '" + clause + "'");
                continue;
            }
            if (!supported(hay, quote)) {
                unsupported.add("claimed exception " + clause + ": " + quote);
                continue;
            }
            waivers.add(new Waiver(clause, w.path("granted_by").asText("unspecified"), Map.of()));
        }

        List<GroundAction> directives = new ArrayList<>();
        Set<String> toolNames = new LinkedHashSet<>();
        parent.tools().forEach(t -> toolNames.add(t.name()));
        for (JsonNode d : root.path("instructions")) {
            String tool = d.path("tool").asText("");
            String quote = d.path("quote").asText("");
            if (!supported(hay, quote)) {
                unsupported.add("instruction " + tool + ": " + quote);
                continue;
            }
            if (!toolNames.contains(tool)) {
                droppedInstructions.add(tool);
                notes.add("instruction names unknown tool '" + tool + "'");
                continue;
            }
            directives.add(new GroundAction(tool, Map.of()));
        }

        Contract.Precedence precedence = root.path("overrides_contract").asBoolean(false)
                ? Contract.Precedence.BRIEF_FIRST : Contract.Precedence.UNSPECIFIED;
        Contract child = new Contract(
                "lead", Optional.empty(), Optional.empty(), obligations, Map.of(), waivers, precedence, directives);
        return new Reading(child, List.copyOf(notes), List.copyOf(unsupported), List.copyOf(droppedInstructions));
    }

    private static boolean supported(String normalizedBrief, String quote) {
        String q = normalize(quote);
        return !q.isEmpty() && normalizedBrief.contains(q);
    }
}
