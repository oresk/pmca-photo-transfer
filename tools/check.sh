#!/usr/bin/env bash
# End-to-end check of the camera's server, on this machine: start it against the
# fake card on a free port, then poke every endpoint and assert what comes back.
# This is the loop's "does it still work" button.
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT" || exit 1
JAVA_HOME=${JAVA_HOME:-$HOME/toolchains/jdk17}

pass=0
fail=0
ok()   { pass=$((pass+1)); printf '  ok    %s\n' "$1"; }
bad()  { fail=$((fail+1)); printf '  FAIL  %s\n' "$1"; }
check() { if [ "$2" = "$3" ]; then ok "$1 ($2)"; else bad "$1: expected $3, got $2"; fi; }

if [ ! -d cards/dev ]; then
  echo "== generating a fake card (one time)"
  ./tools/make-fake-card.py --out cards/dev --clean >/dev/null
fi

echo "== building the host simulator"
./tools/build-host.sh >/dev/null || { echo "build failed"; exit 1; }

log=$(mktemp)
"$JAVA_HOME/bin/java" -cp out/host/classes phototransfer.host.HostMain \
  --card cards/dev --port 0 --kbps 0 --latency 0 >"$log" 2>&1 &
pid=$!
trap 'kill $pid 2>/dev/null; rm -f "$log"' EXIT

for _ in $(seq 1 50); do
  port=$(sed -n 's|.*open    http://localhost:\([0-9]*\)/.*|\1|p' "$log" | head -1)
  [ -n "${port:-}" ] && break
  sleep 0.1
done
if [ -z "${port:-}" ]; then
  echo "server did not start:"; cat "$log"; exit 1
fi
B="http://localhost:$port"

code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
body() { curl -s "$@"; }

echo "== the page"
check "GET /"                   "$(code $B/)" 200
grep -q 'id="grid"' <(body $B/) && ok "the grid is served" || bad "no grid in the page"
check "GET /a/app.js"           "$(code $B/a/app.js)" 200
check "GET /a/../core (traversal)" "$(code $B/a/..%2f..%2fcore)" 404
check "GET /favicon.ico"        "$(code $B/favicon.ico)" 204

echo "== the listing"
info=$(body $B/api/info)
echo "$info" | grep -q '"model":"ILCE-6000"' && ok "model reported" || bad "model missing: $info"
files=$(body $B/api/files)
count=$(echo "$files" | sed -n 's/.*"count":\([0-9]*\).*/\1/p')
# independently: every media file on the card except decoys in dot-folders
expected=$(find cards/dev/DCIM cards/dev/MP_ROOT cards/dev/PRIVATE/M4ROOT/CLIP \
  cards/dev/PRIVATE/AVCHD/BDMV/STREAM -type f -not -path '*/.*' \
  \( -iname '*.jpg' -o -iname '*.arw' -o -iname '*.mp4' -o -iname '*.mts' \) | wc -l)
check "every media file listed" "$count" "$expected"
echo "$files" | grep -q 'AVF_INFO'      && bad "AVF_INFO leaked into the listing"   || ok "AVF_INFO skipped"
echo "$files" | grep -q '\.thumbnails'  && bad "dot-folders leaked"                 || ok "dot-folders skipped"
echo "$files" | grep -q 'NOTACLIP.DAT'  && bad "non-media file listed"              || ok "non-media skipped"
newest=$(echo "$files" | sed -n 's/.*"files":\[{"p":"\([^"]*\)".*/\1/p')
check "newest first"            "$newest" "PRIVATE/M4ROOT/CLIP/C0001.MP4"

echo "== previews (never decoded on the camera)"
tmp=$(mktemp -d)
curl -s -o "$tmp/t.jpg" -D "$tmp/t.h" "$B/api/thumb?p=DCIM/100MSDCF/DSC00103.JPG"
grep -qi '^x-orientation: 6' "$tmp/t.h" && ok "JPEG thumb carries orientation 6" || bad "thumb orientation missing"
size=$(wc -c < "$tmp/t.jpg"); [ "$size" -lt 4000 ] && ok "JPEG thumb is small ($size B)" || bad "thumb too big ($size B)"
curl -s -o "$tmp/p.jpg" "$B/api/preview?p=DCIM/101MSDCF/DSC00111.ARW"
size=$(wc -c < "$tmp/p.jpg"); [ "$size" -gt 100000 ] && ok "ARW preview extracted ($size B)" || bad "ARW preview missing ($size B)"
head -c2 "$tmp/p.jpg" | od -An -tx1 | grep -q 'ff d8' && ok "ARW preview is a JPEG" || bad "ARW preview is not a JPEG"
curl -s -o "$tmp/p.jpg" "$B/api/preview?p=DCIM/101MSDCF/DSC00111.ARW"
head -c4 "$tmp/p.jpg" | od -An -tx1 | grep -q 'ff d8 ff e1' \
  && ok "ARW preview carries injected Exif" || bad "no Exif header in ARW preview"
