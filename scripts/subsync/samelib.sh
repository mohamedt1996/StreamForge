#!/bin/bash
# Is our libavformat.so a stand-in for the player library's own? Arguments: the library's .aar, the folder with ours.
set -euo pipefail
d=$(mktemp -d); unzip -qo "$1" -d "$d/aar"; bad=0
for abi in arm64-v8a armeabi-v7a x86_64; do
  o="$2/$abi/libavformat.so"; s="$d/aar/jni/$abi/libavformat.so"; [ -f "$o" ] && [ -f "$s" ] || continue
  for k in o s; do f=${!k}; readelf -W --dyn-syms "$f" | awk '$7=="UND"{print $8}' | sort -u > $d/$k.need; readelf -W --dyn-syms "$f" | awk '$7!="UND" && $5!="LOCAL" && NR>3{print $8}' | sort -u > $d/$k.have; readelf -d "$f" | grep -E 'NEEDED|SONAME' | sed 's/.*\[//;s/\]//' | sort > $d/$k.libs; done
  echo "== $abi: $(stat -c%s "$o") bytes, the library's $(stat -c%s "$s")"; diff $d/s.libs $d/o.libs && echo "   same libraries needed"
  echo "   no longer there: $(comm -23 $d/s.have $d/o.have | tr '\n' ' ')"; echo "   newly needed: $(comm -13 $d/s.need $d/o.need | tr '\n' ' ')"
  # what it takes from the other FFmpeg libraries has to be in them
  for l in avcodec avutil swresample; do readelf -W --dyn-syms "$d/aar/jni/$abi/lib$l.so" | awk '$7!="UND"{print $8}'; done | sort -u > $d/others
  m=$(grep -E '@(LIBAV|LIBSW)' $d/o.need | sed 's/@.*//' | sort -u | comm -23 - <(sed 's/@.*//' $d/others | sort -u)); echo "   missing in the others: $m"; [ -z "$m" ] || bad=1
  [ -z "$(comm -23 $d/s.have $d/o.have)" ] || bad=1
done
exit $bad
