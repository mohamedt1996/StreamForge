#!/bin/bash
# Tears of Steel (CC BY, Blender Foundation): its surround sound under a made-up picture, and its subtitle shifted on purpose.
set -euo pipefail; mkdir -p /tmp/films; cd /tmp/films; R=${RATE:-4M}; A='subtitle-timing-test/1.0 (automated test)'
curl -sSfL --retry 3 -A "$A" -o s.flac https://media.xiph.org/mango/tearsofsteel-surround.flac
curl -sSfL --retry 3 -A "$A" -o right.srt https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt
curl -sSfL --retry 3 -A "$A" -o wrong.srt https://durian.blender.org/wp-content/content/subtitles/sintel_en.srt
ffprobe -v error -show_entries stream=channels,channel_layout,sample_rate:format=duration -of csv s.flac
ffmpeg -v error -y -f lavfi -i "testsrc2=s=1280x720:r=24000/1001" -i s.flac -t 720 -map 0:v -map 1:a -c:v libx264 -preset ultrafast -g 120 -b:v $R -minrate $R -maxrate $R -bufsize $R -x264-params nal-hrd=cbr -pix_fmt yuv420p -c:a ac3 -b:a 448k a.mkv
ffmpeg -v error -y -i a.mkv -c:v copy -c:a aac -ac 2 -b:a 160k -movflags +faststart b.mp4
ffmpeg -v error -y -i a.mkv -c copy c.ts
curl -sSfL --retry 3 -A "$A" -o st.flac https://media.xiph.org/mango/tearsofsteel-stereo.flac; python3 -m venv /tmp/nv; /tmp/nv/bin/pip -q install numpy; /tmp/nv/bin/python "$OLDPWD/scripts/subsync/offset.py" st.flac s.flac || echo "no offset"; rm st.flac
python3 - <<'P'
import re
s=open('right.srt',encoding='utf-8-sig',errors='replace').read()
def shift(f):
    def one(m): t=max(0,f(int(m[1])*3600+int(m[2])*60+int(m[3])+int(m[4])/1000)); return '%02d:%02d:%02d,%03d'%(t//3600,t//60%60,t%60,t*1000%1000)
    return re.sub(r'(\d+):(\d\d):(\d\d),(\d{3})',one,s)
open('late.srt','w').write(shift(lambda t:t+3.7)); open('pal.srt','w').write(shift(lambda t:t*24000/25025-2))
P
ls -la
