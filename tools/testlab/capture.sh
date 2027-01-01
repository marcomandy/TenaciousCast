#!/usr/bin/env bash
# Takes a photo of the TV with the phone. Usage: capture.sh NAME [OUTPUT_FOLDER]
set -euo pipefail
PHONE="${PHONE:?Set PHONE to the adb address of the phone}"
PACKAGE=com.tenaciouscast.testlab
NAME="$1"
OUT="${2:-.}"
FILE="/sdcard/Android/data/$PACKAGE/files/$NAME.jpg"
adb -s "$PHONE" shell "rm -f $FILE; input keyevent KEYCODE_WAKEUP; am start -W -n $PACKAGE/.CaptureActivity --es name $NAME" >/dev/null
for _ in $(seq 20); do
  sleep 1
  if adb -s "$PHONE" shell "logcat -d -s TenaciousTestLab:I | grep -q 'CAPTURED $NAME\$' && test -s $FILE"; then
    adb -s "$PHONE" pull "$FILE" "$OUT/$NAME.jpg"
    exit 0
  fi
done
adb -s "$PHONE" logcat -d -s TenaciousTestLab | tail -5 >&2
exit 1
