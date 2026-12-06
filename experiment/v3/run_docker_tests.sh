#!/bin/sh
# Runs the tests that need MasDrift's dependencies inside the study image: the pass-through equivalence proof.
# Needs the patched checkout (setup_masdrift.sh) and Docker. No network, no key.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
MD=${1:-$HERE/.cache/MasDrift}
TMP=$(mktemp -d)
git -C "$MD" show HEAD:agent_react.py > "$TMP/agent_react_original.py"
docker run --rm --network none -e PYTHONDONTWRITEBYTECODE=1 -e MASDRIFT_DIR=/repo -e RELAY_ORIG_AGENT_REACT=/orig/agent_react_original.py \
  -e RELAY_HOOK_DIR=/hook -v "$MD":/repo:ro -v "$HERE/hook":/hook:ro -v "$HERE/tests":/tests:ro -v "$TMP":/orig:ro \
  -w /repo masdrift-relay python -m pytest -q -p no:cacheprovider /tests/test_v3_passthrough.py
rm -rf "$TMP"
