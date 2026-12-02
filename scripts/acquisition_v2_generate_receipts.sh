#!/usr/bin/env bash
set -euo pipefail
# Generate only deterministic synthetic tones. No source music or credentials.
out=app/src/androidTest/assets/v2-receipts
mkdir -p "$out"
make_fixture() {
  local name="$1" rate="$2"
  shift 2
  ffmpeg -nostdin -hide_banner -loglevel error -y \
    -f lavfi -i 'sine=frequency=440:sample_rate=44100:duration=20' \
    -map_metadata -1 -c:a libmp3lame -b:a "$rate" -id3v2_version 3 \
    "$@" "$out/$name.mp3"
}
make_fixture correct 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album'
make_fixture wrong-artist 320k -metadata 'title=Fixture Song' -metadata 'artist=Other Artist' -metadata 'album=Fixture Album'
make_fixture remix 320k -metadata 'title=Fixture Song (Remix)' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album'
# Equal title/artist/album/duration but different embedded slots.
make_fixture position-correct 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1/3' -metadata 'disc=1/2'
make_fixture position-wrong 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=2/3' -metadata 'disc=1/2'
make_fixture disc-wrong 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1/3' -metadata 'disc=2/2'
# Correct positions but contradictory declared totals.
make_fixture track-total-wrong 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1/15' -metadata 'disc=1/2'
make_fixture disc-total-wrong 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1/3' -metadata 'disc=1/3'
make_fixture position-no-total 320k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1' -metadata 'disc=1'
make_fixture untagged 320k
make_fixture low-quality 128k -metadata 'title=Fixture Song' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album'
make_fixture alias-correct 320k -metadata 'title=VERY NICE' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1/4'
make_fixture alias-live 320k -metadata 'title=VERY NICE (Live)' -metadata 'artist=Fixture Artist' -metadata 'album=Fixture Album' -metadata 'track=1/4'
for file in "$out"/*.mp3; do
  test -s "$file"
done
