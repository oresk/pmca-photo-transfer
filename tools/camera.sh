#!/usr/bin/env bash
# Everything that needs the physical camera, in one place. Linux desktop only:
# these subcommands talk to the card through lsusb/udisksctl and to the app
# through adb, both of which are habits of one laptop, not of the project.
#
#   tools/camera.sh mount [--keep]   mirror the card into cards/real, read-only
#   tools/camera.sh log [N]          print the last N lines of the app's log
#   tools/camera.sh deploy [--no-install]
#                                    install the APK, restart, save the LCD
#
# The camera's address is per-developer, so it is not in this file. Put it in
# tools/local.conf (gitignored; copy tools/local.conf.example) or pass HOST:
#
#   echo 'CAMERA_HOST=192.168.122.1:5555' >> tools/local.conf
#   HOST=192.168.122.1:5555 tools/camera.sh deploy
set -euo pipefail

HERE=$(cd "$(dirname "$0")/.." && pwd)

# per-machine addresses; env wins over the file
if [ -f "$HERE/tools/local.conf" ]; then
    # shellcheck disable=SC1091
    . "$HERE/tools/local.conf"
fi

usage() {
    sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'
    exit "${1:-1}"
}

need_host() {
    HOST=${HOST:-${CAMERA_HOST:-}}
    if [ -z "$HOST" ]; then
        echo "no camera address." >&2
        echo "  echo 'CAMERA_HOST=192.168.122.1:5555' >> tools/local.conf" >&2
        echo "  (see tools/local.conf.example)  or:  HOST=<ip>:5555 $0 $1" >&2
        exit 1
    fi
}

# Does the camera's card exist on this machine's USB bus?
find_device() {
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
}

cmd_mount() {
    local keep=0
    [ "${1:-}" = "--keep" ] && keep=1
    find_device
    echo "== mounting $DEV read-only"
    MOUNT=$(udisksctl mount -b "$DEV" -o ro | sed -n 's/.* at \(.*\)\.$/\1/p')
    [ -n "$MOUNT" ] || { echo "mount failed" >&2; exit 1; }
    echo "   at $MOUNT"

    echo "== mirroring into $HERE/cards/real (read-only, nothing is written back)"
    mkdir -p "$HERE/cards/real"
    rsync -a --info=progress2 \
        --exclude 'AVF_INFO' --exclude 'PHOTOTRANSFER' --exclude 'RECIPLAB' \
        --exclude 'TWEAKLOG.TXT' \
        "$MOUNT"/ "$HERE/cards/real"/

    echo
    echo "== mirrored"
    find "$HERE/cards/real" -iname '*.jpg' | wc -l | sed 's/^/   JPEGs: /'
    find "$HERE/cards/real" -iname '*.arw' | wc -l | sed 's/^/   RAWs:  /'
    du -sh "$HERE/cards/real" | sed 's/^/   size:  /'

    if [ "$keep" -eq 1 ]; then
        echo
        echo "left mounted at $MOUNT (udisksctl unmount -b $DEV to release it)"
    else
        echo "== unmounting"
        udisksctl unmount -b "$DEV"
    fi
    echo
    echo "now:  tools/run-host.sh --card cards/real"
}

cmd_log() {
    local lines=${1:-60}
    find_device
    MOUNT=$(udisksctl mount -b "$DEV" -o ro | sed -n 's/.* at \(.*\)\.$/\1/p')
    [ -n "$MOUNT" ] || { echo "mount failed" >&2; exit 1; }

    LOG="$MOUNT/PHOTOTRANSFER/LOG.TXT"
    if [ -f "$LOG" ]; then
        echo "== $LOG"
        if [ "$lines" -eq 0 ]; then
            cat "$LOG"
        else
            tail -n "$lines" "$LOG"
        fi
    else
        echo "no PHOTOTRANSFER/LOG.TXT on the card — has the app been opened since it was installed?" >&2
        ls "$MOUNT" >&2
    fi
    echo
    echo "== also on the card:"
    for d in RECIPLAB PHOTOTRANSFER; do [ -d "$MOUNT/$d" ] && echo "   $d/"; done
    udisksctl unmount -b "$DEV" >/dev/null
    echo
    echo "no cable?  http://<camera-address>:8080/api/log?lines=$lines"
}

# Install and restart in a way the camera tolerates. Two measured quirks make
# this fiddly, both documented in docs/camera.md:
#
#   * the app must not be in the foreground when it is installed (it froze the
#     camera twice), and `am start` of phototransfer.app is refused while the
#     Sony launcher or the app itself is resumed - but starting *another* app is
#     always allowed. So: start OpenMemories Tweak, install, start our app.
#   * leaving the app turns the Wi-Fi off, which would cut this very link.
#     PHOTOTRANSFER/KEEPWIFI on the card stops that.
cmd_deploy() {
    need_host deploy
    local out=${OUT:-/tmp/lcd.png}
    local tweak="com.github.ma1co.openmemories.tweak/.MainActivity"
    local app="phototransfer.app/.MainActivity"

    adb connect "$HOST" >/dev/null 2>&1 || true
    adb -s "$HOST" wait-for-device
    echo "device: $(adb -s "$HOST" shell dumpsys activity activities \
        | sed -n 's/.*mResumedActivity: HistoryRecord{[^ ]* \([^}]*\)}/\1/p')"

    # get our app out of the foreground the only way that is allowed
    adb -s "$HOST" shell am start -n "$tweak" >/dev/null 2>&1 || true
    sleep 2

    if [ "${1:-}" != "--no-install" ]; then
        adb -s "$HOST" install -r "$HERE/dist/photo-transfer.apk" | tail -1
    fi

    adb -s "$HOST" shell am start -n "$app" >/dev/null 2>&1 || true
    sleep 6

    curl -s -m 20 -o "$out" "http://${HOST%:*}:8080/api/shot"
    if command -v convert >/dev/null 2>&1; then
        # 856x480 = 66x37 mm, the glass as the eye sees it
        convert "$out" -resize '856x480!' "${out%.png}-glass.png"
        echo "saved $out and ${out%.png}-glass.png"
    else
        echo "saved $out (install ImageMagick for the glass-sized copy)"
    fi
}

case "${1:-}" in
    mount)  shift; cmd_mount "$@" ;;
    log)    shift; cmd_log "$@" ;;
    deploy) shift; cmd_deploy "$@" ;;
    ""|-h|--help|help) usage 0 ;;
    *)      echo "unknown subcommand: $1" >&2; usage 1 ;;
esac
