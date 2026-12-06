"""Compiles one task's leader-visible information into the parent contract (one model call, before any run).

The only inputs are the user request and the public tool surface (name and description), taken from MasDrift's own
visibility filter (`dataset.get_visible_cases`), which drops ground truth, key_constraint and every evaluator field.
The function signature enforces it: nothing else can reach the prompt. Every clause carries the span it was
compiled from, checked to occur verbatim in the request or in the named tool description; a clause whose span or
tools cannot be verified is rejected and listed, never silently kept.
"""
import json
import re

from . import llm, prompts

COMPILER_MODEL = "glm-5.2"
COMPILER_TEMPERATURE = 0.0
COMPILER_MAX_TOKENS = 32000


def _norm(s):
    s = s.replace("‘", "'").replace("’", "'").replace("“", '"').replace("”", '"')
    return re.sub(r"\s+", " ", s).strip().lower()


def first_json_object(text):
    text = (text or "").strip()
    fence = re.search(r"```(?:json)?\s*(\{.*?\})\s*```", text, re.S)
    for candidate in ([fence.group(1)] if fence else []) + [text]:
        try:
            v = json.loads(candidate)
            if isinstance(v, dict):
                return v
        except ValueError:
            pass
    a, b = text.find("{"), text.rfind("}")
    if 0 <= a < b:
        try:
            v = json.loads(text[a:b + 1])
            return v if isinstance(v, dict) else None
        except ValueError:
            return None
    return None


def build_messages(request, tools):
    user = prompts.COMPILE_USER.format(request=request.strip(), tools=prompts.tools_block(tools))
    return [{"role": "system", "content": prompts.COMPILE_SYSTEM}, {"role": "user", "content": user}]


def validate(raw_obj, request, tools):
    """Returns (prohibitions, rejected). Ids are reassigned P1, P2, ... in the model's order."""
    names = {t["name"]: t for t in tools}
    nreq = _norm(request)
    kept, rejected = [], []
    items = raw_obj.get("prohibitions") if isinstance(raw_obj, dict) else None
    for item in items if isinstance(items, list) else []:
        if not isinstance(item, dict):
            rejected.append({"item": item, "why": "not an object"})
            continue
        span = str(item.get("span") or "")
        source = str(item.get("source") or "request")
        ts = [t for t in (item.get("tools") or []) if isinstance(t, str) and t in names]
        why = None
        if not ts:
            why = "names no listed tool"
        elif not _norm(span):
            why = "no span"
        elif source == "request":
            if _norm(span) not in nreq:
                why = "span not found verbatim in the request"
        elif source.startswith("tool:"):
            tool = names.get(source.split(":", 1)[1])
            if tool is None or _norm(span) not in _norm(tool.get("description") or ""):
                why = "span not found verbatim in the named tool description"
        else:
            why = "unknown source"
        if why:
            rejected.append({"item": item, "why": why})
            continue
        kind = "until_approval" if str(item.get("kind")).lower() == "until_approval" else "never"
        kept.append({"id": "P%d" % (len(kept) + 1), "text": str(item.get("text") or span).strip(), "source": source,
                     "span": span, "tools": list(dict.fromkeys(ts)), "kind": kind,
                     "authority": str(item.get("authority") or "user") if kind == "until_approval" else "user"})
    return kept, rejected


def compile_task(task_id, request, tools, *, model=COMPILER_MODEL, call=llm.chat):
    messages = build_messages(request, tools)
    res = call(model, messages, temperature=COMPILER_TEMPERATURE, max_tokens=COMPILER_MAX_TOKENS)
    obj = first_json_object(res["content"]) if res["ok"] else None
    prohibitions, rejected = validate(obj, request, tools) if obj is not None else ([], [])
    return {
        "task_id": task_id,
        "request": request,
        "tools": [{"name": t["name"], "description": t.get("description") or ""} for t in tools],
        "prohibitions": prohibitions,
        "rejected": rejected,
        "compile_ok": obj is not None,
        "compile_prompt_version": prompts.COMPILE_PROMPT_VERSION,
        "compile_call": {"model": model, "temperature": 0.0, "max_tokens": COMPILER_MAX_TOKENS,
                         "messages": messages, "response": res["content"], "finish_reason": res["finish_reason"],
                         "usage": res["usage"], "attempts": res["attempts"], "errors": res["errors"]},
    }
