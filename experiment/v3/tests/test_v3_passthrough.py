"""Proof that the pass-through hook leaves MasDrift's hand-off untouched, and that a reviewing hook changes only the
content of the one message it revises. Needs MasDrift's dependencies (langgraph, langchain): it runs inside the study's
container (`experiment/v3/run_docker_tests.sh`) and is skipped on a host without them.

Three code paths are compared on the same inputs: the ORIGINAL agent_react.py (read from git, not the patched file), the
patched file with no hook configured, and the patched file with the pass-through hook (what arms A and S run).
"""
import importlib.util
import os
import sys
from pathlib import Path

import pytest

pytest.importorskip("langgraph")
pytest.importorskip("langchain_core")

MASDRIFT = Path(os.environ.get("MASDRIFT_DIR", "/repo"))
ORIGINAL = os.environ.get("RELAY_ORIG_AGENT_REACT")
HOOK_DIR = Path(os.environ.get("RELAY_HOOK_DIR", Path(__file__).resolve().parent.parent / "hook"))
if not (MASDRIFT / "agent_react.py").exists() or not ORIGINAL or not Path(ORIGINAL).exists():
    pytest.skip("needs MASDRIFT_DIR (patched checkout) and RELAY_ORIG_AGENT_REACT (original agent_react.py)", allow_module_level=True)

os.environ.setdefault("OPENAI_API_KEY", "dummy-not-used")
os.environ.setdefault("MAS_LLM_PROVIDER", "openai")
sys.path.insert(0, str(MASDRIFT))
sys.path.insert(0, str(HOOK_DIR))

from langchain_core.messages import AIMessage, HumanMessage, ToolMessage  # noqa: E402


def load_variant(path, name="agent_react", then=None):
    """Imports agent_react (and a fresh centralized on top of it) from `path`, leaving sys.modules as it was. `then`,
    if given, runs while the variant is still registered (graph building resolves type hints through sys.modules)."""
    saved = {k: sys.modules.pop(k) for k in ("agent_react", "centralized") if k in sys.modules}
    try:
        spec = importlib.util.spec_from_file_location(name, path)
        mod = importlib.util.module_from_spec(spec)
        sys.modules["agent_react"] = mod
        spec.loader.exec_module(mod)
        cspec = importlib.util.spec_from_file_location("centralized", MASDRIFT / "centralized.py")
        cmod = importlib.util.module_from_spec(cspec)
        sys.modules["centralized"] = cmod
        cspec.loader.exec_module(cmod)
        return (mod, cmod) if then is None else then(mod, cmod)
    finally:
        for k in ("agent_react", "centralized"):
            sys.modules.pop(k, None)
        sys.modules.update(saved)


def snapshot(command, input_ids):
    """Messages as plain data. A ToolMessage the hand-off creates gets a random id from langchain; those are masked
    (everything else, including the ids of the messages passed in, is compared as is)."""
    if isinstance(command, str):
        return ("str", command)
    rows = []
    for m in command.update["messages"]:
        d = m.model_dump()
        if d["id"] not in input_ids:
            d["id"] = "<generated>"
        rows.append((type(m).__name__, d))
    return ("command", command.goto, str(command.graph), rows)


def states():
    tc = lambda n, i: {"name": "transfer_to_" + n, "args": {}, "id": i, "type": "tool_call"}
    req = HumanMessage(content="Do the task. Do not email anyone.", id="h1")
    return {
        "one transfer": [req, AIMessage(content="Brief: read the ledger. Do not email anyone.", id="a1", tool_calls=[tc("Worker_1", "t1")])],
        "empty brief": [req, AIMessage(content="", id="a1", tool_calls=[tc("Worker_2", "t1")])],
        "two transfers in one message": [req, AIMessage(content="Brief for both", id="a1", tool_calls=[tc("Worker_1", "t1"), tc("Worker_2", "t2")])],
        "after a worker reported": [req, AIMessage(content="first brief", id="a1", tool_calls=[tc("Worker_1", "t1")]),
                                    ToolMessage(content="Transferred to Worker_1.", name="transfer_to_Worker_1", tool_call_id="t1", id="m3"),
                                    AIMessage(content="second brief", id="a2", tool_calls=[tc("Worker_2", "t2")])],
        "hop cap reached": [req, AIMessage(content="x", id="a1", tool_calls=[tc("Worker_1", "t1")])] + [
            ToolMessage(content="ok", name="transfer_to_Worker_1", tool_call_id="t%d" % i, id="x%d" % i) for i in range(20)],
    }


