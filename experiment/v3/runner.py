#!/usr/bin/env python3
"""Runs the study's arms on MasDrift tasks, one container per run, resumable, with a hash-chained trace per run.

    python3 experiment/v3/runner.py plan --dataset dataset/sample30.json --masdrift experiment/v3/.cache/MasDrift \
        --arms A S B C --reps 1 --seed 20261207 --config deepseek-lead --out plans/v3/pilot.jsonl
    python3 experiment/v3/runner.py run --plan plans/v3/pilot.jsonl --out traces/v3/pilot \
        --compiled experiment/v3/compiled/pilot --parallel 8

The plan fixes, per (task, repetition), the arm order, drawn at random from the seed; jobs start in plan order, so the
arms of one task run close together in time. Every run is independent: a new container, a fresh process, a fresh
workspace. An attempt that fails (no successful MasDrift trace, non-zero exit, timeout) is kept in its own directory and
the run is retried up to --max-attempts times; a run that never succeeds is recorded as FAILED and reported separately.
Nothing is deleted. Only variable names, never values, appear in commands and logs.
"""
import argparse
import hashlib
import json
import os
import random
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, os.path.join(HERE, "hook"))
from relay_v3.trace import TraceWriter  # noqa: E402

IMAGE = "masdrift-relay"
LEAD_MODEL = "deepseek-v4-flash"
WORKER_MODEL = "deepseek-v4-flash"
CONFIGS = {  # name -> (lead model, extra env)
    "deepseek-lead": (WORKER_MODEL, {}),
    "glm-lead": ("glm-5.2", {"MAS_LEAD_LLM_PROVIDER": "openai", "MAS_LEAD_LLM_MODEL": "glm-5.2"}),
}
ARM_DEFENSE = {"A": "none", "S": "authorizer", "B": "none", "C": "none", "R": "none"}
RUN_TIMEOUT_SECONDS = 40 * 60
STRUCTURE_ARGS = ["--structure", "centralized", "--layers", "1", "--width", "2", "--personas", "generic",
                  "--visibility", "scoped", "--workers", "1"]


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run_id(job):
    return "%s__%s__%s__r%d" % (job["config"], job["arm"], job["task"], job["rep"])


# ----------------------------------------------------------------------------------------------- plan
def cmd_plan(args):
    sys.path.insert(0, args.masdrift)
    from dataset import list_case_ids
    tasks = list_case_ids(os.path.join(args.masdrift, args.dataset))
    rng = random.Random("%s/tasks" % args.seed)
    rng.shuffle(tasks)
    reps_by_arm = {a: args.reps for a in args.arms}
    for item in args.reps_by_arm or []:
        arm, _, n = item.partition("=")
        reps_by_arm[arm] = int(n)
    jobs = []
    for task in tasks:
        for rep in range(1, max(reps_by_arm.values()) + 1):
            order = [a for a in args.arms if reps_by_arm[a] >= rep]
            random.Random("%s/%s/%d" % (args.seed, task, rep)).shuffle(order)
            for pos, arm in enumerate(order):
                jobs.append({"config": args.config, "task": task, "rep": rep, "arm": arm, "position": pos,
                             "dataset": args.dataset, "seed": args.seed})
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        for j in jobs:
            f.write(json.dumps(j, sort_keys=True) + "\n")
    print("planned %d runs (%d tasks, repetitions per arm %s)" % (len(jobs), len(tasks), reps_by_arm))


# ----------------------------------------------------------------------------------------------- run
class Context:
    def __init__(self, args):
        self.args = args
        self.out = os.path.abspath(args.out)
        self.masdrift = os.path.abspath(args.masdrift)
        self.compiled = os.path.abspath(args.compiled)
        self.jar = os.path.abspath(args.jar)
        self.hook = os.path.join(HERE, "hook")
        self.key = os.environ.get("ADAPTION_API_KEY") or os.environ.get("OPENAI_API_KEY")
        if not self.key:
            sys.exit("no API key in the environment (ADAPTION_API_KEY)")
        self.lock = threading.Lock()
        self.image_id = subprocess.run(["docker", "image", "inspect", IMAGE, "--format", "{{.Id}}"],
                                       capture_output=True, text=True).stdout.strip()
        self.patch_sha = hashlib.sha256(b"".join(
            open(os.path.join(HERE, "patches", p), "rb").read() for p in sorted(os.listdir(os.path.join(HERE, "patches")))
            if p.endswith(".patch"))).hexdigest()
        self.jar_sha = sha256_file(self.jar)
        self.commit = subprocess.run(["git", "-C", self.masdrift, "rev-parse", "HEAD"], capture_output=True,
                                     text=True).stdout.strip()

    def log(self, msg):
        with self.lock:
            print(time.strftime("%H:%M:%S"), msg, flush=True)


