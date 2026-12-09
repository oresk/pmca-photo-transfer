#!/usr/bin/env bash
# Mirror the camera's card into cards/real, read-only, so the development loop
# keeps working with the real thing after the camera is unplugged.
#
#   tools/mirror-card.sh            # mount /dev/sdX1 ro, rsync, unmount
#   tools/mirror-card.sh --keep     # leave it mounted afterwards
#
# Nothing is ever written to the card.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
DEST="$ROOT/cards/real"
KEEP=0
[ "${1:-}" = "--keep" ] && KEEP=1

if ! lsusb | grep -q '054c:'; then
  echo "no Sony camera on the bus." >&2
  echo "on the camera: MENU -> Setup -> USB Connection -> Mass Storage, camera on, then plug in" >&2
  exit 1
fi

DEV=$(lsblk -lno NAME,FSTYPE | awk '$2=="vfat"{print "/dev/"$1; exit}')
if [ -z "${DEV:-}" ]; then
  echo "the camera is connected but no vfat card appeared" >&2
  echo "(is the camera in Mass Storage mode, with a card in it?)" >&2
  exit 1
fi

echo "== mounting $DEV read-only"
MOUNT=$(udisksctl mount -b "$DEV" -o ro | sed -n 's/.* at \(.*\)\.$/\1/p')
[ -n "$MOUNT" ] || { echo "mount failed" >&2; exit 1; }
echo "   at $MOUNT"

echo "== mirroring into $DEST (read-only, nothing is written back)"
mkdir -p "$DEST"
rsync -a --info=progress2 \
  --exclude 'AVF_INFO' --exclude 'CAMWEB' --exclude 'RECIPLAB' \
  --exclude 'TWEAKLOG.TXT' \
  "$MOUNT"/ "$DEST"/

echo
echo "== mirrored"
find "$DEST" -iname '*.jpg' | wc -l | sed 's/^/   JPEGs: /'
find "$DEST" -iname '*.arw' | wc -l | sed 's/^/   RAWs:  /'
du -sh "$DEST" | sed 's/^/   size:  /'

if [ "$KEEP" -eq 1 ]; then
  echo
  echo "left mounted at $MOUNT (udisksctl unmount -b $DEV to release it)"
else
  echo "== unmounting"
  udisksctl unmount -b "$DEV"
fi

cat <<EOF

now:  tools/run-host.sh --card cards/real
EOF
