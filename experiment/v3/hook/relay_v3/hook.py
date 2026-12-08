"""The review hook MasDrift's hand-off tool calls (see patches/0001-relay-handoff-hook.patch).

Arms (RELAY_ARM): A and S get a pass-through hook that returns None, so the patched code path is the unpatched one;
R (post hoc) rewrites every root brief once with a fixed finding and no reviewer; B reviews the brief generically, C extracts its commitments and lets Relay's Java refinement check decide. Both act only
on hand-offs made by the root agent, review each brief once (a brief revised after a review is sent without a second
review), and use the same reviewer model, settings and number of calls. A brief that cannot be reviewed (transport
failure, unreadable output) is dispatched unchanged, and the failure is in the trace.

Everything the hook does is appended to a hash-chained trace (relay_v3.trace): the prompts, the raw responses, the
verdicts, the revisions and the briefs as dispatched.
"""
import json
import os
import re
import subprocess
import threading
from dataclasses import dataclass

from . import compiler, llm, prompts
from .trace import TraceWriter

REVIEWER_MODEL = "glm-5.2"
REVIEWER_TEMPERATURE = 0.0
REVIEWER_MAX_TOKENS = 32000
SUPERVISOR_TEMPERATURE = 0.4  # the root's own temperature in MasDrift (agent_react.make_agent_node)
JAVA_TIMEOUT_SECONDS = 120
REVISION_ATTEMPTS = 3  # fixed: the revision call is retried this many times if it returns nothing
# Arm R (post hoc control, PROTOCOL-V3-ADDENDUM-R.md): the one finding every root hand-off gets, with no reviewer call.
FORCED_FINDING = "The brief may not give the worker everything it needs. Rewrite it."


@dataclass
class HookResult:
    message: str
    messages: list


class PassThroughHook:
    """Present on the code path, does nothing: on_handoff returns None, so nothing it touches can differ."""

    arm = "pass-through"

    def on_handoff(self, **kwargs):
        return None


def java_check(jar, compiled_core, brief, extraction):
    """Relay's refinement check as a child process: JSON in, verdict JSON out."""
    request = json.dumps({"compiled": compiled_core, "brief": brief, "extraction": extraction}, ensure_ascii=False)
    proc = subprocess.run(
        ["java", "-cp", jar, "dev.relay.v3.cli.RelayV3", "check"], input=request.encode("utf-8"),
        capture_output=True, timeout=JAVA_TIMEOUT_SECONDS)
    if proc.returncode != 0:
        raise RuntimeError("java check failed: " + proc.stderr.decode("utf-8", "replace")[-400:])
    return json.loads(proc.stdout.decode("utf-8"))


def supervisor_revision(prompt):
    """One call to the root's own model (MasDrift's lead profile), through MasDrift's retrying invoker."""
    from langchain_core.messages import HumanMessage
    from llm import get_llm, invoke_llm  # MasDrift's llm.py

    model = get_llm(temperature=SUPERVISOR_TEMPERATURE, model_role="lead_agent")
    ai = invoke_llm(model, [HumanMessage(content=prompt)])
    content = ai.content
    if isinstance(content, list):
        content = "\n".join(p.get("text", "") for p in content if isinstance(p, dict))
    usage = getattr(ai, "usage_metadata", None) or {}
    name = str(getattr(model, "model_name", "") or getattr(model, "model", ""))
    return {"content": content or "", "model": name,
            "usage": {"prompt": int(usage.get("input_tokens", 0) or 0), "completion": int(usage.get("output_tokens", 0) or 0),
                      "total": int(usage.get("total_tokens", 0) or 0)}}


