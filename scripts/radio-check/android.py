#!/usr/bin/env python3
"""Plays radio in the real Android apps on a running emulator: screen off, lock screen, a call, the network gone, a film, and a sample of stations."""
import base64, glob, json, pathlib, re, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET
PKG = "com.mohamedt.streamforge.debug"
OUT = pathlib.Path("/tmp/sf-shots"); OUT.mkdir(parents=True, exist_ok=True)
LOCAL = "http://10.0.2.2:8486"
wrong = []

def adb(*args, **kw): return subprocess.run(["adb", *args], check=False, capture_output=True, **kw).stdout.decode(errors="replace")
def sh(cmd): return adb("shell", cmd)
def expect(ok, what, detail=""):
    print("OK" if ok else "WRONG", what, detail, flush=True)
    if not ok: wrong.append(what)
def say(action, **extras):
    more = " ".join(f"--es {k} '{v}'" for k, v in extras.items())
    out = sh(f"am broadcast --receiver-foreground -n {PKG}/com.mohamedt.streamforge.RadioBench -a {action} {more}")
    m = re.search(r'data="(.*)"', out)
    return m.group(1) if m else "?" + out
def state(): return say("state")
def until(test, seconds):
    end = time.time() + seconds
    while True:
        s = state()
        if test(s): return s
        if time.time() > end: return None
        time.sleep(1)
heard = lambda s: "|playing|heard|" in s
def server(path): return json.loads(urllib.request.urlopen("http://127.0.0.1:8486" + path, timeout=10).read())
def session():
    """What the lock screen, a headset or a car is told."""
    text = sh("dumpsys media_session")
    part = text.split("StreamForge radio", 1)
    return part[1][:1500] if len(part) > 1 else ""
def playback(): m = re.search(r"state=PlaybackState \{state=(\w+)", session()); return m.group(1) if m else None
def nodes():
    for _ in range(4):
        text = adb("exec-out", "uiautomator", "dump", "/dev/tty")
        m = re.search(r"<\?xml.*</hierarchy>", text, re.S)
        if m: return list(ET.fromstring(m.group(0)).iter("node"))
        time.sleep(1)
    return []
def find(label, exact=True, all=False):
    hits = [n for n in nodes() if any(t and (t == label if exact else label in t) for t in (n.get("text"), n.get("content-desc")))]
    return hits if all else (hits[0] if hits else None)
def tapon(n, wait=2):
    x0, y0, x1, y1 = map(int, re.findall(r"\d+", n.get("bounds"))); sh(f"input tap {(x0 + x1) // 2} {(y0 + y1) // 2}"); time.sleep(wait)
def tap(label, exact=True, wait=2, tries=12):
    for _ in range(tries):
        n = find(label, exact)
        if n is not None: tapon(n, wait); return True
        time.sleep(1)
    print("NOT FOUND", label, [n.get("text") or n.get("content-desc") for n in nodes() if n.get("text") or n.get("content-desc")][:60]); return False
def key(*names, wait=0.7):
    for n in names: sh("input keyevent KEYCODE_" + n); time.sleep(wait)
