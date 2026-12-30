#!/bin/bash
# Photographs the iPhone app's pages in a simulator and prints the pictures into the log as base64
# ("@@name data"), one JPEG per page. macOS with Xcode and xcodegen only.
set -uo pipefail
LOG=screens.log
OUT=/tmp/sf-shots
rm -rf "$OUT"; mkdir -p "$OUT"

# The remote's pages need a TV; the tour fills these in itself. Changed in this checkout only.
sed -i '' 's/^    private(set) var/    var/' Sources/Shared/Remote/RemotePhone.swift
# Lets the tour open Live TV with a filter chosen.
sed -i '' 's/@State private var narrow = ChannelFilter()/@State private var narrow = ScreensTour.filter/' Sources/Shared/Features/LiveTV/LiveTVView.swift
echo '@MainActor enum ScreensTour { static var filter = ChannelFilter() }' >> Sources/Shared/Dispatcharr/ChannelFilter.swift
cp scripts/screens/project.yml screens.yml
xcodegen generate --spec screens.yml || exit 1

ID=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
runtimes = json.load(sys.stdin)["devices"]
phones = [d for name in sorted(runtimes) if "iOS" in name for d in runtimes[name] if "iPhone" in d["name"]]
pro = [d for d in phones if d["name"].endswith("Pro")]
print((pro or phones)[-1]["udid"] if phones else "")')
if [[ -z "$ID" ]]; then echo "::error::No iPhone simulator on this runner"; exit 1; fi
xcrun simctl bootstatus "$ID" -b
xcrun simctl status_bar "$ID" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4

( while true; do
    for ask in "$OUT"/*.ask; do
      [[ -e "$ask" ]] || continue
      xcrun simctl io "$ID" screenshot --type=png "${ask%.ask}.png" >/dev/null 2>&1
      rm -f "$ask"
    done
    sleep 0.3
  done ) &
CAMERA=$!

# A sync server of its own for the dashboard; the simulator shares this Mac's network.
(cd server && go build -o /tmp/sf-server .) || { echo "::error::The sync server didn't build"; kill "$CAMERA"; exit 1; }
python3 scripts/screens/sample.py &
STREAMFORGE_DATA=$(mktemp -d) STREAMFORGE_NAME=Home STREAMFORGE_NO_UPDATE_CHECK=1 /tmp/sf-server >/tmp/sf-server.log 2>&1 &
for _ in $(seq 20); do curl -fs http://127.0.0.1:8484/api/setup >/dev/null && break; sleep 1; done
curl -sS -i http://127.0.0.1:8484/api/setup || cat /tmp/sf-server.log

xcodebuild test -project StreamForge.xcodeproj -scheme StreamForge -destination "id=$ID" \
  -derivedDataPath build-screens -clonedSourcePackagesDirPath .build/spm \
  -skipPackagePluginValidation -skipMacroValidation \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
  SF_TMDB_KEY="${SF_TMDB_KEY:-}" SF_OMDB_KEY="${SF_OMDB_KEY:-}" > "$LOG" 2>&1
STATUS=$?
kill "$CAMERA"

grep -E "error: |Executed [0-9]+ test|^SHOT |\*\* TEST" "$LOG" | sort -u | head -40
[[ $STATUS -ne 0 ]] && tail -40 "$LOG"
for png in "$OUT"/*.png; do
  [[ -e "$png" ]] || continue
  name=$(basename "$png" .png)
  sips -s format jpeg -s formatOptions 82 --resampleWidth 780 "$png" --out "$OUT/$name.jpg" >/dev/null
  base64 -i "$OUT/$name.jpg" | tr -d '\n' | fold -w 3000 | sed "s/^/@@$name /"
  echo
done
exit $STATUS
