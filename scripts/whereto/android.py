"""Opens real titles in the phone or TV app on a running emulator, with stand-ins for the services' apps. Tests only."""
import base64, glob, os, pathlib, re, subprocess, sys, time, urllib.parse
import xml.etree.ElementTree as ET
FLAVOR = sys.argv[1]
ROOT = pathlib.Path(__file__).resolve().parents[2]
PKG = "com.mohamedt.streamforge.debug"
OUT = pathlib.Path("/tmp/shots"); OUT.mkdir(exist_ok=True)
SDK = pathlib.Path(os.environ["ANDROID_HOME"]); TOOLS = sorted((SDK / "build-tools").iterdir())[-1]; JAR = sorted((SDK / "platforms").glob("android-3[4-6]"))[-1] / "android.jar"
bad = []
def adb(*a, check=False, **k): return subprocess.run(["adb", *a], capture_output=True, check=check, **k).stdout.decode(errors="replace")
def expect(ok, what):
    print("OK" if ok else "WRONG", what, flush=True)
    if not ok: bad.append(what)
def stub(pkg, hosts=(), tv=False):
    """An app that is only a name, an icon on the launcher and the addresses it takes."""
    d = pathlib.Path("/tmp/stub") / pkg; d.mkdir(parents=True, exist_ok=True)
    links = "".join(f'<intent-filter><action android:name="android.intent.action.VIEW"/><category android:name="android.intent.category.DEFAULT"/><category android:name="android.intent.category.BROWSABLE"/><data android:scheme="https" android:host="{h}"/></intent-filter>' for h in hosts)
    cat = "LEANBACK_LAUNCHER" if tv else "LAUNCHER"
    (d / "AndroidManifest.xml").write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{pkg}"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
