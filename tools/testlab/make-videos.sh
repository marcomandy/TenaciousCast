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

# The library for the phase 4 tests, in the share "library". All names are invented.
make_library() {
  local root="$LAB/library"
  clip() { # path, text, seconds
    [ -f "$root/$1" ] && return
    mkdir -p "$(dirname "$root/$1")"
    ffmpeg -hide_banner -loglevel error -y -f lavfi -i "testsrc2=size=1280x720:rate=30" \
      -f lavfi -i "sine=frequency=440:sample_rate=48000,volume=0.001" \
      -vf "drawbox=y=200:w=iw:h=330:color=black:t=fill,drawtext=font=monospace:text='$2':fontsize=150:fontcolor=white:x=(w-tw)/2:y=210,drawtext=font=monospace:text='%{pts\:hms}':fontsize=110:fontcolor=white:x=(w-tw)/2:y=390,format=yuv420p" \
      -t "$3" -c:v libx264 -preset ultrafast -g 60 -b:v 3M -c:a aac -ac 2 -b:a 128k -movflags +faststart -f mp4 "$root/$1.part"
    mv "$root/$1.part" "$root/$1"
  }
  copy() { mkdir -p "$(dirname "$root/$2")"; cp --update=none "$root/$1" "$root/$2"; }
  local n
  for n in 1 2 3; do clip "Series/Blue Lamp/Season 1/Blue.Lamp.S01E0$n.mp4" "S01E0$n" 60; done
  for n in 1 2; do clip "Series/Blue Lamp/Season 2/Blue.Lamp.S02E0$n.mp4" "S02E0$n" 60; done
  clip "Series/Blue Lamp/Specials/Blue.Lamp.S00E01.mp4" "S00E01" 60
  clip "Series/Animation/Paper Boats/Paper Boats 1x01.mp4" "1x01" 10
  clip "Series/Animation/Paper Boats/Paper Boats 1x02.mp4" "1x02" 10
  for n in $(seq -w 1 40); do copy "Series/Animation/Paper Boats/Paper Boats 1x01.mp4" "Series/Animation/Forty Steps/Forty Steps $n.mp4"; done
  copy "Series/Animation/Paper Boats/Paper Boats 1x01.mp4" "Series/Animation/Lonely Pilot.mp4"
  copy "Series/Animation/Paper Boats/Paper Boats 1x01.mp4" "Series/Stone Garden/Stagione 1/Episodio 2.mp4"
  copy "Series/Animation/Paper Boats/Paper Boats 1x01.mp4" "Series/Stone Garden/Stagione 1/Episodio 10.mp4"
  clip "Movies/Grey Harbour (1994).mp4" "FILM A" 60
  clip "Movies/Long Road (2001)/long.road.mp4" "LONG" 1800
  clip "Movies/Star Mill/Star Mill 1 (1990).mp4" "MILL 1" 40
  clip "Movies/Star Mill/Star Mill 2 (1992).mp4" "MILL 2" 40
  clip "Movies/Two Discs (1988)/Two Discs CD1.mp4" "CD1" 40
  clip "Movies/Two Discs (1988)/Two Discs CD2.mp4" "CD2" 40
  copy "Movies/Grey Harbour (1994).mp4" "Movies/Documentaries/Salt and Wind [2010].mp4"
}

# A folder with mixed formats, for the phase 5 tests. Each video is 40 s long.
make_mixed() {
  local root="$OUT/mixed"
  mkdir -p "$root"
  mixed() { # name, size, rate, options
    local name="$1" size="$2" rate="$3" text="${1%%.*}"
    shift 3
    [ -f "$root/$name" ] && return
    ffmpeg -hide_banner -loglevel error -y -f lavfi -i "testsrc2=size=$size:rate=$rate" \
      -f lavfi -i "sine=frequency=440:sample_rate=48000,volume=0.001" \
      -vf "drawbox=y=ih/3:w=iw:h=ih/3:color=black:t=fill,drawtext=font=monospace:text='$text %{pts\:hms}':fontsize=h/10:fontcolor=white:x=(w-tw)/2:y=(h-th)/2" \
      -t 40 "$@" "$root/part.${name##*.}"
    mv "$root/part.${name##*.}" "$root/$name"
  }
  local x264=(-c:v libx264 -preset ultrafast -pix_fmt yuv420p -b:v 4M)
  mixed "01 h264 aac.mp4" 1280x720 25 "${x264[@]}" -c:a aac -ac 2
  mixed "02 h264 aac.mkv" 1920x1080 24 "${x264[@]}" -c:a aac -ac 2
  mixed "03 h264 ac3.mkv" 1280x720 25 "${x264[@]}" -c:a ac3 -ac 6
  mixed "04 hevc10 dts.mkv" 1920x1080 24 -c:v libx265 -preset ultrafast -x265-params log-level=error -pix_fmt yuv420p10le -b:v 3M -strict -2 -c:a dca -ac 2
  mixed "05 xvid mp3.avi" 720x400 25 -c:v mpeg4 -vtag XVID -pix_fmt yuv420p -b:v 1500k -c:a libmp3lame -ac 2
  mixed "06 h264 aac.mov" 1280x720 30 "${x264[@]}" -c:a aac -ac 2
  mixed "07 mpeg2.ts" 720x576 25 -c:v mpeg2video -pix_fmt yuv420p -flags +ilme+ildct -b:v 4M -c:a mp2 -ac 2
  mixed "08 wmv.wmv" 640x480 25 -c:v wmv2 -pix_fmt yuv420p -b:v 1500k -c:a wmav2 -ac 2
}

case "${1:-all}" in
  short) make_mp4 short.mp4 600 8M +faststart; make_mp4 moov-at-end.mp4 120 8M 0 ;;
  long) make_mp4 long.mp4 7500 5M +faststart ;;
  formats) make_formats ;;
  library) make_library ;;
  mixed) make_mixed ;;
  all) "$0" short; "$0" formats; "$0" long; "$0" library; "$0" mixed ;;
  *) echo "Usage: $0 short|formats|long|library|mixed|all" >&2; exit 2 ;;
esac
