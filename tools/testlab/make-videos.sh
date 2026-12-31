#!/usr/bin/env bash
# Makes the phase 0 test videos. Each video shows a timecode and a frame counter.
# The audio is almost silent, because the TV volume can be high.
set -euo pipefail
LAB="${TENACIOUSCAST_LAB:-$HOME/.cache/tenaciouscast-lab}"
OUT="$LAB/videos"
mkdir -p "$OUT"

make_mp4() { # name, seconds, video bitrate, movflags
  [ -f "$OUT/$1" ] && { echo "$1 is already there"; return; }
  ffmpeg -hide_banner -loglevel error -y \
    -f lavfi -i "testsrc2=size=1920x1080:rate=30" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000,volume=0.001" \
    -vf "drawbox=y=360:w=iw:h=400:color=black:t=fill,drawtext=font=monospace:text='%{pts\:hms}':fontsize=220:fontcolor=white:x=(w-tw)/2:y=390,drawtext=font=monospace:text='F%{n}':fontsize=100:fontcolor=white:x=(w-tw)/2:y=630,format=yuv420p" \
    -t "$2" -c:v libx264 -preset ultrafast -profile:v high -level 4.1 -g 60 \
    -b:v "$3" -minrate "$3" -maxrate "$3" -bufsize "$3" -x264-params "nal-hrd=cbr" \
    -c:a aac -ac 2 -b:a 128k -movflags "$4" -f mp4 "$OUT/$1.part"
  mv "$OUT/$1.part" "$OUT/$1"
  ls -l "$OUT/$1"
}

# One 60 s sample for each format. The source is short.mp4.
make_formats() {
  [ -f "$OUT/short.mp4" ] || "$0" short
  sample() { ffmpeg -hide_banner -loglevel error -y -t 60 -i "$OUT/short.mp4" "$@"; }
  sample -c:v copy -c:a ac3 -ac 2 -b:a 384k "$OUT/h264-ac3.mkv"
  sample -c:v copy -c:a eac3 -b:a 256k "$OUT/h264-eac3.mkv"
  sample -c:v copy -strict -2 -c:a dca -ar 48000 -ac 2 -b:a 768k "$OUT/h264-dts.mkv"
  sample -c:v libx264 -preset ultrafast -b:v 8M -pix_fmt yuv420p10le -c:a copy "$OUT/h264-10bit.mkv"
  sample -c:v libx265 -preset ultrafast -b:v 5M -x265-params log-level=error -pix_fmt yuv420p10le -c:a ac3 "$OUT/hevc10-ac3.mkv"
  sample -vf scale=720:-2 -c:v mpeg4 -vtag XVID -b:v 1500k -c:a libmp3lame "$OUT/xvid.avi"
}

case "${1:-all}" in
  short) make_mp4 short.mp4 600 8M +faststart; make_mp4 moov-at-end.mp4 120 8M 0 ;;
  long) make_mp4 long.mp4 7500 5M +faststart ;;
  formats) make_formats ;;
  all) "$0" short; "$0" formats; "$0" long ;;
  *) echo "Usage: $0 short|formats|long|all" >&2; exit 2 ;;
esac
