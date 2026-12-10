#!/usr/bin/env bash
# Stretch a camera screenshot to the shape of the glass.
#
#   tools/lcd-glass.sh docs/screens/lcd-hotspot.png
#   tools/lcd-glass.sh shot.png out.png
#
# The panel is a 3.0" 16:9 LCD (Sony: "3.0 wide type TFT") showing a 640x480
# framebuffer, so its pixels are 4/3 as wide as they are tall. A capture left at
# 4:3 therefore lies about the camera the way a 4:3 photograph of a 16:9 film
# would: the content is right, the shape is not. This rescales x only — by exactly
# the ratio between the two aspects, no measurement involved — and writes
# `<name>-glass.png` unless told otherwise.
set -euo pipefail

if [ $# -lt 1 ]; then
    sed -n '3,10p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
fi

IN=$1
OUT=${2:-${IN%.png}-glass.png}

# 16:9 glass, 4:3 framebuffer: the width follows from the height alone
PANEL_ASPECT_W=${LCD_ASPECT_W:-16}
PANEL_ASPECT_H=${LCD_ASPECT_H:-9}
HEIGHT=$(identify -format '%h' "$IN")
WIDTH=$(awk -v h="$HEIGHT" -v w="$PANEL_ASPECT_W" -v g="$PANEL_ASPECT_H" 'BEGIN { printf "%d", h * w / g }')

convert "$IN" -resize "${WIDTH}x${HEIGHT}!" -dither FloydSteinberg -colors 256 -depth 8 "PNG8:$OUT"
identify -format '%f  %wx%h  %b\n' "$OUT"