def shoot(name):
    time.sleep(1)
    (OUT / f"{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout); print("SHOT", name, flush=True)
def ended():
    if sh(f"pidof {PKG}").strip(): return False
    print("APP ENDED\n  " + "\n  ".join([l for l in adb("logcat", "-b", "all", "-d").splitlines() if re.search(r"am_crash|FATAL|Fatal signal|AndroidRuntime|JNI DETECTED|am_kill", l)][-40:])); return True

def install(flavor, size, density):
    apk = sorted(glob.glob(f"android/app/build/outputs/apk/{flavor}/debug/*universal*.apk"))[0]
    adb("uninstall", PKG); print(adb("install", "-g", apk).strip())
    sh(f"wm size {size}"); sh(f"wm density {density}"); sh("settings put system accelerometer_rotation 0"); sh("settings put system user_rotation 0"); time.sleep(3)
    adb("logcat", "-c"); launch()
def front(*path):
    """A new emulator updates Google's services in its first minutes, which ends apps that use them: then from the start of the path."""
    for _ in range(3):
        if all(tap(*p) if isinstance(p, tuple) else tap(p, wait=4) for p in path): return
        ended(); launch()
def launch():
    sh(f"am start -W -n {PKG}/com.mohamedt.streamforge.MainActivity"); time.sleep(8)

def phone():
    install("mobile", "1080x2280", 420)
    tap("Not now", tries=2)
    front("Live TV"); shoot("phone-1-live"); front("Live TV", "Radio"); time.sleep(5); shoot("phone-2-radio")
    if find("United States  ", exact=False) is None: front("Live TV", "Radio"); time.sleep(5)
    tap("United States  ", exact=False); time.sleep(4); shoot("phone-3-countries"); tap("Search", wait=1); sh("input text egy"); time.sleep(2); tap("Egypt", wait=8); shoot("phone-4-egypt")
    stars = find("Add to favorites", all=True)[:3]
    for n in stars: tapon(n, 1)
    rows = [n for n in nodes() if (n.get("text") or "").startswith("Egypt ·")]
    if rows: tapon(rows[0], 1)
    s = until(heard, 40); expect(s is not None, "phone: a station of the list plays", state()); shoot("phone-5-playing")
    expect("favorites=3" in state(), "phone: three favorites", state())
    tap("Favorites", wait=3); shoot("phone-6-favorites")
    expect(until(heard, 30) is not None, "phone: still plays", state()); first = state().split("|")[0]
    bar = [n for n in find(first, all=True)]
    if bar: tapon(bar[-1], 3); shoot("phone-7-page"); tap("Close", wait=2, tries=3) or key("BACK")
    tap("Home", wait=4); shoot("phone-8-home")
    front("Live TV", "Radio", "Search stations"); sh("input text quran"); time.sleep(6); shoot("phone-9-search"); key("BACK", "BACK")
    # In the background, then with the screen off, asleep.
    key("HOME", wait=3); sh("cmd statusbar expand-notifications"); time.sleep(3); shoot("phone-10-notification"); sh("cmd statusbar collapse")
    say("play", url=LOCAL + "/utf8", name="Bench FM", country="EG"); until(heard, 30); time.sleep(3); s = state()
    expect( "عمرو دياب" in s, "phone: an Arabic title", state())
    key("SLEEP", wait=3); before = server("/seen").get("/utf8", 0); sh("dumpsys battery unplug"); sh("dumpsys deviceidle force-idle"); time.sleep(75)
    went = server("/seen")["/utf8"] - before
    expect(went > 65 and heard(state()) and playback() == "PLAYING", f"phone: 75 seconds with the screen off and the phone asleep, {went} seconds fetched", f"{playback()} {state()}")
    print("AWAKE", re.findall(r"mWakefulness=\w+", sh("dumpsys power"))[:1], [l.strip() for l in sh("dumpsys power").splitlines() if "streamforge:radio" in l][:2])
    print("SESSION", re.findall(r"description=.*", session())[:1], re.findall(r"actions=\d+", session())[:1])
    print("AUDIO", [l.strip()[:160] for l in sh("dumpsys audio").splitlines() if "AudioPlaybackConfiguration" in l and "started" in l][-2:])
    sh("dumpsys deviceidle unforce"); sh("dumpsys battery reset")
    # Buttons of a headset or a car, with the screen still off.
    say("favorite", id="b1", url=LOCAL + "/emoji", name="Bench One", country="US"); say("favorite", id="b2", url=LOCAL + "/repeat", name="Bench Two", country="US")
    say("play", id="b2", url=LOCAL + "/repeat", name="Bench Two", country="US"); until(heard, 30); print("LIST", state())
    a = state().split("|")[0]; sh("cmd media_session dispatch next"); s = until(lambda s: heard(s) and s.split("|")[0] != a, 40); expect(s is not None, "phone: next goes to a favorite", f"{a} -> {state()}")
    a = state().split("|")[0]; sh("cmd media_session dispatch next"); s = until(lambda s: heard(s) and s.split("|")[0] != a, 40); b = state().split("|")[0]; expect(s is not None, "phone: next again", f"{a} -> {b}")
    sh("cmd media_session dispatch previous"); s = until(lambda s: heard(s) and s.split("|")[0] == a, 40); expect(s is not None, "phone: previous goes back", state())
    sh("cmd media_session dispatch pause"); time.sleep(3); expect("|silent|" in state() and playback() == "PAUSED", "phone: pause", state()); time.sleep(10)
    sh("cmd media_session dispatch play"); expect(until(heard, 40) is not None, "phone: play again", state())
    # A call.
    say("play", url=LOCAL + "/utf8", name="Bench FM", country="EG"); until(heard, 30)
    adb("emu", "gsm", "call", "5551234"); s = until(lambda s: "|silent|" in s, 20); expect(s is not None, "phone: a call silences it", state()); time.sleep(6)
    adb("emu", "gsm", "cancel", "5551234"); expect(until(heard, 40) is not None, "phone: it goes on after the call", state())
    # The station breaks off and refuses for a while; then the network goes.
    server("/cut"); time.sleep(3); s = until(heard, 60); time.sleep(12); expect(heard(state()), "phone: comes back after the station broke off", state())
    sh("svc wifi disable"); sh("svc data disable"); time.sleep(100); print("OFFLINE", state()); sh("svc wifi enable"); sh("svc data enable")
    begin = server("/seen").get("/utf8", 0); ok = until(heard, 30); time.sleep(10)
    expect(ok is not None and heard(state()) and server("/seen")["/utf8"] > begin + 5, "phone: comes back after 100 seconds without a network", state())
    # Titles in other alphabets.
    for path in ("/repeat", "/old", "/latin", "/emoji"):
        say("play", url=LOCAL + path, name="Bench FM", country="EG" if path == "/old" else "US"); until(heard, 30); time.sleep(3); s = state(); print("TITLE", path, s.split("|")[4]); expect(s.split("|")[4] == "song=" + {"/repeat": "Repeat - Song", "/old": "عمرو دياب - تملي معاك", "/latin": "Beyoncé - Déjà vu", "/emoji": "Party 🎉 - Song"}[path], "phone: the title of " + path); expect(not ended(), f"phone: survives the title of {path}")
    # A film takes the sound; the station waits in the bar.
    key("WAKEUP", "MENU", wait=2); sh("wm dismiss-keyguard"); launch()
    say("play", url=LOCAL + "/utf8", name="Bench FM", country="EG"); until(heard, 30)
    say("video", url=LOCAL + "/emoji"); time.sleep(8); expect("|silent|" in state() and "StreamForge radio" not in sh("dumpsys media_session"), "phone: a film silences the radio", state()); shoot("phone-11-film")
    key("BACK", "BACK", wait=2); launch(); shoot("phone-12-after-film"); say("resume"); expect(until(heard, 30) is not None, "phone: the radio goes on from the bar", state())
    say("stop"); time.sleep(2); expect("RadioService" not in sh(f"dumpsys activity services {PKG}"), "phone: stopping ends the service and the notification")
    # The app in Arabic.
    sh(f"cmd locale set-app-locales {PKG} --user 0 --locales ar"); time.sleep(3); launch(); say("play", url=LOCAL + "/utf8", name="إذاعة القرآن الكريم", country="EG"); until(heard, 30)
    tap("البث المباشر", wait=3, tries=3) or tap("مباشر", exact=False, wait=3, tries=3); tap("الراديو", wait=6, tries=4); shoot("phone-13-arabic"); say("stop"); sh(f"cmd locale set-app-locales {PKG} --user 0 --locales en"); time.sleep(3); launch()
    say("sample"); end = time.time() + 200
    while time.time() < end and "SAMPLE DONE" not in adb("logcat", "-d", "-s", "RadioBench"): time.sleep(5)
    print("\n".join(l.split("RadioBench: ")[-1] for l in adb("logcat", "-d", "-s", "RadioBench").splitlines() if "SAMPLE" in l or "FAILED" in l))
    expect(not ended(), "phone: still running at the end")

def tv():
    install("tv", "1920x1080", 320)
    key("DPAD_LEFT", "DPAD_RIGHT"); shoot("tv-1-home"); say("page"); time.sleep(8); shoot("tv-2-radio")
    key("DPAD_DOWN", wait=1); shoot("tv-3-filters"); key("DPAD_DOWN", wait=1); shoot("tv-4-row"); key("DPAD_CENTER", wait=1)
    expect(until(heard, 40) is not None, "tv: a station plays from the remote", state()); shoot("tv-5-playing")
    key("DPAD_RIGHT", "DPAD_CENTER", "DPAD_DOWN", "DPAD_CENTER", wait=1); n = state().split("|")[-1]; expect(n == "favorites=2", "tv: two favorites", n); shoot("tv-5-stars")
    say("home"); time.sleep(4); key("DPAD_DOWN", "DPAD_DOWN", wait=1); shoot("tv-6-home"); expect(heard(state()), "tv: goes on on another page", state())
    key("MEDIA_PLAY_PAUSE", wait=3); expect("|silent|" in state(), "tv: the remote's pause key", state()); key("MEDIA_PLAY_PAUSE", wait=1); expect(until(heard, 30) is not None, "tv: and play", state())
    key("HOME", wait=10); expect(heard(state()), "tv: goes on after Home", state())
    key("SLEEP", wait=5); expect("|silent|" in state(), "tv: switched off means silent", state()); key("WAKEUP"); expect(not ended(), "tv: still running at the end")

adb("root"); adb("wait-for-device"); sh("setprop debug.checkjni 0; setprop dalvik.vm.checkjni false"); sh("settings put secure immersive_mode_confirmations confirmed")
sh("locksettings set-disabled true")
for run in (phone, tv):
    try: run()
    except Exception as e: wrong.append(run.__name__); print("FAILED", run.__name__, repr(e)); ended()
for png in sorted(OUT.glob("*.png")):
    jpg = png.with_suffix(".jpg"); subprocess.run(["convert", str(png), "-resize", "1000x1000>", "-quality", "78", str(jpg)])
    if jpg.exists():
        data = base64.b64encode(jpg.read_bytes()).decode()
        for i in range(0, len(data), 3000): print(f"@@{png.stem} {data[i:i + 3000]}")
print("RESULT", "all right" if not wrong else wrong)
sys.exit(bool(wrong))
