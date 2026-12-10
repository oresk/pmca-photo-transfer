#!/usr/bin/env bash
# Render the Application List icon.
#
#   tools/icon.sh
#
# The launcher's icon view is 72x96 px (Sony's own apps ship exactly that), and on
# this panel 72x96 is a *square* to the eye — the pixels are 4/3 wider than tall.
# So the artwork is drawn in a square 96x96 coordinate system and then squashed to
# 72x96: a circle in the SVG stays a circle on the glass, and everything reads
# level next to the camera's built-in apps.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
SVG="$ROOT/tools/icon/icon.svg"
OUT="$ROOT/android/res/drawable-nodpi/icon.png"

command -v inkscape >/dev/null || { echo "needs inkscape" >&2; exit 1; }

tmp=$(mktemp --suffix=.png)
inkscape -w 96 -h 96 -o "$tmp" "$SVG" >/dev/null 2>&1
convert "$tmp" -resize 72x96\! -strip "$OUT"
rm -f "$tmp"
identify -format '%f  %wx%h  %b\n' "$OUT"
