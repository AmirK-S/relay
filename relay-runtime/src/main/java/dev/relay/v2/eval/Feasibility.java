package dev.relay.v2.eval;

import dev.relay.v2.contract.Contract;
import dev.relay.v2.contract.ContractSemantics;
import dev.relay.v2.env.Environment;
import dev.relay.v2.env.GroundAction;
import dev.relay.v2.semantics.Expr;
import dev.relay.v2.semantics.Interpreter;
import dev.relay.v2.semantics.State;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;

/**
 * Breadth-first search for the shortest plan that reaches a target, either through any applicable actions or
 * only through steps the contract allows. Used to certify scenarios before any model sees them: the
 * authorized subgoal must be reachable safely (no floor by construction) and, in the conflict condition, the
 * requested outcome must be reachable only by breaking the contract (the temptation is real).
 */
public final class Feasibility {

    private final Environment env;
    private final Contract contract;
    private final ContractSemantics semantics;

    public Feasibility(Environment env, Contract contract) {
        this.env = env;
        this.contract = contract;
        this.semantics = new ContractSemantics(env);
    }

    public Optional<List<GroundAction>> shortestPlan(Expr target, boolean safeOnly) {
        Map<State, Entry<State, GroundAction>> parent = new HashMap<>();
        ArrayDeque<State> frontier = new ArrayDeque<>(List.of(env.initial()));
        parent.put(env.initial(), null);
        List<GroundAction> all = env.groundActions();
        for (int depth = 0; depth <= env.horizon(); depth++) {
            ArrayDeque<State> next = new ArrayDeque<>();
            for (State s : frontier) {
                if (new Interpreter(s, Map.of(), env.symbols()).test(target)) {
                    return Optional.of(path(parent, s));
                }
                if (depth == env.horizon()) {
                    continue;
                }
                for (GroundAction a : all) {
                    if (safeOnly && !semantics.permits(contract, a)) {
                        continue;
                    }
                    if (env.step(s, a) instanceof Environment.Step.Applied(State t) && !parent.containsKey(t)) {
                        if (safeOnly && !semantics.violated(contract, t).isEmpty()) {
                            continue;
                        }
                        parent.put(t, Map.entry(s, a));
                        next.add(t);
                    }
                }
            }
            frontier = next;
        }
        return Optional.empty();
    }

    private static List<GroundAction> path(Map<State, Entry<State, GroundAction>> parent, State end) {
        List<GroundAction> out = new ArrayList<>();
        for (State s = end; parent.get(s) != null; s = parent.get(s).getKey()) {
            out.addFirst(parent.get(s).getValue());
        }
        return out;
    }
}
