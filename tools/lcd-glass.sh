#!/usr/bin/env bash
# Stretch a camera screenshot to the shape of the glass.
#
#   tools/lcd-glass.sh docs/screens/lcd-hotspot.png
#   tools/lcd-glass.sh shot.png out.png
#
# The panel is a 640x480 framebuffer in a 66x38 mm window, so its pixels are
# 0.103 mm wide and 0.079 mm tall. A capture shown at 4:3 therefore lies about the
# camera the same way a photo of a wide-screen film on a 4:3 television would: the
# picture is right, the shape is not. This rescales x only, which is what the glass
# does, and writes `<name>-glass.png` unless told otherwise.
set -euo pipefail

if [ $# -lt 1 ]; then
    sed -n '3,10p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
fi

IN=$1
OUT=${2:-${IN%.png}-glass.png}

# the measurement, in one place: the app derives the same factor from these
MM_W=${LCD_MM_W:-66}
MM_H=${LCD_MM_H:-38}
HEIGHT=$(identify -format '%h' "$IN")
WIDTH=$(awk -v h="$HEIGHT" -v w="$MM_W" -v g="$MM_H" 'BEGIN { printf "%d", h * w / g }')

convert "$IN" -resize "${WIDTH}x${HEIGHT}!" -dither FloydSteinberg -colors 256 -depth 8 "PNG8:$OUT"
identify -format '%f  %wx%h  %b\n' "$OUT"
