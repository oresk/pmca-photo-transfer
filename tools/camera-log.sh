#!/usr/bin/env bash
# Read the app's log off the camera's card without a shell on the camera:
# mount read-only, print CAMWEB/LOG.TXT, unmount. Nothing is written.
#
#   tools/camera-log.sh            # last 60 lines
#   tools/camera-log.sh 200        # last 200
#   tools/camera-log.sh 0          # everything
#
# Once the app is installed, the same log is also served at
# http://<camera-address>:8080/api/log?lines=200 — no cable, no mount.
set -euo pipefail

LINES=${1:-60}

if ! lsusb | grep -q '054c:'; then
  echo "no Sony camera on the bus." >&2
  echo "on the camera: MENU -> Setup -> USB Connection -> Mass Storage, camera on, then plug in" >&2
  exit 1
fi

DEV=$(lsblk -lno NAME,FSTYPE | awk '$2=="vfat"{print "/dev/"$1; exit}')
[ -n "${DEV:-}" ] || { echo "camera connected but no vfat card appeared" >&2; exit 1; }

MOUNT=$(udisksctl mount -b "$DEV" -o ro | sed -n 's/.* at \(.*\)\.$/\1/p')
[ -n "$MOUNT" ] || { echo "mount failed" >&2; exit 1; }

LOG="$MOUNT/CAMWEB/LOG.TXT"
if [ -f "$LOG" ]; then
  echo "== $LOG"
  if [ "$LINES" -eq 0 ]; then
    cat "$LOG"
  else
    tail -n "$LINES" "$LOG"
  fi
else
  echo "no CAMWEB/LOG.TXT on the card — has the app been opened since it was installed?" >&2
  ls "$MOUNT" >&2
fi

echo
echo "== also on the card:"
for d in RECIPLAB CAMWEB; do [ -d "$MOUNT/$d" ] && echo "   $d/"; done
udisksctl unmount -b "$DEV" >/dev/null