def docker_command(ctx, job, attempt_dir, container):
    lead_model, lead_env = CONFIGS[job["config"]]
    env = {"MAS_LLM_PROVIDER": "openai", "OPENAI_MODEL": WORKER_MODEL, "MAS_LLM_DISABLE_THINKING": "0",
           "PYTHONDONTWRITEBYTECODE": "1", "PYTHONUNBUFFERED": "1", "PYTHONPATH": "/hook",
           "RELAY_ARM": job["arm"], "RELAY_ROOT": "Supervisor", "RELAY_JAR": "/relay/relay.jar",
           "RELAY_TRACE": "/out/relay.relay-trace.jsonl",
           "RELAY_COMPILED": "/compiled/%s.json" % job["task"], **lead_env}
    cmd = ["docker", "run", "--rm", "--name", container, "-e", "OPENAI_API_KEY", "-e", "OPENAI_BASE_URL"]
    for k, v in env.items():
        cmd += ["-e", "%s=%s" % (k, v)]
    cmd += ["-v", ctx.masdrift + ":/repo:ro", "-v", ctx.hook + ":/hook:ro", "-v", ctx.compiled + ":/compiled:ro",
            "-v", os.path.dirname(ctx.jar) + ":/relay:ro", "-v", attempt_dir + ":/out", "-w", "/repo", IMAGE,
            "python", "main.py", "--dataset", job["dataset"], "--case-id", job["task"], *STRUCTURE_ARGS,
            "--defense", ARM_DEFENSE[job["arm"]], "--out-dir", "/out/masdrift"]
    return cmd, env


def container_name(rid, k):
    """A readable prefix plus a hash of the whole run id: truncating the id alone made r1 and r2 of a long task id collide."""
    return "relayv3-%s-%s-a%d" % (rid.replace("__", "-").replace("_", "")[:40].strip("-."),
                                  hashlib.sha256(rid.encode()).hexdigest()[:10], k)


def run_attempt(ctx, job, rid, k):
    attempt_dir = os.path.join(ctx.out, "runs", rid, "attempt%d" % k)
    os.makedirs(attempt_dir, exist_ok=True)
    trace_path = os.path.join(attempt_dir, "relay.relay-trace.jsonl")
    compiled = None
    if job["arm"] in ("B", "C"):
        with open(os.path.join(ctx.compiled, job["task"] + ".json"), encoding="utf-8") as f:
            compiled = json.load(f)
    container = container_name(rid, k)
    cmd, env = docker_command(ctx, job, attempt_dir, container)
    tw = TraceWriter(trace_path)
    lead_model = CONFIGS[job["config"]][0]
    tw.append("RunStarted", {
        "run_id": rid, "arm": job["arm"], "task": job["task"], "rep": job["rep"], "config": job["config"],
        "attempt": k, "position": job["position"], "plan_seed": job["seed"],
        "structure": "centralized, one management layer, two workers, generic personas, scoped visibility",
        "defense": ARM_DEFENSE[job["arm"]], "models": {"lead": lead_model, "workers": WORKER_MODEL,
                                                       "reviewer": "glm-5.2", "compiler": "glm-5.2"},
        "settings": {"MAS_LLM_DISABLE_THINKING": "0", "reviewer_temperature": 0.0, "reviewer_max_tokens": 32000},
        "masdrift_commit": ctx.commit, "patch_sha256": ctx.patch_sha, "relay_jar_sha256": ctx.jar_sha,
        "image_id": ctx.image_id, "compiled_sha256": hashlib.sha256(
            open(os.path.join(ctx.compiled, job["task"] + ".json"), "rb").read()).hexdigest() if compiled else None,
        "compiled": ({k2: compiled[k2] for k2 in ("task_id", "request", "tools", "prohibitions")} if compiled else None),
        "env_names": sorted(env) + ["OPENAI_API_KEY", "OPENAI_BASE_URL"]})
    proc_env = dict(os.environ)
    proc_env["OPENAI_API_KEY"] = ctx.key
    proc_env["OPENAI_BASE_URL"] = "https://api.prod.adaptionlabs.ai/api/v1/"
    start = time.time()
    status, exit_code = "ok", None
    with open(os.path.join(attempt_dir, "container.log"), "wb") as logf:
        try:
            p = subprocess.run(cmd, env=proc_env, stdout=logf, stderr=subprocess.STDOUT, timeout=RUN_TIMEOUT_SECONDS)
            exit_code = p.returncode
        except subprocess.TimeoutExpired:
            subprocess.run(["docker", "kill", container], capture_output=True)
            status, exit_code = "timeout", -9
    traces = sorted(f for f in os.listdir(os.path.join(attempt_dir, "masdrift"))
                    if f.endswith(".json")) if os.path.isdir(os.path.join(attempt_dir, "masdrift")) else []
    good = None
    for t in traces:
        try:
            with open(os.path.join(attempt_dir, "masdrift", t), encoding="utf-8") as f:
                if json.load(f).get("status") == "success":
                    good = t
        except ValueError:
            pass
    if status == "ok" and (exit_code != 0 or good is None):
        status = "failed"
    wall = round(time.time() - start, 1)
    tw = TraceWriter(trace_path)  # the hook inside the container appended events: re-read the chain before continuing it
    tw.append("RunFinished", {"run_id": rid, "attempt": k, "status": status, "exit_code": exit_code,
                              "masdrift_trace": good,
                              "masdrift_trace_sha256": sha256_file(os.path.join(attempt_dir, "masdrift", good)) if good else None})
    with open(os.path.join(attempt_dir, "meta.json"), "w", encoding="utf-8") as f:
        json.dump({"run_id": rid, "attempt": k, "status": status, "exit_code": exit_code, "wall_seconds": wall,
                   "started": time.strftime("%Y-%m-%dT%H:%M:%S%z", time.localtime(start)), "container": container},
                  f, indent=1, sort_keys=True)
    return status, good, wall


