#!/bin/bash
# Photographs pages of the iPhone and Apple TV apps in simulators and prints the pictures into the log as base64
# ("@@name data"), one JPEG per page. macOS with Xcode and xcodegen only. "run.sh ios" or "run.sh tv" takes one of them.
set -uo pipefail
LOG=screens.log
OUT=/tmp/sf-shots
rm -rf "$OUT"; mkdir -p "$OUT/done"

# The remote's pages need a TV; the tour fills these in itself. Changed in this checkout only.
sed -i '' 's/^    private(set) var/    var/' Sources/Shared/Remote/RemotePhone.swift
# Lets the tour open Live TV with a filter chosen, and see what the player does.
sed -i '' 's/@State private var narrow = ChannelFilter()/@State private var narrow = ScreensTour.filter/' Sources/Shared/Features/LiveTV/LiveTVView.swift
sed -i '' 's/if model == nil { model = PlayerModel(request: request) }/if model == nil { model = PlayerModel(request: request); ScreensTour.player = model }/' Sources/Shared/Player/PlayerView.swift
echo '@MainActor enum ScreensTour { static var filter = ChannelFilter(); static weak var player: PlayerModel?
  nonisolated static let vo = ProcessInfo.processInfo.environment["SF_VO"] ?? "null" }' >> Sources/Shared/Dispatcharr/ChannelFilter.swift
# The simulator on an Intel Mac may have no graphics the player can draw with: channels play without a picture.
sed -i '' 's/("vo", "gpu-next")/("vo", ScreensTour.vo)/' Sources/Shared/Player/MPVPlayer.swift
# The test app isn't signed, and an unsigned app has no keychain: playlists would open without their password.
sed -i '' 's/^enum Keychain {/enum SignedKeychain {/' Sources/Shared/Core/Storage.swift
cat >> Sources/Shared/Core/Storage.swift <<'SWIFT'
enum Keychain {
    static func set(_ value: String?, for key: String) { UserDefaults.standard.set(value, forKey: "keychain." + key) }
    static func get(_ key: String) -> String? { UserDefaults.standard.string(forKey: "keychain." + key) }
}
SWIFT
cp scripts/screens/project.yml screens.yml
xcodegen generate --spec screens.yml || exit 1

# The newest simulator of a kind: simulator <runtime> <device> [name's end]
simulator() {
  xcrun simctl list devices available -j | python3 -c '
import json, sys
runtime, kind, end = sys.argv[1:4]
runtimes = json.load(sys.stdin)["devices"]
found = [d for name in sorted(runtimes) if runtime in name for d in runtimes[name] if kind in d["name"]]
best = [d for d in found if d["name"].endswith(end)]
print((best or found)[-1]["udid"] if found else "")' "$1" "$2" "${3:-}"
}

# A sync server of its own for the dashboard; the simulator shares this Mac's network.
(cd server && go build -o /tmp/sf-server .) || { echo "::error::The sync server didn't build"; exit 1; }
python3 scripts/screens/sample.py &
# An address of the internet, for documents only, that leads to this Mac: the apps save no others.
sudo ifconfig lo0 alias 203.0.113.5
# And this Mac by a name of the home network.
export TEST_RUNNER_SF_LOCAL="$(scutil --get LocalHostName).local"
STREAMFORGE_DATA=$(mktemp -d) STREAMFORGE_NAME=Home STREAMFORGE_NO_UPDATE_CHECK=1 /tmp/sf-server >/tmp/sf-server.log 2>&1 &
for _ in $(seq 20); do curl -fs http://127.0.0.1:8484/api/setup >/dev/null && break; sleep 1; done
curl -sS -i http://127.0.0.1:8484/api/setup || cat /tmp/sf-server.log
# At the address the apps know it by at home (HomeServer.swift); without the alias it is out of reach.
home() { sudo ifconfig lo0 "$1" 192.168.8.208; }

