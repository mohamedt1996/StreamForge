#!/bin/bash
# Photographs "Where to watch" in the iPhone or Apple TV app. Tests only, never merged. apple.sh ios|tvos
set -uo pipefail
OUT=/tmp/sf-shots; rm -rf "$OUT"; mkdir -p "$OUT"
cp scripts/whereto/project.yml screens.yml
xcodegen generate --spec screens.yml || exit 1
simulator() {
  xcrun simctl list devices available -j | python3 -c '
import json, sys
runtime, kind, end = sys.argv[1:4]
runtimes = json.load(sys.stdin)["devices"]
found = [d for name in sorted(runtimes) if runtime in name for d in runtimes[name] if kind in d["name"]]
best = [d for d in found if d["name"].endswith(end)]
print((best or found)[-1]["udid"] if found else "")' "$1" "$2" "${3:-}"
}
run() { # scheme, tests, simulator, action, more
  local S=$1 T=$2 ID=$3 A=$4; shift 4
  ( while true; do for ask in "$OUT"/*.ask; do [[ -e "$ask" ]] || continue
      xcrun simctl io "$ID" screenshot --type=png "${ask%.ask}.png" >/dev/null 2>&1; rm -f "$ask"; done; sleep 0.3; done ) & local CAM=$!
  xcodebuild "$A" -project StreamForge.xcodeproj -scheme "$S" -destination "id=$ID" -derivedDataPath build-screens -clonedSourcePackagesDirPath .build/spm \
    -skipPackagePluginValidation -skipMacroValidation CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
    SF_TMDB_KEY="${SF_TMDB_KEY:-}" SF_OMDB_KEY="${SF_OMDB_KEY:-}" "-only-testing:$T/WhereToCase" "$@" > "$S.log" 2>&1
  local STATUS=$?; kill $CAM
  grep -E "error: |Executed [0-9]+ test|^SHOT |^LIVE |\*\* TEST" "$S.log" | awk '!x[$0]++' | head -80
  [[ $STATUS -ne 0 ]] && tail -40 "$S.log"
  return $STATUS
}
STATUS=0
if [[ $1 == ios ]]; then
  ID=$(simulator iOS iPhone Pro); xcrun simctl bootstatus "$ID" -b
  run StreamForge StreamForgeTests "$ID" test || STATUS=1
  run StreamForge StreamForgeTests "$ID" test-without-building -testLanguage ar -testRegion EG || STATUS=1
else
  ID=$(simulator tvOS "Apple TV"); xcrun simctl bootstatus "$ID" -b
  run StreamForgeTV StreamForgeTVTests "$ID" test || STATUS=1
fi
for png in "$OUT"/*.png; do
  [[ -e "$png" ]] || continue
  name=$(basename "$png" .png); width=620; [[ $1 == tvos ]] && width=1280
  sips -s format jpeg -s formatOptions 80 --resampleWidth $width "$png" --out "$OUT/$name.jpg" >/dev/null
  base64 -i "$OUT/$name.jpg" | tr -d '\n' | fold -w 3000 | sed "s/^/@@$name /"; echo
done
exit $STATUS
