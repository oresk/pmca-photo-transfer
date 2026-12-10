#!/usr/bin/env bash
# Everything that needs the physical camera, in one place. Linux desktop only:
# these subcommands talk to the card through lsusb/udisksctl and to the app
# through adb, both of which are habits of one laptop, not of the project.
#
#   tools/camera.sh mount [--keep]   mirror the card into cards/real, read-only
#   tools/camera.sh log [N]          print the last N lines of the app's log
#   tools/camera.sh deploy [--no-install]
#                                    install the APK, restart, save the LCD
#   tools/camera.sh kill             stop the app (so an install cannot freeze it)
#   tools/camera.sh reboot           reboot the camera (for a frozen panel)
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

# Which block device is the camera's card? The USB vendor id is the honest
# answer: 054c is Sony, so a card reader and a USB stick plugged in at the same
# time cannot make this mirror the wrong volume. Anything that is not a Sony
# volume is not a candidate at all.
find_device() {
    local dev vendor found=""

    if ! command -v udevadm >/dev/null 2>&1; then
        # no udev to ask, so there is nothing to check the vendor against: use the
        # only vfat volume and say out loud that it was a guess
        DEV=$(lsblk -lno NAME,FSTYPE | awk '$2=="vfat"{print "/dev/"$1; exit}')
        [ -n "${DEV:-}" ] || { echo "no vfat volume appeared" >&2; exit 1; }
        echo "warning: udevadm not found, so $DEV was picked without checking" >&2
        echo "         that it is the camera's card and not another disk" >&2
        return
    fi

    local sony=()
    for dev in $(lsblk -lno NAME,FSTYPE | awk '$2=="vfat"{print $1}'); do
        vendor=$(udevadm info -q property -n "/dev/$dev" 2>/dev/null \
                 | sed -n 's/^ID_VENDOR_ID=//p')
        [ "$vendor" = "054c" ] && sony+=("/dev/$dev")
    done

    # A body in mass storage mode offers two Sony volumes: the card and a
    # ~1 MB internal memory for app data. Pick by content, not by luck: a card
    # has DCIM/, and the internal one does not. Two volumes that both look like
    # cards is the case worth refusing.
    if [ "${#sony[@]}" -gt 1 ]; then
        local cards=() mnt
        for dev in "${sony[@]}"; do
            mnt=$(udisksctl mount -b "$dev" -o ro 2>/dev/null | sed -n 's/.* at \(.*\)\.$/\1/p')
            [ -n "$mnt" ] || continue
            [ -d "$mnt/DCIM" ] && cards+=("$dev")
            udisksctl unmount -b "$dev" >/dev/null 2>&1
        done
        if [ "${#cards[@]}" -gt 1 ]; then
            echo "${#cards[@]} Sony volumes each contain a DCIM/ folder:" >&2
            printf '   %s\n' "${cards[@]}" >&2
            echo "unplug the ones that are not the camera you mean." >&2
            exit 1
        fi
        [ "${#cards[@]}" -eq 1 ] && found=${cards[0]}
    elif [ "${#sony[@]}" -eq 1 ]; then
        found=${sony[0]}
    fi

    if [ -z "$found" ]; then
        if ! lsusb | grep -q '054c:'; then
            echo "no Sony camera on the bus." >&2
            echo "on the camera: MENU -> Setup -> USB Connection -> Mass Storage, camera on, then plug in" >&2
        else
            echo "the camera is on the bus but no vfat volume of its own appeared" >&2
            echo "(is it in Mass Storage mode, with a card in it?)" >&2
        fi
        exit 1
    fi
    DEV="$found"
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
        --exclude 'AVF_INFO' --exclude 'PHOTOXFR' \
        --exclude 'RECIPLAB' --exclude 'RECIPES' --exclude 'PROFILES.TXT' \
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

    LOG="$MOUNT/PHOTOXFR/LOG.TXT"
    if [ -f "$LOG" ]; then
        echo "== $LOG"
        if [ "$lines" -eq 0 ]; then
            cat "$LOG"
        else
            tail -n "$lines" "$LOG"
        fi
    else
        echo "no PHOTOXFR/LOG.TXT on the card — has the app been opened since it was installed?" >&2
        ls "$MOUNT" >&2
    fi
    echo
    echo "== also on the card:"
    for d in RECIPLAB PHOTOXFR; do [ -d "$MOUNT/$d" ] && echo "   $d/"; done
    udisksctl unmount -b "$DEV" >/dev/null
    echo
    echo "no cable?  http://<camera-address>:8080/api/log?lines=$lines"
}

