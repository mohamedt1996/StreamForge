#!/bin/bash
# film.sh <folder>: a made-up film of five minutes with three soundtracks of their own noise, and subtitles.
set -e; cd "$1"; N=300
python3 - <<'P'
def t(s): return "%02d:%02d:%02d,000"%(s//3600,s//60%60,s%60)
for lang,f in (("en","This is line number {}."),("ar","هذا هو السطر رقم {}.")):
    open(lang+".srt","w",encoding="utf-8").write("".join("%d\n%s --> %s\n%s\n\n"%(i+1,t(s),t(s+2),f.format(i+1)) for i,s in enumerate(range(3,300,4))))
P
# Noise that comes and goes, different in each language, so that recordings can be told apart.
for i in 1 2 3; do ffmpeg -v error -y -f lavfi -i "anoisesrc=r=48000:c=white:a=0.6:s=$((i*1111)):d=$N,highpass=300,lowpass=4000,tremolo=f=$((i+1)):d=0.9,aformat=channel_layouts=mono" n$i.wav; done
ffmpeg -v error -y -f lavfi -i "testsrc2=s=640x360:r=25:d=$N" -i n1.wav -i n2.wav -i n3.wav -i en.srt -i ar.srt \
 -map 0 -map 1 -map 2 -map 3 -map 4 -map 5 -c:v libx264 -preset veryfast -b:v 2500k -g 50 -c:a:0 aac -c:a:1 ac3 -c:a:2 libopus -ac 2 -b:a 160k -c:s srt \
 -metadata:s:a:0 language=eng -metadata:s:a:1 language=fre -metadata:s:a:2 language=ara -metadata:s:s:0 language=eng -metadata:s:s:1 language=ara film.mkv
ffmpeg -v error -y -i film.mkv -map 0 -c copy -c:a:2 aac -c:s mov_text -movflags +faststart film.mp4
ffmpeg -v error -y -i film.mkv -map 0:v -map 0:a:0 -map 0:a:1 -c copy film.ts
for f in film.mkv film.mp4; do for i in 1 2 3; do ffmpeg -v error -y -i $f -map 0:a:$((i-1)) -c copy -cluster_time_limit 1000 -f matroska $f.$i.mka; done; done
mkdir -p hls; ffmpeg -v error -y -i film.mp4 -map 0:v -map 0:a:0 -map 0:a:2 -c copy -f hls -hls_time 6 -hls_playlist_type vod \
 -var_stream_map "a:0,agroup:s,language:eng,default:yes a:1,agroup:s,language:ara v:0,agroup:s" -master_pl_name master.m3u8 -hls_segment_filename "hls/%v_%03d.ts" hls/%v.m3u8
mv master.m3u8 hls/ 2>/dev/null || true; ls -la . hls | head -30; cat hls/master.m3u8
