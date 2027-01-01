#!/bin/bash
# film.sh <folder>: real film sound (Tears of Steel, Big Buck Bunny; CC BY Blender Foundation) under a made-up picture.
set -e; cd "$1"
curl -sSLf --retry 3 -o tos.flac https://media.xiph.org/tearsofsteel/tearsofsteel-surround.flac &
curl -sSLf --retry 3 -o bbb.flac https://media.xiph.org/BBB/BigBuckBunny-surround.flac & wait
V=(-c:v libx264 -preset veryfast -b:v 400k -g 24 -pix_fmt yuv420p)
ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=12" -ss 405 -t 150 -i tos.flac -shortest "${V[@]}" -c:a ac3 -b:a 448k film.mkv
ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=12" -ss 440 -t 60 -i tos.flac -shortest "${V[@]}" -ac 2 -ar 44100 -c:a aac -b:a 160k -movflags +faststart film.mp4
# For a television whose picture can't be drawn here.
[ -z "${SOUNDONLY:-}" ] || for f in film.mkv film.mp4; do ffmpeg -v error -y -i $f -vn -c copy x.$f; mv x.$f $f; done
ls -la film.*; for f in film.*; do ffprobe -v error -show_entries stream=codec_name,channels,sample_rate,duration -of compact "$f"; done; touch done
