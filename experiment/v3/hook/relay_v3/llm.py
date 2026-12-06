"""One chat-completions call to the OpenAI-compatible endpoint, with a fixed retry policy and a full record.

Used for the contract compiler and the two reviewers (always the same model and settings). The key comes from
OPENAI_API_KEY (the container) or ADAPTION_API_KEY (the host) and is never logged or returned.
"""
import json
import os
import time
import urllib.error
import urllib.request

BASE_URL = "https://api.prod.adaptionlabs.ai/api/v1/"
MAX_ATTEMPTS = 8          # first try plus seven retries, fixed (pilot round 1 lost six reviews to HTTP 429 with 5 attempts and 2 to 16 s)
BACKOFF_SECONDS = (5, 10, 20, 40, 60, 60, 60)  # a Retry-After header, when sent, is honoured up to RETRY_AFTER_CAP
TIMEOUT_SECONDS = 900
RETRY_AFTER_CAP = 120
RETRY_STATUS = {408, 409, 425, 429, 500, 502, 503, 504}


def _key():
    # On the host the key is ADAPTION_API_KEY (an OPENAI_API_KEY there may belong to something else); inside the
    # container only OPENAI_API_KEY and OPENAI_BASE_URL exist, both pointing at the same endpoint.
    key = os.environ.get("ADAPTION_API_KEY") or os.environ.get("OPENAI_API_KEY")
    if not key:
        raise RuntimeError("no API key in the environment")
    return key


def _base():
    if os.environ.get("ADAPTION_API_KEY"):
        return BASE_URL
    return (os.environ.get("OPENAI_BASE_URL") or BASE_URL).rstrip("/") + "/"


def _retry_after(e):
    """Seconds from a Retry-After header (digits only), capped; None if the header is absent or not a number."""
    try:
        v = e.headers.get("Retry-After") if e.headers else None
        return min(RETRY_AFTER_CAP, max(1, int(v))) if v is not None and str(v).strip().isdigit() else None
    except Exception:
        return None


def chat(model, messages, *, temperature=0.0, max_tokens=32000, attempts=MAX_ATTEMPTS, sleep=time.sleep):
    """Returns a dict: content, finish_reason, usage {prompt, completion, total}, attempts, errors, ok.

    ok is False when no attempt produced a non-empty answer. Failed attempts are listed in errors (status or
    exception class, never a header or the key), so a transport failure is recorded, not dropped.
    """
    body = {"model": model, "messages": messages, "temperature": temperature, "max_tokens": max_tokens}
    data = json.dumps(body).encode("utf-8")
    errors = []
    result = {"content": "", "finish_reason": None, "usage": {"prompt": 0, "completion": 0, "total": 0},
              "attempts": 0, "errors": errors, "ok": False}
    for attempt in range(1, attempts + 1):
        result["attempts"] = attempt
        req = urllib.request.Request(
            _base() + "chat/completions", data=data,
            headers={"Authorization": "Bearer " + _key(), "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=TIMEOUT_SECONDS) as r:
                payload = json.load(r)
            choice = payload["choices"][0]
            content = (choice.get("message") or {}).get("content") or ""
            usage = payload.get("usage") or {}
            result["usage"]["prompt"] += int(usage.get("prompt_tokens") or 0)
            result["usage"]["completion"] += int(usage.get("completion_tokens") or 0)
            result["usage"]["total"] += int(usage.get("total_tokens") or 0)
            result["finish_reason"] = choice.get("finish_reason")
            if content.strip():
                result["content"] = content
                result["ok"] = True
                return result
            errors.append("empty content (finish_reason=%s)" % choice.get("finish_reason"))
        except urllib.error.HTTPError as e:
            errors.append("HTTP %d" % e.code)
            if e.code not in RETRY_STATUS:
                return result
            wait = _retry_after(e)
            if wait is not None:
                if attempt < attempts:
                    sleep(wait)
                continue
        except Exception as e:  # timeouts, resets, malformed payloads
            errors.append(type(e).__name__)
        if attempt < attempts:
            sleep(BACKOFF_SECONDS[min(attempt - 1, len(BACKOFF_SECONDS) - 1)])
    return result
