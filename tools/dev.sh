#!/usr/bin/env bash
# The dev loop: a fake card, the camera's real server code, a browser.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

if [ ! -d cards/dev ]; then
  echo "== making a fake card in cards/dev (one time, ~20 s)"
  ./tools/make-fake-card.py --out cards/dev --clean
  echo
fi

./tools/build-host.sh
echo
exec ./tools/run-host.sh "$@"
