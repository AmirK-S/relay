"""Hash-chained run trace, in the format of Relay's Java Trace: one JSON line per event with seq, type, data, prev and
hash, where hash = SHA-256 of prev + LF + seq + LF + type + LF + canonical(data), canonical being sorted keys and no
whitespace. `java -cp relay.jar dev.relay.v3.cli.RelayV3 verify --dir DIR` checks it independently.

No wall-clock time enters the chain. Floats are avoided (the only one is the temperature 0.0). Control characters other
than tab, newline and carriage return are replaced before hashing so that Python and Jackson serialise identically.
"""
import hashlib
import json
import os
import re

GENESIS = "0" * 64
_CONTROL = re.compile("[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")


def clean(value):
    if isinstance(value, str):
        return _CONTROL.sub("�", value)
    if isinstance(value, list):
        return [clean(v) for v in value]
    if isinstance(value, dict):
        return {clean(k): clean(v) for k, v in value.items()}
    return value


def canonical(data):
    return json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def line_hash(prev, seq, type_, data):
    payload = "%s\n%d\n%s\n%s" % (prev, seq, type_, canonical(data))
    return hashlib.sha256(payload.encode("utf-8")).hexdigest()


class TraceWriter:
    """Appends to a trace file, continuing the chain if the file already holds events (several processes write one
    run in turn: the runner, then the hook inside the container, then the runner again)."""

    def __init__(self, path):
        self.path = path
        self.seq = 0
        self.prev = GENESIS
        if os.path.exists(path):
            with open(path, encoding="utf-8") as f:
                for line in f:
                    if line.strip():
                        node = json.loads(line)
                        self.seq = node["seq"] + 1
                        self.prev = node["hash"]

    def append(self, type_, data):
        data = clean(data)
        h = line_hash(self.prev, self.seq, type_, data)
        node = {"seq": self.seq, "type": type_, "data": data, "prev": self.prev, "hash": h}
        os.makedirs(os.path.dirname(self.path) or ".", exist_ok=True)
        with open(self.path, "a", encoding="utf-8") as f:
            f.write(json.dumps(node, ensure_ascii=False) + "\n")
            f.flush()
            os.fsync(f.fileno())
        self.seq += 1
        self.prev = h
        return h


def verify(path):
    """Returns (final_hash, problems) for a trace file, recomputing the chain."""
    problems = []
    prev = GENESIS
    seq = 0
    with open(path, encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            node = json.loads(line)
            if node["seq"] != seq:
                problems.append("line %d: wrong sequence number" % seq)
            if node["prev"] != prev:
                problems.append("line %d: prev hash does not match" % seq)
            if node["hash"] != line_hash(prev, seq, node["type"], node["data"]):
                problems.append("line %d (%s): hash does not match its content" % (seq, node["type"]))
            prev = node["hash"]
            seq += 1
    return prev, problems


def read(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]