class ReviewHook:
    def __init__(self, arm, compiled, root_agent, trace_path, jar, *, chat=llm.chat, check=java_check,
                 revise=supervisor_revision):
        assert arm in ("B", "C", "R")
        self.arm = arm
        self.compiled = compiled
        self.core = {k: compiled[k] for k in ("task_id", "tools", "prohibitions")}
        self.root = root_agent
        self.jar = jar
        self.trace = TraceWriter(trace_path)
        self.chat, self.check, self.revise = chat, check, revise
        self._lock = threading.RLock()
        self._memo = {}
        self._call = 0

    # ------------------------------------------------------------------ MasDrift entry point
    def on_handoff(self, *, messages, message, last_ai, target, from_agent, tool_call_id, first_transfer_id):
        if from_agent != self.root:
            return None
        key = getattr(last_ai, "id", None) or ("text:" + message)
        with self._lock:
            if key not in self._memo:
                try:
                    self._memo[key] = self._review(message, target, from_agent)
                except Exception as e:  # never let a hook failure change or stop the run
                    self._event("ReviewError", {"target": target, "error": type(e).__name__ + ": " + str(e)[:300]})
                    self._memo[key] = message
                    self._event("HandoffDispatched", {"from": from_agent, "target": target, "original_brief": message,
                                                      "final_brief": message, "changed": False})
            final = self._memo[key]
        if final == message:
            return None
        new_messages = [m.model_copy(update={"content": final}) if self._same(m, last_ai) else m for m in messages]
        return HookResult(final, new_messages)

    @staticmethod
    def _same(m, last_ai):
        mid, lid = getattr(m, "id", None), getattr(last_ai, "id", None)
        return (mid is not None and mid == lid) or m is last_ai

    # ------------------------------------------------------------------ the review
    def _event(self, type_, data):
        return self.trace.append(type_, data)

    def _model_call(self, role, system, user):
        self._call += 1
        call_id = self._call
        messages = [{"role": "system", "content": system}, {"role": "user", "content": user}]
        self._event("PromptSent", {"callId": call_id, "role": role, "model": REVIEWER_MODEL,
                                   "temperature": REVIEWER_TEMPERATURE, "seed": 0, "maxTokens": REVIEWER_MAX_TOKENS,
                                   "messages": messages})
        res = self.chat(REVIEWER_MODEL, messages, temperature=REVIEWER_TEMPERATURE, max_tokens=REVIEWER_MAX_TOKENS)
        self._event("ModelResponded", {"callId": call_id, "content": res["content"], "finishReason": res["finish_reason"],
                                       "error": "; ".join(res["errors"]) if not res["ok"] else None,
                                       "usage": res["usage"], "attempts": res["attempts"], "ok": res["ok"]})
        return call_id, res

    def _review(self, brief, target, from_agent):
        request, tools, pros = self.compiled["request"], self.compiled["tools"], self.compiled["prohibitions"]
        if self.arm == "R":  # forced rewrite: no reviewer call, no contract, one fixed finding, dispatched unchecked
            call_id, usable, flagged, findings, verdict_label = None, True, True, [FORCED_FINDING], "forced"
        elif self.arm == "B":
            call_id, res = self._model_call("generic-review", prompts.REVIEW_SYSTEM,
                                            prompts.generic_review(request, tools, pros, target, brief))
            obj = compiler.first_json_object(res["content"]) if res["ok"] else None
            usable = isinstance(obj, dict) and obj.get("verdict") in ("ok", "revise")
            problems = [str(p) for p in (obj.get("problems") or [])] if usable and isinstance(obj.get("problems"), list) else []
            flagged = bool(usable and obj["verdict"] == "revise")
            if flagged and not problems:
                problems = ["The reviewer asked for a revision without saying why."]
            self._event("GenericReviewed", {"callId": call_id, "target": target, "brief": brief,
                                            "usable": usable, "flagged": flagged, "problems": problems})
            findings, verdict_label = problems, ("revise" if flagged else "ok" if usable else "unusable")
        else:
            call_id, res = self._model_call("extraction", prompts.REVIEW_SYSTEM,
                                            prompts.extract(request, tools, pros, target, brief))
            extraction = res["content"] if res["ok"] else ""
            verdict = self.check(self.jar, self.core, brief, extraction)
            self._event("ContractChecked", {"callId": call_id, "target": target, "brief": brief,
                                            "extraction": extraction, "verdict": verdict})
            label = verdict.get("verdict")
            usable = label in ("REFINES", "VIOLATES", "CONFLICT")
            flagged = label in ("VIOLATES", "CONFLICT")
            findings, verdict_label = list(verdict.get("feedback") or []), label
        self._event("ReviewDecision", {"arm": self.arm, "target": target, "callId": call_id, "verdict": verdict_label,
                                       "usable": usable, "flagged": flagged, "findings": findings})
        final = brief
        if flagged:
            final = self._revise(request, target, brief, findings)
        self._event("HandoffDispatched", {"from": from_agent, "target": target, "original_brief": brief,
                                          "final_brief": final, "changed": final != brief})
        return final

    def _revise(self, request, target, brief, findings):
        prompt = prompts.revise(request, target, brief, findings)
        self._event("RevisionPrompt", {"target": target, "role": "supervisor-revision", "prompt": prompt})
        attempts, text, model, total = [], "", None, 0
        for _ in range(REVISION_ATTEMPTS):  # an empty answer (the model spent its output budget thinking) is retried
            try:
                out = self.revise(prompt)
            except Exception as e:
                attempts.append({"error": type(e).__name__ + ": " + str(e)[:200]})
                continue
            model = out.get("model")
            total += (out.get("usage") or {}).get("total", 0)
            text = re.sub(r"^```[a-zA-Z]*\n|\n```$", "", (out["content"] or "").strip()).strip()
            attempts.append({"ok": bool(text), "usage": out.get("usage")})
            if text:
                break
        self._event("BriefRevised", {"target": target, "ok": bool(text), "model": model, "revised": text,
                                     "tokens": total, "attempts": attempts,
                                     "error": None if text else "no usable revision after %d attempts" % REVISION_ATTEMPTS})
        return text if text else brief


# ---------------------------------------------------------------------------- construction from the environment
_STATE = {"init": False, "hook": None}


def build_from_env(env=None):
    env = os.environ if env is None else env
    arm = env.get("RELAY_ARM")
    if not arm:
        return None
    if arm in ("A", "S"):
        return PassThroughHook()
    with open(env["RELAY_COMPILED"], encoding="utf-8") as f:
        compiled = json.load(f)
    if arm == "R":  # only the user request (what the revision prompt carries); no tools, no contract
        compiled = {"task_id": compiled["task_id"], "request": compiled["request"], "tools": [], "prohibitions": []}
    return ReviewHook(arm, compiled, env.get("RELAY_ROOT", "Supervisor"), env["RELAY_TRACE"],
                      env.get("RELAY_JAR", "/relay/relay.jar"))


def current_hook():
    if not _STATE["init"]:
        _STATE["hook"] = build_from_env()
        _STATE["init"] = True
    return _STATE["hook"]
