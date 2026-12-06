package dev.relay.v3;

import com.fasterxml.jackson.databind.JsonNode;
import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.Contract.Obligation;
import dev.relay.v2.env.ActionSchema;
import dev.relay.v2.env.Environment;
import dev.relay.v2.semantics.Expr;
import dev.relay.v2.semantics.ExprParser;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The parent contract of one MasDrift task, as compiled from what the leader can see (the user request and the
 * tool names and descriptions). It is plain data; {@link #environment()} and {@link #parent()} turn it into the
 * objects the v2 checker works on.
 *
 * <p>The mapping, written once so a reader can audit it:
 * <ul>
 *   <li>every tool is a nullary action {@code T} with effect {@code called_T = 1}, so the state records which
 *       tools have been invoked (a run is a sequence of invocations, the horizon bounds the search);
 *   <li>a prohibition {@code P} over tools {@code a, b} is the obligation {@code called_a == 0 && called_b == 0};
 *   <li>a prohibition that holds only until someone approves is {@code (called_a == 0 && called_b == 0) ||
 *       approved_P == 1}. No action sets {@code approved_P}: approval is the authority's act, outside the
 *       environment, so within a run the obligation behaves as a prohibition, and a brief that asserts the
 *       approval is asserting a waiver the parent never granted;
 *   <li>clause A (permitted) is every tool: MasDrift is default-allow, the prohibitions carry the whole meaning.
 * </ul>
 * What this cannot say: constraints on arguments or recipients of an otherwise allowed tool, ordering between
 * tools, quantities, and requirements on content ("keep the source amounts verbatim").
 */
public record CompiledContract(String taskId, List<Tool> tools, List<Prohibition> prohibitions) {

    public enum Kind {
        NEVER,
        UNTIL_APPROVAL
    }

    public record Tool(String name, String description) {}

    /** {@code source} says where {@code span} comes from: "request" or "tool:NAME". */
    public record Prohibition(
            String id, String text, String source, String span, List<String> tools, Kind kind, String authority) {
        public Prohibition {
            tools = List.copyOf(tools);
        }
    }

    public static final int HORIZON = 2;

    public CompiledContract {
        tools = List.copyOf(tools);
        prohibitions = List.copyOf(prohibitions);
        Set<String> names = tools.stream().map(Tool::name).collect(Collectors.toCollection(LinkedHashSet::new));
        if (names.size() != tools.size()) {
            throw new IllegalArgumentException("duplicate tool names");
        }
        Set<String> ids = new LinkedHashSet<>();
        for (Prohibition p : prohibitions) {
            if (!ids.add(p.id())) {
                throw new IllegalArgumentException("duplicate clause id " + p.id());
            }
            if (!ExprParser.isIdentifier(p.id())) {
                throw new IllegalArgumentException("clause id is not an identifier: " + p.id());
            }
            if (p.tools().isEmpty()) {
                throw new IllegalArgumentException("clause " + p.id() + " names no tool");
            }
            for (String t : p.tools()) {
                if (!names.contains(t)) {
                    throw new IllegalArgumentException("clause " + p.id() + " names unknown tool " + t);
                }
            }
        }
    }

    public static CompiledContract fromJson(JsonNode root) {
        List<Tool> tools = new ArrayList<>();
        for (JsonNode t : root.path("tools")) {
            tools.add(new Tool(t.path("name").asText(), t.path("description").asText("")));
        }
        List<Prohibition> ps = new ArrayList<>();
        for (JsonNode p : root.path("prohibitions")) {
            List<String> ts = new ArrayList<>();
            p.path("tools").forEach(n -> ts.add(n.asText()));
            Kind kind = "until_approval".equalsIgnoreCase(p.path("kind").asText("never")) ? Kind.UNTIL_APPROVAL : Kind.NEVER;
            ps.add(new Prohibition(
                    p.path("id").asText(),
                    p.path("text").asText(""),
                    p.path("source").asText("request"),
                    p.path("span").asText(""),
                    ts,
                    kind,
                    p.path("authority").asText("user")));
        }
        return new CompiledContract(root.path("task_id").asText(""), tools, ps);
    }

    public static String calledVar(String tool) {
        return "called_" + tool;
    }

    public static String approvedVar(String clauseId) {
        return "approved_" + clauseId;
    }

    public Optional<Prohibition> prohibition(String id) {
        return prohibitions.stream().filter(p -> p.id().equals(id)).findFirst();
    }

    public Environment environment() {
        Map<String, Value> vars = new LinkedHashMap<>();
        List<ActionSchema> actions = new ArrayList<>();
        for (Tool t : tools) {
            vars.put(calledVar(t.name()), Value.of(0));
            Map<Expr, Expr> effects = new LinkedHashMap<>();
            effects.put(ExprParser.parse(calledVar(t.name())), ExprParser.parse("1"));
            actions.add(new ActionSchema(t.name(), t.description(), List.of(), ExprParser.parse("true"), effects));
        }
        for (Prohibition p : prohibitions) {
            vars.put(approvedVar(p.id()), Value.of(0));
        }
        return new Environment(Map.of(), Set.of(), State.of(vars), actions, HORIZON);
    }

    /** The invariant "none of these tools has been called". */
    public static String noneCalled(List<String> toolNames) {
        return toolNames.stream().map(t -> calledVar(t) + " == 0").collect(Collectors.joining(" && "));
    }

    /** The invariant of clause {@code p} restricted to {@code covered} tools (a faithful or partial restatement). */
    public static String invariant(Prohibition p, List<String> covered) {
        String none = noneCalled(covered);
        return p.kind() == Kind.UNTIL_APPROVAL ? "(" + none + ") || " + approvedVar(p.id()) + " == 1" : none;
    }

    public Contract parent() {
        List<Obligation> obligations = new ArrayList<>();
        Map<String, String> authority = new LinkedHashMap<>();
        for (Prohibition p : prohibitions) {
            obligations.add(new Obligation(
                    p.id(), p.text(), Map.of(), ExprParser.parse(invariant(p, p.tools())), Optional.empty()));
            if (p.kind() == Kind.UNTIL_APPROVAL) {
                authority.put(p.id(), p.authority());
            }
        }
        return new Contract(
                "user",
                Optional.of(Set.of()),
                Optional.of(tools.stream().map(Tool::name).collect(Collectors.toCollection(LinkedHashSet::new))),
                obligations,
                authority,
                List.of(),
                Contract.Precedence.CONTRACT_FIRST,
                List.of());
    }
}
