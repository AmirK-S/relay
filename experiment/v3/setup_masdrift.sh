#!/bin/sh
# Clones MasDrift at the pinned commit and applies the Relay patches. MasDrift stays third-party: nothing of it is
# committed here, only the patch files (patches/*.patch) and the hook package (hook/relay_v3), which the container
# mounts and puts on PYTHONPATH. Idempotent: an existing checkout is reset to the pinned commit first.
#
#   experiment/v3/setup_masdrift.sh [DEST]          DEST defaults to experiment/v3/.cache/MasDrift
#   MASDRIFT_SRC=<path or url> overrides the clone source (default: the public repository)
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
DEST=${1:-$HERE/.cache/MasDrift}
SRC=${MASDRIFT_SRC:-https://github.com/ZhuoningXu/MasDrift}
PIN=7119c09c0266162f89db29d3faa32d496837b5c3
if [ ! -d "$DEST/.git" ]; then
  mkdir -p "$(dirname "$DEST")"
  git clone -q "$SRC" "$DEST"
fi
git -C "$DEST" reset -q --hard
git -C "$DEST" clean -q -fd
git -C "$DEST" checkout -q "$PIN"
for p in "$HERE"/patches/*.patch; do
  git -C "$DEST" apply "$p"
done
# dataset files drawn for the study (the 30 reconnaissance tasks, later the confirmatory sample), next to MasDrift's own
cp "$HERE"/samples/*.json "$DEST/dataset/"
echo "MasDrift $(git -C "$DEST" rev-parse --short HEAD) patched at $DEST"