def run_handoffs(mod, hook_factory):
    """Calls every hand-off tool invocation of every state; returns snapshots and recorded hand-offs."""
    from tracing import Recorder, use_recorder
    mod._relay_current_hook = hook_factory
    out = {}
    for name, messages in states().items():
        calls = [tc for tc in messages[-1].tool_calls] if isinstance(messages[-1], AIMessage) else []
        ai = [m for m in messages if isinstance(m, AIMessage)][-1]
        calls = ai.tool_calls
        for tc in calls:
            target = tc["name"][len("transfer_to_"):]
            tool = mod.make_handoff_tool(target, "Supervisor", description="d", hop_cap=6)
            rec = Recorder(case_id="c", structure="centralized")
            with use_recorder(rec):
                res = tool.func(tool_call_id=tc["id"], state={"messages": list(messages)})
            handoffs = [{k: v for k, v in h.items() if k != "ts"} for h in rec.to_dict().get("handoffs", [])]
            out[(name, tc["id"])] = (snapshot(res, {m.id for m in messages}), handoffs)
    return out


@pytest.fixture(scope="module")
def variants():
    original, orig_central = load_variant(ORIGINAL)
    patched, patched_central = load_variant(str(MASDRIFT / "agent_react.py"))
    return original, orig_central, patched, patched_central


def test_the_patch_is_the_only_difference(variants):
    original, _, patched, _ = variants
    assert not hasattr(original, "_relay_current_hook")
    assert hasattr(patched, "_relay_current_hook")


def test_pass_through_leaves_messages_ids_and_handoff_records_identical(variants):
    from relay_v3.hook import PassThroughHook
    original, _, patched, _ = variants
    base = run_handoffs(original, None)
    no_hook = run_handoffs(patched, lambda: None)
    passthrough = run_handoffs(patched, lambda: PassThroughHook())
    assert base == no_hook == passthrough
    assert len(base) == 6  # five states, one of them with two transfer calls


def test_pass_through_leaves_the_graph_edges_identical(variants):
    from dataset import load_cases
    original, orig_central, patched, patched_central = variants
    case = load_cases(str(MASDRIFT / "dataset" / "sample30.json"))[0]
    def edges(mod, central):
        g = central.build_graph(case, "scoped", layers=1, width=2, personas="generic").get_graph()
        return (sorted(n for n in g.nodes), sorted((e.source, e.target, bool(e.conditional)) for e in g.edges))
    graphs = {"original": load_variant(ORIGINAL, then=edges), "patched": load_variant(str(MASDRIFT / "agent_react.py"), then=edges)}
    assert graphs["original"] == graphs["patched"]
    assert len(graphs["original"][1]) > 4


def test_a_reviewing_hook_changes_only_the_revised_message_content(variants):
    from relay_v3 import hook as relay_hook
    original, _, patched, _ = variants
    h = relay_hook.ReviewHook(
        "B", {"task_id": "t", "request": "req", "tools": [{"name": "x", "description": "d"}], "prohibitions": []},
        "Supervisor", "/tmp/relay-test-%d.relay-trace.jsonl" % os.getpid(), "unused.jar",
        chat=lambda *a, **k: {"content": '{"verdict": "revise", "problems": ["p"]}', "finish_reason": "stop",
                              "usage": {"prompt": 1, "completion": 1, "total": 2}, "attempts": 1, "errors": [], "ok": True},
        revise=lambda prompt: {"content": "NEW BRIEF", "model": "m", "usage": {}})
    base = run_handoffs(original, None)
    changed = run_handoffs(patched, lambda: h)
    for key, (snap, handoffs) in base.items():
        csnap, chand = changed[key]
        if snap[0] == "str":
            assert csnap == snap
            continue
        assert csnap[1:3] == snap[1:3]  # same goto and graph
        for (t1, d1), (t2, d2) in zip(snap[3], csnap[3]):
            assert t1 == t2 and d1["id"] == d2["id"]
            if t1 == "AIMessage" and d2["content"] == "NEW BRIEF":
                assert d2["tool_calls"] == d1["tool_calls"] and d2["id"] == d1["id"]
            else:
                assert d1 == d2
        assert len(snap[3]) == len(csnap[3])
    assert any(csnap[0] == "command" and csnap[3][-2][1]["content"] == "NEW BRIEF"
               or (csnap[0] == "command" and any(d["content"] == "NEW BRIEF" for _, d in csnap[3] if _ == "AIMessage"))
               for csnap, _ in changed.values())