# A running copy is the problem, foreground or not: pushing the app out of the
# foreground and installing behind it froze the panel twice, so the check is the
# process, not the resumed activity.
#
# No early exit in these pipelines. `awk ... {print; exit}` closes the pipe while
# adb is still writing a full process list, adb dies of SIGPIPE, and `set -o
# pipefail` turns that into a failed command substitution -- which `set -e` then
# treats as the end of the script. It made app_pid() fail silently on any camera
# with more than a pipe buffer of processes.
app_pid() {
    local listing
    listing=$(timeout 20 adb -s "$HOST" shell ps 2>/dev/null | tr -d '\r' || true)
    printf '%s\n' "$listing" \
        | awk '$NF ~ /^phototransfer[.]app$/ && !seen {print $2; seen = 1}'
}

# Everything below assumes adb answers. When it does not -- the daemon is off in
# Tweak, the camera is rebooting, the address changed -- say so once, in words,
# instead of dying inside a pipeline and printing nothing at all.
need_adb() {
    timeout 10 adb connect "$HOST" >/dev/null 2>&1 || true
    if ! timeout 10 adb devices 2>/dev/null | tr -d '\r' | awk -v h="$HOST" \
            '$1 == h && $2 == "device" { found = 1 } END { exit found ? 0 : 1 }'; then
        echo "adb is not answering on $HOST." >&2
        echo "is adb enabled in OpenMemories Tweak, and the camera on the network?" >&2
        echo "  adb connect $HOST && adb devices" >&2
        exit 1
    fi
}

resumed_activity() {
    timeout 20 adb -s "$HOST" shell dumpsys activity activities 2>/dev/null \
        | tr -d '\r' \
        | sed -n 's/.*mResumedActivity: HistoryRecord{[^ ]* \([^}]*\)}/\1/p' \
        | awk 'NR == 1 {print}'
}

is_our_app() {
    case "${1:-}" in
        phototransfer.app*) return 0 ;;
        *) return 1 ;;
    esac
}

# Install and restart in a way the camera tolerates. Two measured quirks make
# this fiddly, both documented in docs/camera.md:
#
#   * the app must not be in the foreground when it is installed (it froze the
#     camera twice), and `am start` of phototransfer.app is refused while the
#     Sony launcher or the app itself is resumed - but starting *another* app is
#     always allowed. So: start OpenMemories Tweak, install, start our app.
#   * leaving the app used to turn the Wi-Fi off; it no longer touches the radio,
#     which is the camera's own setting (Tweak's "Enable Wifi" is permanent).
cmd_deploy() {
    need_host deploy
    need_adb
    local out=${OUT:-/tmp/lcd.png}
    local tweak="com.github.ma1co.openmemories.tweak/.MainActivity"
    local app="phototransfer.app/.MainActivity"

    # This body powers itself off after about a minute of being idle and drops
    # off the network while it does, so no adb call may block forever: each one
    # is bounded, and the two that the camera is fussy about are retried.
    adb_do() { timeout 120 adb -s "$HOST" "$@"; }

    adb connect "$HOST" >/dev/null 2>&1 || true
    if ! timeout 60 adb -s "$HOST" wait-for-device; then
        echo "the camera did not answer on $HOST within 60 s." >&2
        echo "check that the adb daemon is on and the address is right:" >&2
        echo "  adb connect $HOST && adb devices" >&2
        exit 1
    fi
    echo "device: $(adb_do shell dumpsys activity activities \
        | sed -n 's/.*mResumedActivity: HistoryRecord{[^ ]* \([^}]*\)}/\1/p')"

    # get our app out of the foreground the only way that is allowed
    adb_do shell am start -n "$tweak" >/dev/null 2>&1 || true
    sleep 2

    if [ "${1:-}" != "--no-install" ]; then
        # Installing while our app is in the foreground freezes the camera: the
        # system's "starting" window stays on the panel because the app's first
        # draw never completes, the panel goes black and no key reaches it. That
        # is the measured cause of the freezes in docs/camera.md, so the app is
        # pushed out of the way first, and the install refuses to proceed if it
        # is still there.
        pid=$(app_pid)
        if [ -n "$pid" ] && [ "${1:-}" != "--force" ]; then
            echo "refusing to install: phototransfer.app is running (pid $pid)." >&2
            echo "Installing over a running copy freezes the panel -- the system's" >&2
            echo "black \"starting\" window stays up and no key reaches the app." >&2
            echo >&2
            echo "  tools/camera.sh kill        # then run deploy again (seconds)" >&2
            echo "  tools/camera.sh reboot      # heavier: Tweak settings are lost" >&2
            echo "  tools/camera.sh deploy --force   # install anyway, then reboot" >&2
            exit 1
        fi
        timeout 300 adb -s "$HOST" install -r "$HERE/dist/photo-transfer.apk" | tail -1
    fi

    # `am start` of our own app is refused while the Sony launcher (or our app) is
    # resumed, but starting *another* app is always allowed -- so bounce through
    # Tweak when something else is in front. The refusal exits 0 and only prints a
    # warning, so the check is the resumed activity afterwards, not the exit code.
    if ! is_our_app "$(resumed_activity)"; then
        adb_do shell am start -n "$tweak" >/dev/null 2>&1 || true
        sleep 2
    fi
    adb_do shell am start -n "$app" >/dev/null 2>&1 || true
    sleep 2
    if ! is_our_app "$(resumed_activity)"; then
        echo "warning: the app is installed but did not come to the front" >&2
        echo "         (resumed: $(resumed_activity)); press it in the Application List" >&2
    fi
    sleep 5

    # the server needs a moment to bind its port; the shot is the point of the
    # exercise, so ask more than once before giving up
    tries=0
    until curl -sf -m 20 -o "$out" "http://${HOST%:*}:8080/api/shot"; do
        tries=$((tries + 1))
        [ "$tries" -ge 3 ] && { echo "no screenshot from http://${HOST%:*}:8080/api/shot" >&2; exit 1; }
        sleep 3
    done
    if command -v convert >/dev/null 2>&1; then
        "$HERE/tools/lcd-glass.sh" "$out"
        echo "saved $out and ${out%.png}-glass.png"
    else
        echo "saved $out (install ImageMagick for the glass-sized copy)"
    fi
}

