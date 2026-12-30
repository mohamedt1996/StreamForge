#!/bin/bash
# Scratch: small copies of the Live TV page in simulators, one picture per variant.
set -uo pipefail
mkdir -p /tmp/mini; cd "$(dirname "$0")"
pick() { xcrun simctl list devices available -j | python3 -c '
import json, sys
r = json.load(sys.stdin)["devices"]
f = [d for n in sorted(r) if sys.argv[1] in n for d in r[n] if sys.argv[2] in d["name"]]
b = [d for d in f if d["name"].endswith(sys.argv[3])]
print((b or f)[-1]["udid"])' "$@"; }
one() { # sdk platform runtime device end variants
  local app=/tmp/mini/$1.app id; mkdir -p "$app"
  xcrun -sdk "$1" swiftc -parse-as-library -O -target "$(uname -m)-apple-$2-simulator" main.swift -o "$app/Mini" || return 1
  cat > "$app/Info.plist" <<P
<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>CFBundleIdentifier</key><string>test.mini</string><key>CFBundleExecutable</key><string>Mini</string>
<key>CFBundleName</key><string>Mini</string><key>CFBundlePackageType</key><string>APPL</string><key>CFBundleVersion</key><string>1</string><key>CFBundleShortVersionString</key><string>1</string>
<key>UILaunchScreen</key><dict/><key>MinimumOSVersion</key><string>17.0</string><key>UIDeviceFamily</key><array><integer>$7</integer></array></dict></plist>
P
  id=$(pick "$3" "$4" "$5"); xcrun simctl bootstatus "$id" -b >/dev/null; xcrun simctl install "$id" "$app"
  for v in $6; do
    xcrun simctl terminate "$id" test.mini 2>/dev/null; SIMCTL_CHILD_V=$v xcrun simctl launch "$id" test.mini; sleep 9
    xcrun simctl io "$id" screenshot --type=png /tmp/mini/$1-$v.png >/dev/null 2>&1
    echo "== $1 $v"; cat /tmp/mini/v$v.txt; rm -f /tmp/mini/v$v.txt; echo
    w=500; [[ $1 == app* ]] && w=1280
    sips -s format jpeg --resampleWidth $w /tmp/mini/$1-$v.png --out /tmp/mini/x.jpg >/dev/null
    base64 -i /tmp/mini/x.jpg | tr -d '\n' | fold -w 3000 | sed "s/^/@@$1-$v /"; echo
  done
  xcrun simctl shutdown "$id"
}
one iphonesimulator ios17.0 iOS iPhone Pro "0 1 2 3 4 5" 1
one appletvsimulator tvos17.0 tvOS "Apple TV" "" "0" 3
