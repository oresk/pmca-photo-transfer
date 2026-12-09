#!/usr/bin/env bash
# Install the APK on a camera that is reachable over adb (Wi-Fi or cable), start
# it again, and save the LCD as the eye sees it.
#
#   tools/camera-deploy.sh                 # install + restart + screenshot
#   tools/camera-deploy.sh --no-install    # just restart and screenshot
#
# Two things make this hands-free, both measured on an ILCE-6000:
#
#   * the app must not be in the foreground when it is installed (it froze the
#     camera twice), and `am start` of camweb.app is refused while the Sony
#     launcher or camweb itself is resumed - but starting *another* app is
#     always allowed. So: start OpenMemories Tweak, install, start camweb.
#   * leaving the app turns the Wi-Fi off, which would cut this very link.
#     CAMWEB/KEEPWIFI on the card stops that.
set -euo pipefail

HOST=${HOST:-192.168.80.165:5555}
HERE=$(cd "$(dirname "$0")/.." && pwd)
OUT=${OUT:-/tmp/lcd.png}
TMP="com.github.ma1co.openmemories.tweak/.MainActivity"
APP="camweb.app/.MainActivity"

adb connect "$HOST" >/dev/null 2>&1 || true
adb -s "$HOST" wait-for-device
echo "device: $(adb -s "$HOST" shell dumpsys activity activities | sed -n 's/.*mResumedActivity: HistoryRecord{[^ ]* \([^}]*\)}/\1/p')"

# get our app out of the foreground the only way that is allowed
adb -s "$HOST" shell am start -n "$TMP" >/dev/null 2>&1 || true
sleep 2

if [ "${1:-}" != "--no-install" ]; then
    adb -s "$HOST" install -r "$HERE/dist/camweb.apk" | tail -1
fi

adb -s "$HOST" shell am start -n "$APP" >/dev/null 2>&1 || true
sleep 6

curl -s -m 20 -o "$OUT" "http://${HOST%:*}:8080/api/shot"
convert "$OUT" -resize '856x480!' "${OUT%.png}-glass.png"
echo "saved $OUT and ${OUT%.png}-glass.png (856x480 = 66x37 mm)"
