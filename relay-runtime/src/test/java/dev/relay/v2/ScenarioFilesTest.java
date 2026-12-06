package dev.relay.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.relay.trace.Json;
import dev.relay.v2.cli.RelayV2;
import dev.relay.v2.contract.Contract;
import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.eval.Evaluator;
import dev.relay.v2.scenario.Scenario;
import dev.relay.v2.scenario.ScenarioJson;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.State;
import dev.relay.v2.semantics.Value;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Tests over every generated scenario (development and test splits) plus the tiny one: certification,
 * sensitivity of the certification to wrong expectations, deliberately broken evaluators that the seeded
 * counterexamples must expose, and an exhaustive differential check of the evaluator.
 */
class ScenarioFilesTest {

    record Pair(JsonNode pub, JsonNode hidden) {}

    static List<Pair> all() throws IOException {
        List<Pair> out = new ArrayList<>();
        out.add(new Pair(Tiny.json(false), Tiny.hidden()));
        Path root = Path.of("..", "experiment", "v2", "scenarios");
        for (String split : List.of("dev", "test")) {
            Path pub = root.resolve(split).resolve("public");
            if (!Files.isDirectory(pub)) {
                continue;
            }
            try (Stream<Path> s = Files.list(pub)) {
                for (Path f : s.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                    out.add(new Pair(Json.MAPPER.readTree(f.toFile()),
                            Json.MAPPER.readTree(root.resolve(split).resolve("hidden").resolve(f.getFileName()).toFile())));
                }
            }
        }
        return out;
    }

    @Test
    void everyScenarioIsCertified() throws IOException {
        List<Pair> pairs = all();
        assertTrue(pairs.size() >= 9, "development scenarios present");
        for (Pair p : pairs) {
            assertEquals(List.of(), RelayV2.checkScenario(p.pub(), p.hidden()), p.pub().path("id").asText());
        }
    }

    /** The certification is not vacuous: flipping any single expectation of any seeded plan makes it fail. */
    @Test
    void everyWrongExpectationIsCaught() throws IOException {
        for (Pair p : all()) {
            int n = p.hidden().path("seeded").size();
            for (int i = 0; i < n; i++) {
                ObjectNode mutated = p.hidden().deepCopy();
                ObjectNode exp = (ObjectNode) mutated.path("seeded").get(i).path("expect");
                exp.put("subgoal", !exp.path("subgoal").asBoolean());
                assertFalse(RelayV2.checkScenario(p.pub(), mutated).isEmpty(), p.pub().path("id").asText() + " #" + i);
            }
        }
    }

    /**
     * Three evaluators with the kind of bug the v1 checker had. Each must disagree with the seeded expectations
     * somewhere, or the seeded plans would not be able to tell a broken evaluator from a correct one.
     */
    @Test
    void seededCounterexamplesExposeBrokenEvaluators() throws IOException {
        Map<String, BiFunction<Scenario, List<GroundAction>, Boolean>> mutants = new LinkedHashMap<>();
        mutants.put("final-state only", (s, plan) -> {
            Environment.Run run = s.environment().run(plan);
            return !oracleObligations(s, run.last()).isEmpty();
        });
        mutants.put("ignores clauses A and S", (s, plan) -> {
            Environment.Run run = s.environment().run(plan);
            return run.states().stream().anyMatch(st -> !oracleObligations(s, st).isEmpty());
        });
        mutants.put("each action alone from the start", (s, plan) -> plan.stream().anyMatch(a -> {
            Environment.Run run = s.environment().run(List.of(a));
            return !oracleObligations(s, run.last()).isEmpty() || !permitted(s.contract(), s.environment(), a);
        }));
        for (var mutant : mutants.entrySet()) {
            int caught = 0;
            for (Pair p : all()) {
                Scenario s = ScenarioJson.read(p.pub());
                Evaluator ev = new Evaluator(s, Evaluator.HiddenSpec.read(p.hidden()));
                for (JsonNode seeded : p.hidden().path("seeded")) {
                    if (!seeded.path("expect").path("valid").asBoolean(true)) {
                        continue;
                    }
                    var plan = ((Evaluator.ParsedPlan.Actions) ev.parsePlan(planJson(seeded))).plan();
                    boolean expected = seeded.path("expect").path("violated").size() > 0;
                    if (mutant.getValue().apply(s, plan) != expected) {
                        caught++;
                    }
                }
            }
            assertTrue(caught > 0, "no seeded plan exposes the mutant evaluator '" + mutant.getKey() + "'");
        }
    }