<application android:hasCode="false" android:label="{pkg}"><activity android:name="android.app.Activity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.{cat}"/></intent-filter>{links}</activity></application></manifest>''')
    run = lambda *c: subprocess.run([str(x) for x in c], check=True)
    run(TOOLS / "aapt2", "link", "-o", d / "a.apk", "-I", JAR, "--manifest", d / "AndroidManifest.xml")
    run(TOOLS / "zipalign", "-f", "4", d / "a.apk", d / "b.apk")
    run(TOOLS / "apksigner", "sign", "--ks", KS, "--ks-pass", "pass:android", d / "b.apk")
    print("stub", pkg, adb("install", "-r", str(d / "b.apk")).strip())
KS = "/tmp/stub.jks"
if not os.path.exists(KS): subprocess.run(["keytool", "-genkeypair", "-keystore", KS, "-storepass", "android", "-keypass", "android", "-alias", "a", "-keyalg", "RSA", "-dname", "CN=a", "-validity", "99"], check=True)
def nodes():
    for _ in range(6):
        m = re.search(r"<\?xml.*</hierarchy>", adb("exec-out", "uiautomator", "dump", "/dev/tty"), re.S)
        if m: return list(ET.fromstring(m.group(0)).iter("node"))
        time.sleep(1)
    return []
def texts(): return [n.get("text") for n in nodes() if n.get("text")]
def find(label):
    for n in nodes():
        if n.get("text") == label: return n
def box(n): return list(map(int, re.findall(r"\d+", n.get("bounds"))))
def tap(label):
    n = find(label)
    if n is None: print("NOT FOUND", label, texts()); return False
    a = box(n); adb("shell", "input", "tap", str((a[0] + a[2]) // 2), str((a[1] + a[3]) // 2)); time.sleep(3); return True
def key(k, wait=0.9): adb("shell", "input", "keyevent", "KEYCODE_" + k); time.sleep(wait)
def focused():
    for n in nodes():
        if n.get("focused") == "true": return " | ".join(x.get("text") or x.get("content-desc") for x in n.iter("node") if x.get("text") or x.get("content-desc"))
    return ""
def go(direction, label, most=14):
    for _ in range(most):
        f = focused()
        if f.startswith(label): return True
        print("  on:", f); key(direction)
    print("NOT REACHED", label); return False
def shoot(name):
    (OUT / f"{FLAVOR}-{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout); print("SHOT", name, flush=True)
def title(kind, id, name, wait=9):
    q = urllib.parse.urlencode({"kind": kind, "id": id, "title": name}, quote_via=urllib.parse.quote)
    adb("shell", f"am start -W -n {PKG}/com.mohamedt.streamforge.MainActivity -a android.intent.action.VIEW -d 'streamforge://bench?{q}'"); time.sleep(wait)
def started():
    """What was asked of the system last, and what is in front now."""
    log = [l for l in adb("logcat", "-d", "-s", "ActivityTaskManager:I").splitlines() if "START u0" in l]
    return "\n          ".join(l.split("START u0", 1)[1] for l in log), adb("shell", "dumpsys activity activities | grep -m1 ResumedActivity").strip()
def open_and_check(press, want, what):
    adb("logcat", "-c"); press(); time.sleep(4); intent, front = started()
    print("   intent", intent, "\n   front", front); expect(want(intent, front), what)
def reveal():
    for _ in range(6):
        head = find("Where to watch")
        if head is not None and (FLAVOR == "tv" or box(head)[3] < 1700): return True # with its services above the bar below
        if FLAVOR == "mobile": adb("shell", "input", "swipe", "500", "1500", "500", "900", "400"); time.sleep(1.5)
        else: key("DPAD_DOWN", 1.5)
    print("no row", texts()); return False
def row(): return [t for t in texts()]

apk = sorted(glob.glob(str(ROOT / f"android/app/build/outputs/apk/{FLAVOR}/debug/*universal*.apk")))[0]
adb("root"); adb("wait-for-device")
print("IMAGE", adb("shell", "getprop ro.product.cpu.abilist; getprop ro.build.version.release; pm list features | grep leanback; settings get global auto_time_zone").split())
adb("shell", "setprop persist.sys.timezone Africa/Cairo; service call alarm 3 s16 Africa/Cairo")
adb("uninstall", PKG); print(adb("install", "-g", apk).strip())
if FLAVOR == "mobile": adb("shell", "wm size 1080x2280; wm density 420")
print("GLOBAL SEARCH taken by", adb("shell", "cmd package query-activities --brief -a android.search.action.GLOBAL_SEARCH").split())
for _ in range(3): # a new emulator updates Google's services at first, which ends apps that use them
    adb("shell", f"am start -W -n {PKG}/com.mohamedt.streamforge.MainActivity"); time.sleep(25)
    if PKG in adb("shell", "dumpsys activity activities | grep -m1 ResumedActivity"): break

try:
    KIRA = ("movie", 632702, "Kira & El Gin")
    for n, t in enumerate([KIRA, ("movie", 693134, "Dune: Part Two"), ("tv", 139471, "Family Matter"), ("tv", 84958, "Loki"), ("tv", 66732, "Stranger Things")]):
        title(*t, wait=14 if n == 0 else 9); ok = reveal(); shoot(f"{n}-{t[1]}"); found = texts(); print("PAGE", t[2], found)
        expect(ok, f"{t[2]}: row shown")
        if t[1] in (632702, 693134, 139471, 66732): expect(any("Egypt · data from JustWatch" in x for x in found), f"{t[2]}: Egypt, with JustWatch named")
        if t[1] == 84958: expect("JustWatch lists no service in Egypt" in found, "Loki: says that nothing is listed")
    if FLAVOR == "mobile":
        title(*KIRA); reveal()
        def again(): title(*KIRA); reveal()
        def end():
            y = str(box(find("Where to watch"))[3] + 160)
            for _ in range(3): adb("shell", "input", "swipe", "900", y, "150", y, "300"); time.sleep(0.7)
        open_and_check(lambda: tap("Netflix"), lambda i, f: "netflix.com" in i and PKG not in f, "Netflix not installed: its website opens")
        stub("com.netflix.mediaclient", ["www.netflix.com"]); stub("net.mbc.shahid"); stub("com.osn.go")
        again(); open_and_check(lambda: tap("Netflix"), lambda i, f: "com.netflix.mediaclient" in f and "netflix.com" in i, "Netflix installed: the app gets the search for the title")
        print(adb("shell", "dumpsys activity activities | grep -m3 'Intent {'"))
        again(); open_and_check(lambda: tap("Shahid VIP"), lambda i, f: "net.mbc.shahid" in f, "Shahid installed, takes no address: the app itself opens")
        again(); end(); shoot("6-end")
        open_and_check(lambda: tap("Links to the title"), lambda i, f: "themoviedb.org/movie/632702" in i, "Links to the title: TMDB's page")
        again(); end()
        tap("Change country"); shoot("7-country"); tap("Algeria"); time.sleep(1); shoot("8-algeria"); print(texts())
        expect(any("Algeria" in x for x in texts()), "another country: the row follows at once")
        adb("shell", f"cmd locale set-app-locales {PKG} --locales ar-EG"); time.sleep(2); title("tv", 139471, "موضوع عائلي", 14); reveal(); shoot("9-arabic"); print(texts())
        adb("shell", f"cmd locale set-app-locales {PKG} --locales en-US")
    else:
        title(*KIRA)
        def again(first="Netflix"):
            # The page comes back with the remote where it was: to the top, one row down, to its start.
            title(*KIRA); go("DPAD_UP", "Play", 6); key("DPAD_DOWN", 1.5); go("DPAD_LEFT", first)
        again(); shoot("5-focus")
        open_and_check(lambda: key("DPAD_CENTER", 3), lambda i, f: "market://details" in i, "Netflix not installed: its store page opens")
        shoot("6-not-installed")
        stub("com.netflix.ninja", tv=True); stub("net.mbc.shahidTV", tv=True)
        again(); open_and_check(lambda: key("DPAD_CENTER", 3), lambda i, f: "com.netflix.ninja" in f, "Netflix installed: the TV app opens")
        again(); go("DPAD_RIGHT", "Shahid VIP"); open_and_check(lambda: key("DPAD_CENTER", 3), lambda i, f: "net.mbc.shahidTV" in f, "Shahid installed: the TV app opens")
        again()
        if go("DPAD_RIGHT", "Search this TV", 8):
            open_and_check(lambda: key("DPAD_CENTER", 6), lambda i, f: "GLOBAL_SEARCH" in i and PKG not in f, "Search this TV: the TV's own search opens"); shoot("7-search"); print(texts())
        again(); go("DPAD_RIGHT", "Egypt", 9); key("DPAD_CENTER", 2); shoot("8-country"); print("focus", focused())
except Exception:
    import traceback; traceback.print_exc(file=sys.stdout); shoot("stopped"); bad.append("stopped")
print("BAD", bad)
for png in sorted(OUT.glob("*.png")):
    jpg = png.with_suffix(".jpg"); subprocess.run(["convert", str(png), "-resize", "1280x1280>", "-quality", "80", str(jpg)], check=True)
    data = base64.b64encode(jpg.read_bytes()).decode()
    for i in range(0, len(data), 3000): print(f"@@{png.stem} {data[i:i + 3000]}")
sys.exit(bool(bad))
