#!/bin/bash
# The iPhone app in a simulator: unit tests and ShakeBench with pictures.
set -uo pipefail
D=/tmp/sf-shake; mkdir -p $D /tmp/shots
# An unsigned app has no keychain.
sed -i '' 's/^enum Keychain {/enum SignedKeychain {/' Sources/Shared/Core/Storage.swift
cat >> Sources/Shared/Core/Storage.swift <<'SWIFT'
enum Keychain {
    static func set(_ value: String?, for key: String) { UserDefaults.standard.set(value, forKey: "keychain." + key) }
    static func get(_ key: String) -> String? { UserDefaults.standard.string(forKey: "keychain." + key) }
}
SWIFT
for v in connected state stateAt clock; do sed -i '' "s/private(set) var $v\([: ]\)/var $v\1/" Sources/Shared/Remote/RemotePhone.swift; done
python3 - <<'P'
p='Sources/Shared/Remote/FilmShaker.swift'; s=open(p).read()
s=s.replace("static let isPossible = CHHapticEngine.capabilitiesForHardware().supportsHaptics","static let isPossible = true\n    static var noted: [(FilmShake, Double)] = []",1)
s=s.replace("    private func play(_ shake: FilmShake, in wait: Double, rate: Double) {\n","    private func play(_ shake: FilmShake, in wait: Double, rate: Double) {\n        Self.noted.append((shake, FilmClock.now + wait))\n",1)
assert "noted.append" in s and "= true\n    static var" in s; open(p,'w').write(s)
p='scripts/shake/project.yml'; s=open(p).read(); a=s.index("    sources:REPLACE:"); s=s[:a]+"    sources:REPLACE:\n      - path: scripts/shake/ShakeBench.swift\n      - path: Tests/FilmShakeTests.swift\n      - path: Tests/FilmClockTests.swift\n      - path: Tests/RemoteTests.swift\n"; open("shake.yml",'w').write(s)
P
xcodegen generate --spec shake.yml >/dev/null || exit 1
ID=$(xcrun simctl list devices available -j | python3 -c 'import json,sys
r=json.load(sys.stdin)["devices"]; print([d["udid"] for n in sorted(r) if "iOS" in n for d in r[n] if "iPhone" in d["name"] and d["name"].endswith("Pro")][-1])')
ARGS=(-project StreamForge.xcodeproj -scheme StreamForge -destination "id=$ID" -derivedDataPath build-shake -clonedSourcePackagesDirPath .build/spm -skipPackagePluginValidation -skipMacroValidation CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="")
xcodebuild build-for-testing "${ARGS[@]}" > build.log 2>&1 || { grep -E "error:" build.log | sort -u | head -40; tail -5 build.log; exit 1; }
echo "== built"; grep -E "(FilmShake|FilmCurtain|RemoteViews|RemotePhone).*warning:" build.log | sort -u | head -20
( while true; do for a in $D/*.ask; do [ -e "$a" ] || continue; n=$(basename $a .ask); xcrun simctl io $ID screenshot /tmp/shots/$n.png >/dev/null 2>&1; rm -f $a; done; sleep 0.2; done ) & HELP=$!
perl -e 'alarm shift; exec @ARGV' 900 xcodebuild test-without-building "${ARGS[@]}" > run.log 2>&1; S=$?
kill $HELP; grep -E "SHAKE |error:|Executed|crash" run.log | awk '!x[$0]++' | head -60
for f in /tmp/shots/*.png; do sips -Z 900 -s format jpeg -s formatOptions 50 $f --out ${f%.png}.jpg >/dev/null && echo "@@$(basename ${f%.png}) 0" && base64 -b 4000 -i ${f%.png}.jpg | sed 's/^/@/' && echo "@@end"; done
exit $S