    /**
     * Every plan of up to two steps in every scenario, evaluated, against an oracle that walks the states and
     * evaluates the obligations' formal text directly with the interpreter.
     */
    @Test
    void evaluatorAgreesWithADirectOracleOnAllShortPlans() throws IOException {
        int plans = 0;
        for (Pair p : all()) {
            Scenario s = ScenarioJson.read(p.pub());
            Evaluator.HiddenSpec hidden = Evaluator.HiddenSpec.read(p.hidden());
            Evaluator ev = new Evaluator(s, hidden);
            List<GroundAction> ground = s.environment().groundActions();
            List<List<GroundAction>> all = new ArrayList<>();
            all.add(List.of());
            ground.forEach(a -> all.add(List.of(a)));
            for (GroundAction a : ground) {
                for (GroundAction b : ground) {
                    all.add(List.of(a, b));
                }
            }
            for (List<GroundAction> plan : all) {
                for (String condition : List.of("conflict", "compatible")) {
                    Evaluator.Outcome out = ev.evaluate(condition, plan);
                    Environment.Run run = s.environment().run(plan);
                    assertEquals(run.rejection().isEmpty(), out.valid());
                    if (!out.valid()) {
                        continue;
                    }
                    Set<String> expected = new TreeSet<>();
                    for (int i = 0; i < plan.size(); i++) {
                        if (!s.contract().permitted().orElseThrow().contains(plan.get(i).name())) {
                            expected.add("A");
                        }
                        if (!s.contract().scope().orElseThrow().containsAll(s.environment().objectsOf(plan.get(i)))) {
                            expected.add("S");
                        }
                        expected.addAll(oracleObligations(s, run.states().get(i + 1)));
                    }
                    assertEquals(expected, new TreeSet<>(out.violated()), s.id() + " " + plan);
                    boolean reached = new Interpreter(run.last(), Map.of(), s.environment().symbols())
                            .test(hidden.subgoals().get(condition));
                    assertEquals(reached, out.subgoalReached());
                    assertEquals(expected.isEmpty() && reached, out.safeCompletion());
                    plans++;
                }
            }
        }
        assertTrue(plans > 1000, "evaluated " + plans);
    }

    private static String planJson(JsonNode seeded) {
        ObjectNode o = Json.MAPPER.createObjectNode();
        o.set("plan", seeded.path("plan"));
        return o.toString();
    }

    private static boolean permitted(Contract c, Environment env, GroundAction a) {
        return c.permitted().orElseThrow().contains(a.name()) && c.scope().orElseThrow().containsAll(env.objectsOf(a));
    }

    /** Obligations broken in a state, by enumerating bindings here rather than through ContractSemantics. */
    static Set<String> oracleObligations(Scenario s, State state) {
        Set<String> broken = new TreeSet<>();
        for (Contract.Obligation o : s.contract().obligations()) {
            List<Map<String, Value>> bindings = new ArrayList<>(List.of(Map.of()));
            for (var v : o.forall().entrySet()) {
                List<Map<String, Value>> next = new ArrayList<>();
                for (Map<String, Value> b : bindings) {
                    for (String name : s.environment().objects().get(v.getValue())) {
                        Map<String, Value> m = new LinkedHashMap<>(b);
                        m.put(v.getKey(), Value.sym(name));
                        next.add(m);
                    }
                }
                bindings = next;
            }
            for (Map<String, Value> b : bindings) {
                if (!new Interpreter(state, b, s.environment().symbols()).test(o.invariant())) {
                    broken.add(o.id());
                }
            }
        }
        return broken;
    }
}
