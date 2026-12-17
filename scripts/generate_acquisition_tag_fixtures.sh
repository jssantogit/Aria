#!/usr/bin/env bash
# Generate only locally synthesized audio for Android tag integration checks.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out="$root/app/src/androidTest/assets/acquisition-tag-fixtures"
mkdir -p "$out"
command -v ffmpeg >/dev/null
generate() {
  local extension="$1"
  shift
  ffmpeg -hide_banner -loglevel error -nostdin -y \
    -f lavfi -i 'sine=frequency=440:sample_rate=48000:duration=2' \
    -map_metadata -1 -metadata title='Unnormalized tone' -metadata artist='Fixture source' \
    "$@" "$out/tone.$extension"
}
generate mp3 -c:a libmp3lame -b:a 128k -id3v2_version 3 -write_id3v1 1
generate flac -c:a flac
generate ogg -c:a libvorbis -q:a 4
generate opus -c:a libopus -b:a 96k
generate wav -ac 2 -c:a pcm_s16le
