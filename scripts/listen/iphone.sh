#!/bin/bash
# The iPhone app in a simulator and the TV app (given APK) in an emulator, both on this Mac.
set -uo pipefail
# macOS has none.
timeout() { perl -e 'alarm shift; exec @ARGV or die "$ARGV[0]: $!"' "$@"; }
APK=${1:-}; D=/tmp/sf-listen; mkdir -p $D /tmp/listen; export PATH="$ANDROID_HOME/platform-tools:$PATH"; PKG=com.mohamedt.streamforge.debug
# An unsigned app has no keychain.
sed -i '' 's/^enum Keychain {/enum SignedKeychain {/' Sources/Shared/Core/Storage.swift
cat >> Sources/Shared/Core/Storage.swift <<'SWIFT'
enum Keychain {
    static func set(_ value: String?, for key: String) { UserDefaults.standard.set(value, forKey: "keychain." + key) }
    static func get(_ key: String) -> String? { UserDefaults.standard.string(forKey: "keychain." + key) }
}
SWIFT
cp scripts/listen/project.yml listen.yml; xcodegen generate --spec listen.yml >/dev/null || exit 1
ID=$(xcrun simctl list devices available -j | python3 -c 'import json,sys
r=json.load(sys.stdin)["devices"]; print([d["udid"] for n in sorted(r) if "iOS" in n for d in r[n] if "iPhone" in d["name"] and d["name"].endswith("Pro")][-1])')
ARGS=(-project StreamForge.xcodeproj -scheme StreamForge -destination "id=$ID" -derivedDataPath build-listen -clonedSourcePackagesDirPath .build/spm -skipPackagePluginValidation -skipMacroValidation CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="")
xcodebuild build-for-testing "${ARGS[@]}" > build.log 2>&1 || { grep -E "error:" build.log | sort -u | head -40; tail -5 build.log; exit 1; }
echo "== built"; grep -E "Listen/.*warning:" build.log | sort -u | head -20
xcodebuild test-without-building "${ARGS[@]}" -skip-testing:StreamForgeTests/ListenBench 2>&1 | grep -E "error:|Executed|failed" | sort -u | head -20
sudo ifconfig lo0 alias 10.0.2.2
nohup python3 scripts/listen/site.py /tmp/films 8090 >/tmp/site.log 2>&1 &
( cd scripts/listen; while true; do for a in $D/*.ask; do [ -e "$a" ] || continue; n=$(basename $a .ask)
    case $n in
      allow) [ -z "$APK" ] || python3 -c 'import sys; sys.argv=["tv.py",".","."]; import tv; tv.time.sleep(1); tv.tap("Allow")';;
      shot-*) xcrun simctl io $ID screenshot /tmp/listen/$n.png >/dev/null 2>&1; [ -z "$APK" ] || adb exec-out screencap -p > /tmp/listen/$n-tv.png;;
      away) xcrun simctl launch $ID com.apple.Preferences >/dev/null;;
      back) xcrun simctl launch $ID com.mohamedt.streamforge >/dev/null;;
      record-french-start) [ -z "${ROOM:-}" ] || { nohup python3 record.py "$ROOM" /tmp/listen/room.wav > /tmp/room.log 2>&1 & echo $! > /tmp/room.pid; sleep 1; };;
      record-stop) [ ! -e /tmp/room.pid ] || { kill -INT "$(cat /tmp/room.pid)"; sleep 1; cat /tmp/room.log; };;
    esac; rm -f $a; done; sleep 0.2; done ) &
HELP=$!

# listen <name>: the test, and what was heard meanwhile.
listen() {
  # When nothing was said for a while: where does it hang?
  ( sleep 60; n=0; while sleep 10; do m=$(grep -c "LISTEN " $1.log); [ "$m" = "$n" ] && q=$((${q:-0}+1)) || q=0; n=$m; [ "$q" = 5 ] && { uptime; sample StreamForge 2 -file /tmp/hang.txt >/dev/null 2>&1; echo "HANG after:"; grep "LISTEN " $1.log | tail -1 | cut -c1-200; grep -A45 "Thread_.*main-thread" /tmp/hang.txt | cut -c1-170 | head -45; }; done ) & local W=$!
  timeout 900 xcodebuild test-without-building "${ARGS[@]}" -only-testing:StreamForgeTests/ListenBench > $1.log 2>&1; local S=$?
  kill $W; python3 scripts/listen/crash.py
  echo "== $1"; grep -E "LISTEN |error:|Executed|crash" $1.log | sed 's/.*LISTEN /  /' | awk '!x[$0]++' | cut -c1-600 | head -90
  grep -q "LISTEN " $1.log || tail -25 $1.log | cut -c1-400
  [ ! -s /tmp/listen/room.wav ] || { python3 scripts/listen/room.py /tmp/listen/room.wav /tmp/films/n1.wav /tmp/films/n2.wav; mv /tmp/listen/room.wav /tmp/listen/$1.wav; }
  for f in /tmp/listen/shot-*.png; do [ ! -e "$f" ] || mv "$f" "${f/shot-/$1-}"; done
  return $S
}
S=0
if [ -z "$APK" ]; then
  nohup python3 scripts/listen/faketv.py /tmp/films http://10.0.2.2:8090 > /tmp/faketv.log 2>&1 &
  sleep 3; cat /tmp/faketv.log; listen exact || S=1; cat /tmp/faketv.log | tail -40
else
  timeout 400 bash -c 'until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d "\r")" = 1 ]; do sleep 2; done' || { echo "no emulator"; tail -20 /tmp/emulator.log; exit 1; }
  adb install -r -g "$APK"; adb shell wm size 1920x1080; adb shell wm density 320; adb shell settings put system user_rotation 1
  adb shell monkey -p $PKG -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null; adb forward tcp:47180 tcp:47180; sleep 15
  listen apps || S=1; adb logcat -d | grep -E "AndroidRuntime|FATAL" | head
fi
kill $HELP; exit $S
