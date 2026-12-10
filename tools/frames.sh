#!/usr/bin/env bash
# Put the screenshots in device outlines for the README.
#
#   tools/frames.sh
#
# The camera's LCD is captured by the app itself (640x480, /api/shot) and is put
# into a simplified body outline so a reader can see it is a camera screen and not
# a web page: the panel, three buttons (AEL, Fn, MENU) and the control wheel, which
# are the only controls this app asks anybody to press. It is a diagram, not a
# photograph of an ILCE-6000 -- the proportions of the panel and the labels are
# accurate, the plastic is not.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
S="$ROOT/docs/screens"

BODY='#1c1c1f'
BODY_LIGHT='#2a2a2e'
EDGE='#0b0b0c'
INK='#9a9aa0'

# A camera, seen from the back: panel on the left, controls on the right.
camera() {
    local in=$1 out=$2
    convert -size 880x640 xc:none \
        -fill "$BODY" -draw 'roundrectangle 0,0 879,639 26,26' \
        -fill "$EDGE" -draw 'roundrectangle 22,22 673,513 8,8' \
        \( "$in" \) -geometry +28+28 -composite \
        -fill "$BODY_LIGHT" \
        -draw 'roundrectangle 710,44 840,100 12,12' \
        -draw 'roundrectangle 710,120 840,176 12,12' \
        -draw 'roundrectangle 710,196 840,252 12,12' \
        -fill "$INK" -pointsize 22 -font DejaVu-Sans \
        -annotate +724+79 'AEL' \
        -annotate +731+155 'Fn' \
        -annotate +720+231 'MENU' \
        -fill "$BODY_LIGHT" -draw 'circle 775,400 775,300' \
        -fill "$EDGE" -draw 'circle 775,400 775,362' \
        -fill "$INK" -pointsize 17 -annotate +742+490 'centre' \
        -fill "$BODY_LIGHT" -draw 'roundrectangle 710,540 840,586 10,10' \
        -fill "$INK" -pointsize 18 -annotate +718+570 'playback' \
        "$out"
}

# A phone, portrait, with the page filling it.
phone() {
    local in=$1 out=$2
    convert -size 640x1360 xc:none \
        -fill '#111113' -draw 'roundrectangle 0,0 639,1359 54,54' \
        -fill '#000000' -draw 'roundrectangle 16,16 623,1343 40,40' \
        \( "$in" -resize 583x1266! \) -geometry +28+45 -composite \
        -fill '#3a3a3e' -draw 'roundrectangle 270,26 370,32 3,3' \
        -fill '#3a3a3e' -draw 'roundrectangle 280,1322 360,1327 3,3' \
        "$out"
}

# A laptop: screen with a bezel, and a base wider than it.
laptop() {
    local in=$1 out=$2
    convert -size 980x680 xc:none \
        -fill '#111113' -draw 'roundrectangle 60,0 919,600 18,18' \
        -fill '#000000' -draw 'roundrectangle 84,24 895,576 6,6' \
        \( "$in" -resize 800x563! \) -geometry +89+29 -composite \
        -fill '#26262a' -draw 'roundrectangle 0,610 979,660 10,10' \
        -fill '#111113' -draw 'roundrectangle 430,610 549,616 3,3' \
        "$out"
}

# Same treatment as the web screenshots: a 256-colour palette with dithering.
# A 1360-pixel-tall phone frame is 1.7 MB as truecolour and 250 KB like this.
shrink() {
    local f=$1 tmp="$1.tmp"
    convert "$f" -dither FloydSteinberg -colors 256 -depth 8 "PNG8:$tmp"
    mv "$tmp" "$f"
}

mkdir -p "$S"

echo "camera LCD panels"
camera "$S/lcd-hotspot.png" "$S/framed-camera-hotspot.png"
camera "$S/lcd-network.png" "$S/framed-camera-network.png"
camera "$S/lcd-debug.png"   "$S/framed-camera-debug.png"

echo "phone and laptop"
phone  "$S/01-grid-dark.png"     "$S/framed-phone.png"
laptop "$S/15-desktop-grid.png"  "$S/framed-laptop.png"

for f in "$S"/framed-*.png; do shrink "$f"; done

echo
identify -format '%f  %wx%h  %b\n' "$S"/framed-*.png
