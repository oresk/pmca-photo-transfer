#!/usr/bin/env bash
# How long does it take to move N thumbnails, and does more concurrency help?
#
#   tools/measure-thumbs.sh                  # 40 thumbs, 12 at a time, local
#   tools/measure-thumbs.sh 60 6             # 60 thumbs, 6 at a time
#   BASE=http://<camera-ip>:8080 tools/measure-thumbs.sh 60 12
#
# The camera's address comes from BASE, $CAMERA_BASE (tools/local.conf), or the
# local simulator, in that order.
#
# The server caps its own concurrency (AppPlatform.maxConnections), so raising
# the client number past that only queues: this measures where the cap starts
# costing wall-clock time.
set -euo pipefail

HERE=$(cd "$(dirname "$0")/.." && pwd)
[ -f "$HERE/tools/local.conf" ] && . "$HERE/tools/local.conf"

COUNT=${1:-40}
JOBS=${2:-12}
BASE=${BASE:-${CAMERA_BASE:-http://127.0.0.1:8080}}

URLS=$(curl -s -m 30 "$BASE/api/files?kind=jpg&limit=$COUNT" \
  | python3 -c 'import json,sys;print("\n".join("'"$BASE"'/api/thumb?p="+__import__("urllib.parse",fromlist=["quote"]).quote(f["p"]) for f in json.load(sys.stdin)["files"][:int(sys.argv[1])]))' "$COUNT")

N=$(printf '%s\n' "$URLS" | wc -l)
echo "$N thumbs, $JOBS at a time, from $BASE"

start=$(date +%s.%N)
printf '%s\n' "$URLS" | xargs -P "$JOBS" -I{} curl -s -m 60 -o /dev/null {}
end=$(date +%s.%N)
awk -v s="$start" -v e="$end" -v n="$N" 'BEGIN{
  printf "  wall %.2fs   %.2fs per thumb\n", e-s, (e-s)/n
}'
