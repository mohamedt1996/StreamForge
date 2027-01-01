#!/bin/bash
# Two episodes as one pack, and another one by itself: small pictures at 4 Mbit/s.
set -eu
mkdir -p "$1/pack"
clip() { ffmpeg -v error -y -f lavfi -i "testsrc2=s=640x360:r=24:d=$3" -f lavfi -i "sine=f=$2:d=$3" -c:v libx264 -preset ultrafast -pix_fmt yuv420p -b:v 4M -minrate 4M -maxrate 4M -bufsize 4M -nal-hrd cbr -g 48 -c:a aac "$1"; }
clip "$1/pack/Show.S01E01.mkv" 300 45 & clip "$1/pack/Show.S01E02.mkv" 500 60 & clip "$1/Show.S01E03.mkv" 700 60 & wait
ls -la "$1" "$1/pack"