# tour <scheme> <simulator>: runs the pages on it, and photographs it when they ask. Then opens the app anew with
# the server out of reach.
tour() {
  local TESTS STATUS; [[ $1 == *TV ]] && TESTS=StreamForgeTVTests/ScreensTVTests/testAway || TESTS=StreamForgeTests/ScreensTests/testAway
  home alias
  pages "$1" "$2" test "-skip-testing:$TESTS" "-skip-testing:${TESTS%testAway}testPicture"; STATUS=$?
  home -alias
  pages "$1" "$2" test-without-building "-only-testing:$TESTS" || STATUS=1
  # With the picture, to see whether this simulator can; it doesn't count.
  TEST_RUNNER_SF_VO=gpu-next pages "$1" "$2" test-without-building "-only-testing:${TESTS%testAway}testPicture"
  crash
  return $STATUS
}

# Why the app ended, when it did.
crash() {
  local f
  for f in $(ls -t ~/Library/Logs/DiagnosticReports/StreamForge*.ips 2>/dev/null | head -2); do
    python3 - "$f" <<'PY'
import json, sys
head, body = open(sys.argv[1]).read().split("\n", 1)
b = json.loads(body)
print("CRASH", b.get("procName"), b.get("captureTime"), json.dumps(b.get("exception")), json.dumps(b.get("termination")), json.dumps(b.get("asi"))[:600])
images = b["usedImages"]
for t in b["threads"]:
    if t.get("triggered"):
        print("CRASH thread", t.get("name") or t.get("queue"))
        for x in t["frames"][:22]: print("CRASH  ", images[x["imageIndex"]].get("name"), x.get("symbol"), x.get("sourceFile", ""), x.get("sourceLine", ""))
PY
    mv "$f" "$f.seen"
  done
}

pages() {
  local ID=$2 STATUS CAMERA
  xcrun simctl bootstatus "$ID" -b
  ( while true; do
      for ask in "$OUT"/*.ask; do
        [[ -e "$ask" ]] || continue
        xcrun simctl io "$ID" screenshot --type=png "${ask%.ask}.png" >/dev/null 2>&1
        rm -f "$ask"
      done
      sleep 0.3
    done ) &
  CAMERA=$!
  xcodebuild "$3" "${@:4}" -project StreamForge.xcodeproj -scheme "$1" -destination "id=$ID" \
    -derivedDataPath build-screens -clonedSourcePackagesDirPath .build/spm \
    -skipPackagePluginValidation -skipMacroValidation \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
    SF_TMDB_KEY="${SF_TMDB_KEY:-}" SF_OMDB_KEY="${SF_OMDB_KEY:-}" > "$1-$3-$LOG" 2>&1
  STATUS=$?
  kill "$CAMERA"
  crash
  grep -E "error: |Executed [0-9]+ test|^SHOT |^LIVE |\*\* TEST|Test Case .*(passed|failed|crashed)" "$1-$3-$LOG" | sort -u | head -40
  [[ $STATUS -ne 0 ]] && tail -40 "$1-$3-$LOG"
  xcrun simctl shutdown "$ID"
  return $STATUS
}

# Prints the pictures taken since the last call.
pictures() {
  local png name width
  for png in "$OUT"/*.png; do
    [[ -e "$png" ]] || continue
    name=$(basename "$png" .png); width=780
    [[ "$name" == tv-* ]] && width=1280
    sips -s format jpeg -s formatOptions 82 --resampleWidth $width "$png" --out "$OUT/$name.jpg" >/dev/null
    base64 -i "$OUT/$name.jpg" | tr -d '\n' | fold -w 3000 | sed "s/^/@@$name /"
    echo; mv "$png" "$OUT/done/"
  done
}

STATUS=0
if [[ ${1:-ios} != tv ]]; then
  ID=$(simulator iOS iPhone Pro)
  if [[ -z "$ID" ]]; then echo "::error::No iPhone simulator on this runner"; exit 1; fi
  xcrun simctl bootstatus "$ID" -b
  xcrun simctl status_bar "$ID" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4
  tour StreamForge "$ID" || STATUS=1
  pictures
fi
if [[ ${1:-tv} != ios ]]; then
  ID=$(simulator tvOS "Apple TV")
  if [[ -z "$ID" ]]; then echo "::error::No Apple TV simulator on this runner"; exit 1; fi
  tour StreamForgeTV "$ID" || STATUS=1
  pictures
fi

exit $STATUS