curl -s -o "$tmp/t.jpg" "$B/api/thumb?p=DCIM/100MSDCF/DSC00103.JPG"
head -c4 "$tmp/t.jpg" | od -An -tx1 | grep -q 'ff d8 ff e1' \
  && ok "thumb carries injected Exif" || bad "no Exif header in thumb"
curl -s -o "$tmp/c.jpg" "$B/api/preview?p=PRIVATE/M4ROOT/CLIP/C0001.MP4"
head -c2 "$tmp/c.jpg" | od -An -tx1 | grep -q 'ff d8' && ok "clip preview from THMBNL" || bad "clip preview missing"
check "AVCHD clip has no preview" "$(code "$B/api/preview?p=PRIVATE/AVCHD/BDMV/STREAM/00002.MTS")" 404
# the log is what a bug report is made of: a failure that does not say why is a
# failure somebody has to reproduce to understand
grep -q "because: no preview" "$log" && ok "a 404 says why in the log" || bad "no reason line for a 404"
grep -q "first client: " "$log" && ok "the first client is identified" || bad "no first-client line"
# a JavaScript error on somebody's phone is invisible from the camera unless the
# page can tell on itself
check "the page can report a fault" "$(code "$B/api/client-log?m=boom")" 200
grep -q "client: boom" "$log" && ok "a client fault reaches the log" || bad "client fault not logged"
check "an empty client fault is refused" "$(code "$B/api/client-log")" 400

echo "== originals and ranges"
check "full file"               "$(code "$B/api/file?p=DCIM/100MSDCF/DSC00101.JPG")" 200
check "range 100-199"           "$(code -H 'Range: bytes=100-199' "$B/api/file?p=DCIM/100MSDCF/DSC00101.JPG")" 206
n=$(curl -s -H 'Range: bytes=100-199' "$B/api/file?p=DCIM/100MSDCF/DSC00101.JPG" | wc -c)
check "range returns 100 bytes" "$n" 100
check "unsatisfiable range"     "$(code -H 'Range: bytes=999999999-' "$B/api/file?p=DCIM/100MSDCF/DSC00101.JPG")" 416

echo "== refusals"
check "path traversal"          "$(code "$B/api/file?p=../../../etc/passwd")" 400
check "absolute path"           "$(code "$B/api/file?p=/etc/passwd")" 400
check "missing file"            "$(code "$B/api/file?p=DCIM/100MSDCF/NOPE.JPG")" 404
check "unknown endpoint"        "$(code "$B/api/nope")" 404
check "POST is not allowed"     "$(code -X POST "$B/api/files")" 405

echo "== simulated camera Wi-Fi failure"
curl -s "$B/__dev/scenario?name=fail" >/dev/null
check "listing fails"           "$(code "$B/api/files?refresh=1")" 500
curl -s "$B/__dev/scenario?name=reset" >/dev/null
check "listing recovers"        "$(code "$B/api/files?refresh=1")" 200

echo "== the rest of the surface"
# /api/exif is what the facts line under a photo comes from
exif=$(body "$B/api/exif?p=DCIM/100MSDCF/DSC00103.JPG")
echo "$exif" | grep -q '"make":"SONY"' && ok "exif reports the maker" || bad "no make in exif: $exif"
echo "$exif" | grep -q '"aperture"' && ok "exif carries the exposure" || bad "no aperture in exif: $exif"
check "HEAD on the page"        "$(code -I "$B/")" 200
# a multi-range request is ignored rather than half-answered
check "multi-range ignored"     "$(code -H 'Range: bytes=0-9,20-29' "$B/api/file?p=DCIM/100MSDCF/DSC00101.JPG")" 200
# the simulator cannot draw a screen; it says so instead of pretending
check "no screen on the host"   "$(code "$B/api/shot")" 501
# the page may report twenty faults a session, then it is told to stop
for _ in $(seq 1 21); do last=$(code "$B/api/client-log?m=t"); done
check "client reports capped"   "$last" 429

echo "== the join QR"
check "join code renders"       "$(code "$B/__dev/qr?ssid=DIRECT-ab12:ILCE-6000&pass=4f8k2m9q")" 200
body "$B/__dev/qr?ssid=DIRECT-ab12:ILCE-6000&pass=4f8k2m9q" | grep -q '<svg' \
  && ok "join code is an SVG" || bad "join code is not an SVG"
payload=$(curl -sI "$B/__dev/qr?ssid=DIRECT-ab12:ILCE-6000&pass=4f8k2m9q" \
  | sed -n 's/^X-Qr-Payload: //p' | tr -d '\r')
# the WPA payload escapes : ; , " and \ inside the SSID, as the spec requires
check "join code payload"       "$payload" 'WIFI:T:WPA;S:DIRECT-ab12\:ILCE-6000;P:4f8k2m9q;;' 

rm -rf "$tmp"

echo
if [ "$fail" -eq 0 ]; then
  echo "$pass checks passed"
else
  echo "$fail of $((pass+fail)) checks FAILED"
  exit 1
fi
