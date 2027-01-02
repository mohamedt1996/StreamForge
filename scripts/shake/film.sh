#!/bin/bash
# film.sh <folder>: real film sound (Tears of Steel, Big Buck Bunny; CC BY Blender Foundation) under a made-up picture.
set -e; cd "$1"
curl -sSLf --retry 3 -o tos.flac https://media.xiph.org/tearsofsteel/tearsofsteel-surround.flac &
curl -sSLf --retry 3 -o bbb.flac https://media.xiph.org/BBB/BigBuckBunny-surround.flac & wait
V=(-c:v libx264 -preset veryfast -b:v 400k -g 24 -pix_fmt yuv420p)
ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=12" -ss 405 -t 150 -i tos.flac -shortest "${V[@]}" -c:a ac3 -b:a 448k film.mkv
ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=12" -ss 440 -t 60 -i tos.flac -shortest "${V[@]}" -ac 2 -ar 44100 -c:a aac -b:a 160k -movflags +faststart film.mp4
ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=12" -t 300 -i tos.flac -shortest "${V[@]}" -c:a ac3 -b:a 448k ep1.mkv
curl -sSLf --retry 3 -A 'subtitle-timing-test/1.0 (automated test)' -o right.srt https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt
python3 - <<'P'
import re, os, json
s = open('right.srt', encoding='utf-8-sig', errors='replace').read()
def one(m): t = int(m[1]) * 3600 + int(m[2]) * 60 + int(m[3]) + int(m[4]) / 1000 + 3.7; return '%02d:%02d:%02d,%03d' % (t // 3600, t // 60 % 60, t % 60, t * 1000 % 1000)
open('late.srt', 'w').write(re.sub(r'(\d+):(\d\d):(\d\d),(\d{3})', one, s))
os.makedirs('addon/stream/series', exist_ok=True)
json.dump({"id": "bench", "version": "1", "name": "Bench", "description": "", "types": ["series"], "catalogs": [], "resources": [{"name": "stream", "types": ["series"], "idPrefixes": ["tt"]}]}, open('addon/manifest.json', 'w'))
for i, f in ((1, "ep1.mkv"), (2, "film.mkv")):
    json.dump({"streams": [{"name": "Bench", "title": "web 1080p", "url": "http://10.0.2.2:8090/" + f, "behaviorHints": {"bingeGroup": "web"}}]}, open('addon/stream/series/tt900:1:%d.json' % i, 'w'))
P
# For a television whose picture can't be drawn here.
[ -z "${SOUNDONLY:-}" ] || for f in film.mkv film.mp4 ep1.mkv; do ffmpeg -v error -y -i $f -vn -c copy x.$f; mv x.$f $f; done
ls -la film.*; for f in film.*; do ffprobe -v error -show_entries stream=codec_name,channels,sample_rate,duration -of compact "$f"; done; touch done
