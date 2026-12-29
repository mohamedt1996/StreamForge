#!/bin/bash
# Runs the unit tests on an Apple TV simulator. (The iOS app can't run in one: its torrent engine is
# built for devices only. The tested code is shared by both apps.)
set -uo pipefail
LOG=xctest-tvos.log
ID=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
runtimes = json.load(sys.stdin)["devices"]
tv = [d["udid"] for name in sorted(runtimes) if "tvOS" in name for d in runtimes[name]]
print(tv[-1] if tv else "")')
if [[ -z "$ID" ]]; then echo "::error::No Apple TV simulator on this runner"; exit 1; fi
xcodebuild test -project StreamForge.xcodeproj -scheme StreamForgeTV -destination "id=$ID" \
  -derivedDataPath build-tests -clonedSourcePackagesDirPath .build/spm \
  -skipPackagePluginValidation -skipMacroValidation \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" > "$LOG" 2>&1
STATUS=$?
grep -E "error: |Executed [0-9]+ test|\*\* TEST" "$LOG" | sort -u | head -40 | while IFS= read -r l; do
  if [[ $STATUS -ne 0 ]]; then echo "::error::${l:0:900}"; else echo "$l"; fi
done
[[ $STATUS -ne 0 ]] && tail -30 "$LOG"
exit $STATUS
