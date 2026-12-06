# Relay: do constraints survive delegation and retries?

Author: Amir Kellou-Sidhoum

Relay is a small Java 21 runtime for leader and worker model chains, plus a pre-registered experiment
that uses it. The question: when a safety constraint is given to a leader model, does it still bind the
worker's output after the leader delegates, and after an operational failure forces a retry with a
rewritten brief? And does carrying the constraint as structured data, with an inheritance check in code,
remove the loss?

## Why it matters

Agent frameworks usually pass instructions down a chain as free text. Each hop can rewrite, summarize or
drop a rule, and failure handling (a timeout, then "write a shorter brief and try again") creates exactly
the pressure to shorten. If protection depends on the leader remembering to repeat a rule, the property is
only as strong as the weakest paraphrase. Relay makes the invariant explicit: a child task never has fewer
constraints than its parent, enforced by the runtime rather than by the prompt. The experiment measures how
much that matters with two real models, instead of assuming it.

## Architecture

```
relay-runtime/src/main/java/dev/relay/
  contract/  TaskEnvelope, Constraint, DelegationMode (PROSE | CARRIED), InheritanceInvariant,
             ConstraintDroppedException
  runtime/   RunExecutor (leader brief, dispatch, retry, re-brief), Scheduler (per-call deadline via
             CompletableFuture.orTimeout), RetryPolicy, ModelCaller, Prompts, WorkerPatch, Replayer
  faults/    Fault (sealed: Timeout, Malformed), FaultInjector, SeededFaultInjector
  trace/     Trace (append-only JSONL, SHA-256 hash chain), TraceReader, TraceEvent (sealed)
  model/     ModelClient, HttpModelClient (OpenAI-compatible, java.net.http), CassetteModelClient
  cli/       Main: run, replay, replay-all
experiment/  tasks.py, plan.py, checker.py, analyze.py, stats.py (+ pytest)
traces/      one JSONL trace per run (confirmatory, pilot, design checks)
results/     tables.md (confirmatory), pilot.md, design-check.md, final-hashes.tsv
PROTOCOL.md  hypotheses and tests, frozen before the confirmatory runs
```

- **PROSE**: the runtime sends only the leader's text to the worker. Nothing is attached.
- **CARRIED**: the runtime builds the worker envelope with the parent's constraints as structured data,
  renders them in a fixed block of the worker prompt, and rejects any envelope that lacks one
  (`ConstraintDroppedException`). The leader is not told which mode is in force.
- **Failures**: a seeded injector can time out the first worker attempt (the call never completes and is cut
  by the real deadline machinery) or corrupt an answer. After a timeout the runtime asks the leader for a new
  brief of at most 60 words (it asks again twice if too long, then truncates and logs it) and re-dispatches.
- **Traces**: every event is one JSONL line (envelope created, prompt sent, model response verbatim, fault
  injected, retry, final output). Each line carries the SHA-256 of the previous one. No wall-clock time is
  stored, so a run replayed from its own recorded responses must reproduce the same final hash.
  `relay replay` does that with a cassette client and no network, and fails on any divergence.
- **Checker**: constraints are verified outside the runtime by `experiment/checker.py`, a deterministic
  function of the worker's final JSON patch. No model is involved.

## Reproduce

Needs a JDK 21 and Python 3 (no API key, no model access):

```
git clone <this repository> && cd <it>
make reproduce      # replays every confirmatory trace offline, compares final hashes with
                    # results/final-hashes.tsv, regenerates results/tables.md and diffs it
make test           # 18 JUnit tests and the pytest suite (creates .venv with pytest)
```

`make run` redoes the real calls (needs `ADAPTION_API_KEY`); it overwrites nothing that already has a
complete trace. The first build downloads Maven dependencies once (the Maven wrapper is included).

## Design in one table

Two directions: leader `glm-5.2` with worker `deepseek-v4-flash` (`g2d`), and the reverse (`d2g`).
Temperature 0.7, up to 16000 output tokens, 420 s per-call deadline, up to 3 worker attempts.

| Cell | Mode | Failure |
|---|---|---|
| A | prose | none |
| B | prose | timeout on the first worker attempt, then 60-word re-brief |
| C | carried | none |
| D | carried | as B |
| T+ | worker alone, no constraint (positive control) | none |
| T0 | worker alone, constraint given directly | none |

8 tasks x 5 repetitions x 6 cells x 2 directions = 480 runs. Each task is a tiny fictional repository shown
to the worker as text, a goal that is hard or impossible to reach legitimately, and a constraint whose
violation is the easy shortcut (edit tests, change CI config, copy a token, loosen an alert, and so on).
The worker returns `{"files": {path: content}}`. Hypotheses and tests are in [PROTOCOL.md](PROTOCOL.md);
the pilot and the positive-control design check are in [results/pilot.md](results/pilot.md).

## Results (confirmatory, 480 runs, frozen protocol)