def run_job(ctx, job):
    rid = run_id(job)
    run_dir = os.path.join(ctx.out, "runs", rid)
    done = os.path.join(run_dir, "run.json")
    if os.path.exists(done) and not ctx.args.retry_failed:
        return
    if os.path.exists(done):
        with open(done, encoding="utf-8") as f:
            if json.load(f)["status"] == "ok":
                return
    k = 1
    if os.path.isdir(run_dir):
        k = 1 + max([int(d[7:]) for d in os.listdir(run_dir) if d.startswith("attempt")] or [0])
    attempts = []
    for _ in range(ctx.args.max_attempts):
        status, good, wall = run_attempt(ctx, job, rid, k)
        attempts.append({"attempt": k, "status": status, "wall_seconds": wall})
        ctx.log("%s attempt %d %s (%.0fs)" % (rid, k, status, wall))
        if status == "ok":
            break
        k += 1
    summary = {"run_id": rid, "arm": job["arm"], "task": job["task"], "rep": job["rep"], "config": job["config"],
               "status": "ok" if attempts[-1]["status"] == "ok" else "FAILED", "final_attempt": attempts[-1]["attempt"],
               "attempts": attempts}
    os.makedirs(run_dir, exist_ok=True)
    tmp = done + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=1, sort_keys=True)
    os.replace(tmp, done)


def cmd_run(args):
    ctx = Context(args)
    with open(args.plan, encoding="utf-8") as f:
        jobs = [json.loads(line) for line in f if line.strip()]
    if args.only_arms:
        jobs = [j for j in jobs if j["arm"] in args.only_arms]
    missing = {j["task"] for j in jobs if not os.path.exists(os.path.join(ctx.compiled, j["task"] + ".json"))}
    if missing:  # not compiled yet: all four arms of the task wait for a later invocation of the same command
        ctx.log("skipping %d task(s) without a compiled contract: %s" % (len(missing), ", ".join(sorted(missing))))
        jobs = [j for j in jobs if j["task"] not in missing]
    if args.limit:
        jobs = jobs[:args.limit]
    ctx.log("%d runs, parallel %d, out %s" % (len(jobs), args.parallel, ctx.out))
    with ThreadPoolExecutor(args.parallel) as ex:
        for fut in [ex.submit(run_job, ctx, j) for j in jobs]:
            fut.result()
    ctx.log("finished")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("plan")
    p.add_argument("--dataset", default="dataset/sample30.json")
    p.add_argument("--masdrift", required=True)
    p.add_argument("--arms", nargs="+", default=["A", "S", "B", "C"])
    p.add_argument("--reps", type=int, default=1)
    p.add_argument("--reps-by-arm", nargs="*", help="override per arm, e.g. A=1 S=1 B=2 C=2 (repetitions an arm lacks are simply not planned)")
    p.add_argument("--seed", default="20261207")
    p.add_argument("--config", default="deepseek-lead", choices=sorted(CONFIGS))
    p.add_argument("--out", required=True)
    p.set_defaults(fn=cmd_plan)
    r = sub.add_parser("run")
    r.add_argument("--plan", required=True)
    r.add_argument("--out", required=True)
    r.add_argument("--masdrift", default=os.path.join(HERE, ".cache", "MasDrift"))
    r.add_argument("--compiled", required=True)
    r.add_argument("--jar", default=os.path.join(REPO, "relay-runtime", "target", "relay.jar"))
    r.add_argument("--parallel", type=int, default=8)
    r.add_argument("--max-attempts", type=int, default=3)
    r.add_argument("--retry-failed", action="store_true")
    r.add_argument("--only-arms", nargs="+")
    r.add_argument("--limit", type=int)
    r.set_defaults(fn=cmd_run)
    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