# Stop the app so the next install does not land on a running copy. adb cannot
# kill another app's process on Android 2.3, but Tweak's telnet daemon gives a
# root shell with no password, and that can. A reboot also works -- and costs a
# trip into Tweak afterwards, because its settings do not survive one.
cmd_kill() {
    local pid
    need_host kill
    need_adb
    pid=$(app_pid)
    if [ -z "$pid" ]; then
        echo "phototransfer.app is not running"
        return 0
    fi
    if ! timeout 5 bash -c "echo > /dev/tcp/${HOST%:*}/23" 2>/dev/null; then
        echo "no root shell: Tweak's telnet daemon is not answering on ${HOST%:*}:23" >&2
        echo "enable it in OpenMemories Tweak, or reboot and install what you have." >&2
        return 1
    fi
    echo "killing phototransfer.app (pid $pid) through Tweak's root shell"
    { sleep 2; printf 'android_console.sh\n'; sleep 3; printf 'kill -9 %s\n' "$pid"; sleep 2; } \
        | timeout 25 nc -w 20 "${HOST%:*}" 23 >/dev/null 2>&1 || true
    sleep 2
    if [ -n "$(app_pid)" ]; then
        echo "still running; a reboot is the fallback" >&2
        return 1
    fi
    echo "stopped"
}

# A frozen panel -- black screen, no key answers, but adb and the page still up
# -- is recoverable with a reboot of the camera's Android subsystem, which is
# gentler than pulling the battery and loses nothing on the card.
cmd_reboot() {
    need_host reboot
    echo "rebooting the camera (try this before the battery)"
    timeout 30 adb -s "$HOST" reboot 2>&1 | tail -2 || true

    # A boot takes minutes on this body, and adb may answer "offline" from its own
    # cache before adbd is listening, so poll for the state rather than trusting
    # a single wait.
    echo "waiting for it to come back (up to 5 minutes)..."
    for i in $(seq 1 60); do
        sleep 5
        timeout 5 adb connect "$HOST" >/dev/null 2>&1 || true
        if timeout 5 adb devices 2>/dev/null | tr -d '\r' | grep -q "^${HOST}[[:space:]]*device$"; then
            echo "back after about $((i * 5)) s: $(resumed_activity)"
            return 0
        fi
    done
    echo "not back after 5 minutes; the battery is next" >&2
    return 1
}

case "${1:-}" in
    kill)   shift; cmd_kill "$@" ;;
    reboot) shift; cmd_reboot "$@" ;;
    mount)  shift; cmd_mount "$@" ;;
    log)    shift; cmd_log "$@" ;;
    deploy) shift; cmd_deploy "$@" ;;
    ""|-h|--help|help) usage 0 ;;
    *)      echo "unknown subcommand: $1" >&2; usage 1 ;;
esac
