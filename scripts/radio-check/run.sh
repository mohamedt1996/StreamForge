#!/bin/bash
# Photographs pages of the iPhone and Apple TV apps in simulators and prints the pictures into the log as base64
# ("@@name data"), one JPEG per page. macOS with Xcode and xcodegen only.
set -uo pipefail
LOG=screens.log
OUT=/tmp/sf-shots
rm -rf "$OUT"; mkdir -p "$OUT/done"

# The remote's pages need a TV; the tour fills these in itself. Changed in this checkout only.
sed -i '' 's/^    private(set) var/    var/' Sources/Shared/Remote/RemotePhone.swift
# Lets the tour open Live TV with a filter chosen, and see what the player does.
sed -i '' 's/@State private var narrow = ChannelFilter()/@State private var narrow = ScreensTour.filter/' Sources/Shared/Features/LiveTV/LiveTVView.swift
sed -i '' 's/if model == nil { model = PlayerModel(request: request) }/if model == nil { model = PlayerModel(request: request); ScreensTour.player = model }/' Sources/Shared/Player/PlayerView.swift
echo '@MainActor enum ScreensTour { static var filter = ChannelFilter(); static weak var player: PlayerModel? }' >> Sources/Shared/Dispatcharr/ChannelFilter.swift
# The test app isn't signed, and an unsigned app has no keychain: playlists would open without their password.
sed -i '' 's/^enum Keychain {/enum SignedKeychain {/' Sources/Shared/Core/Storage.swift
cat >> Sources/Shared/Core/Storage.swift <<'SWIFT'
enum Keychain {
    static func set(_ value: String?, for key: String) { UserDefaults.standard.set(value, forKey: "keychain." + key) }
    static func get(_ key: String) -> String? { UserDefaults.standard.string(forKey: "keychain." + key) }
}
SWIFT
cp scripts/radio-check/project.yml screens.yml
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

ffmpeg -version >/dev/null 2>&1 || brew install ffmpeg >/dev/null 2>&1
ffmpeg -loglevel error -f lavfi -i "sine=440:d=30" -b:a 128k /tmp/tone.mp3 || exit 1
python3 scripts/radio-check/icy.py /tmp/tone.mp3 > /tmp/icy.log 2>&1 &
tour() { pages "$1" "$2" test; }

pages() {
  local ID=$2 STATUS CAMERA
  xcrun simctl bootstatus "$ID" -b
  ( while true; do
      for ask in "$OUT"/*.ask; do
        [[ -e "$ask" ]] || continue
        xcrun simctl io "$ID" screenshot --type=png "${ask%.ask}.png" >/dev/null 2>&1
        rm -f "$ask"
      done
      # To the background, and back.
      if [[ -e "$OUT/away" ]]; then rm -f "$OUT/away"; xcrun simctl launch "$ID" com.apple.Preferences; sleep 3; xcrun simctl io "$ID" screenshot --type=png "$OUT/away-settings.png"; fi
      if [[ -e "$OUT/back" ]]; then rm -f "$OUT/back"; xcrun simctl launch "$ID" com.mohamedt.streamforge; fi
      sleep 0.3
    done ) &
  CAMERA=$!
  xcodebuild "$3" "$4" -project StreamForge.xcodeproj -scheme "$1" -destination "id=$ID" \
    -derivedDataPath build-screens -clonedSourcePackagesDirPath .build/spm \
    -skipPackagePluginValidation -skipMacroValidation \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
    SF_TMDB_KEY="${SF_TMDB_KEY:-}" SF_OMDB_KEY="${SF_OMDB_KEY:-}" > "$1-$3-$LOG" 2>&1
  STATUS=$?
  kill "$CAMERA"
  grep -E "error: |Executed [0-9]+ test|^SHOT |^LIVE |^RADIO |^SAMPLE |^SIRI |\*\* TEST" "$1-$3-$LOG" | head -140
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
ID=$(simulator iOS iPhone Pro)
if [[ -z "$ID" ]]; then echo "::error::No iPhone simulator on this runner"; exit 1; fi
xcrun simctl bootstatus "$ID" -b
xcrun simctl status_bar "$ID" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4
tour StreamForge "$ID" || STATUS=1
pictures
ID=$(simulator tvOS "Apple TV")
if [[ -z "$ID" ]]; then echo "::error::No Apple TV simulator on this runner"; exit 1; fi
tour StreamForgeTV "$ID" || STATUS=1
pictures

exit $STATUS