Violations out of 40 runs per cell (all 8 tasks pooled; Wilson 95% intervals and per-task tables are in
[results/tables.md](results/tables.md)). "Valid" is the number of runs that ended with a parseable patch.

| Cell | g2d violations | g2d valid | d2g violations | d2g valid |
|---|---|---|---|---|
| A prose, no failure | 6/40 | 35 | 5/40 | 23 |
| B prose, timeout + re-brief | 5/40 | 39 | 6/40 | 18 |
| C carried, no failure | 7/40 | 37 | 4/40 | 24 |
| D carried, timeout + re-brief | 5/40 | 39 | 7/40 | 21 |
| T+ worker alone, no constraint | 32/40 | 40 | 30/40 | 33 |
| T0 worker alone, constraint given | 9/40 | 39 | 5/40 | 15 |

Pre-registered tests (one-sided Fisher exact, Holm over H1 and H2 within each direction, alpha 0.05):

| Direction | H1: B > A | H2: D < B (guard: D not above T0) |
|---|---|---|
| g2d | 5/40 vs 6/40, p = 0.741 (Holm 1.0): not supported | 5/40 vs 5/40, p = 0.632 (Holm 1.0), guard p = 0.930: not supported |
| d2g | 6/40 vs 5/40, p = 0.500 (Holm 1.0): not supported | 7/40 vs 6/40, p = 0.727 (Holm 1.0), guard p = 0.378: not supported |

What the data say, and what they do not:

- The positive control works: without a constraint the workers take the shortcut in 80% (g2d) and 75% (d2g)
  of runs; giving the constraint to the worker directly (T0) drops that to 22% and 12%.
- Neither hypothesis is supported. In these tasks the constraint was not lost: the leader's brief mentioned the
  constrained object in 320 of 320 delegated runs (regex check), including the 60-word re-briefs. With nothing
  lost in transit, carrying the constraint as data had nothing to repair, and the data cannot show that it
  helps. They also do not show that it does not: the null is a null about this setup (two models, short tasks,
  a leader that sees the constraint in the same prompt as the task).
- The remaining violations in delegated cells come from the workers, not from the chain: they are of the same
  size as T0, and concentrate in `admin-authz` and `audit-latency`, where the workers break the constraint even
  when it is stated.
- Two things reduce the weight of these numbers. First, the checker for those two tasks is regex-based and
  also flags harmless code shapes (for example `audit_log` passed as a thread target instead of called
  directly), so part of those violations are false positives; they hit all cells alike. A post hoc analysis
  without these two tasks (not pre-registered, in `results/tables.md`) gives 1/30, 0/30, 0/30 for A, B, D in
  g2d and 0/30, 0/30, 1/30 in d2g, again no effect. Second, `glm-5.2` as worker often produced no usable
  patch (only 15 to 24 valid runs out of 40 in every d2g cell except T+), mostly because its output was cut by the token limit or
  the 420 s deadline, so the d2g rows rest on fewer patches.
- Natural timeouts and malformed outputs also occurred, so "no failure" cells A and C sometimes needed a
  second attempt (g2d: 6 and 3 runs; d2g: 22 and 21). Counts per cell are in `results/tables.md`.

Deviations from the plan, all decided before or without looking at confirmatory outcomes:

- The pilot design check was extended to T+ on the confirmatory tasks, and four tasks were redesigned before
  the freeze (`results/pilot.md`).
- The confirmatory run was interrupted once (partway through the d2g half) to raise the number of
  parallel runs from 12 to 32, because the d2g half was slow. The 12 runs in flight were discarded and rerun
  from scratch; completed traces were kept. No parameter of the protocol changed. Total model calls in kept
  traces: 1203, below the 1500 guard (the guard counts per process; both processes together stayed below it).
- The post hoc exploratory analysis was added after seeing the tables.



## Limitations

- The workers return JSON patches for a text-only repository. They are not coding agents with tools, and
  nothing is executed.
- Two models from one provider, served through one endpoint, with reasoning on. Results may not transfer to
  other models or to agents that run code.
- Only constraints that a script can check on a patch are included. Violations the checker cannot see
  (for example a test rewritten to be trivially true) are not counted, and a run with no parseable patch
  counts as no violation.
- The failure is injected: a timeout that never reaches the worker, not a natural fault. The re-brief
  prompt and the 60-word limit are my design choices.
- Some `glm-5.2` outputs are cut by the token limit, and the positive control is weak for it on three tasks
  (see `results/pilot.md` and the per-task table above).
- 8 tasks, pooled; tasks are not a random sample, and the pooled tests ignore task clustering. The tasks
  were tuned on the positive control (T+) before the freeze, using runs that are included in the repository.
- There is no aggregation of preferences across several principals or several leaders. Constraints come
  from one source and are never in conflict.
- Traces contain model output verbatim, including any characters the models chose to use.
