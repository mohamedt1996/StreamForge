"""Real updates of the real app in an emulator: bench.py <tv|mobile> <silent|confirm> <folder with the builds>. Tests only."""
import base64, glob, hashlib, http.server, json, os, pathlib, re, subprocess, sys, threading, time, traceback
import xml.etree.ElementTree as ET
FLAVOR, KIND, APKS = sys.argv[1:4]; ONLY = sys.argv[4].split(",") if len(sys.argv) > 4 and sys.argv[4] else None
PKG = "com.mohamedt.streamforge"; TV = FLAVOR == "tv"; SILENT = KIND == "silent"; bad = []; SHOTS = pathlib.Path("/tmp/shots"); SHOTS.mkdir(exist_ok=True)

def adb(*a, **k): return subprocess.run(["adb", *a], capture_output=True, timeout=k.pop("timeout", 180), **k).stdout.decode(errors="replace")
def sh(c, **k): return adb("shell", c, **k)
def expect(ok, what): print("OK   " if ok else "WRONG", what, flush=True); ok or bad.append(what); return ok
def note(*a): print("     ", *a, flush=True)
SDK = int(sh("getprop ro.build.version.sdk")); ABI = sh("getprop ro.product.cpu.abi").strip()

# The releases

class S:
    latest = 0; rate = 0; damage = False; down = False; asked = []; cut = 0
def apk(n): return pathlib.Path(APKS) / f"{n}-{FLAVOR}-{ABI}.apk"
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def do_HEAD(self): self.do_GET()
    def do_GET(self):
        r = self.headers.get("Range"); S.asked.append((time.time(), self.path, r))
        if S.down: self.close_connection = True; self.connection.shutdown(2); return
        if self.path == "/latest":
            f = apk(S.latest); b = f.read_bytes(); name = f"StreamForge-{FLAVOR}-{ABI}.apk"
            out = json.dumps({"tag_name": f"v0.1.{S.latest}", "assets": [{"name": name, "size": len(b), "digest": "sha256:" + hashlib.sha256(b).hexdigest(), "browser_download_url": f"http://10.0.2.2:8099/dl/v0.1.{S.latest}/{name}"}]}).encode()
            self.send_response(200); self.send_header("Content-Length", str(len(out))); self.end_headers(); self.wfile.write(out); return
        film = self.path == "/film.mp4"
        b = open("/tmp/film.mp4", "rb").read() if film else apk(int(re.search(r"/v0\.1\.(\d+)/", self.path)[1])).read_bytes()
        if S.damage and not film: b = b[:5_000_000] + bytes([b[5_000_000] ^ 255]) + b[5_000_001:]
        start, end = 0, len(b) - 1
        if r: m = re.match(r"bytes=(\d+)-(\d*)", r); start = int(m[1]); end = int(m[2] or end)
        self.send_response(206 if r else 200); self.send_header("Content-Length", str(end - start + 1)); self.send_header("Accept-Ranges", "bytes")
        if r: self.send_header("Content-Range", f"bytes {start}-{end}/{len(b)}")
        self.end_headers()
        if self.command == "HEAD": return
        at = start
        try:
            while at <= end:
                n = min(64 * 1024, end + 1 - at); self.wfile.write(b[at:at + n]); at += n
                if S.rate and not film: time.sleep(n / S.rate)
                if S.down and not film: raise OSError
        except OSError: self.close_connection = True
        if not film: S.asked.append((time.time(), f"  sent {at - start} of {len(b)} from {start}", None))
threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8099), H).serve_forever, daemon=True).start()
def files(since): return [a for a in S.asked if a[0] >= since and a[1].startswith("/dl/")]
def told(since): return [(round(t - since, 1), p, r) for t, p, r in S.asked if t >= since and "film" not in p]

# The device

def nodes():
    for _ in range(8):
        m = re.search(r"<\?xml.*</hierarchy>", adb("exec-out", "uiautomator", "dump", "/dev/tty"), re.S)
        if m: return list(ET.fromstring(m.group(0)).iter("node"))
        time.sleep(0.7)
    return []
def texts(): return [n.get("text") for n in nodes() if n.get("text")]
def box(n): return list(map(int, re.findall(r"\d+", n.get("bounds"))))
def find(pattern):
    for n in nodes():
        if re.fullmatch(pattern, n.get("text") or ""): return n
def tap(pattern, seconds=15):
    end = time.time() + seconds
    while time.time() < end:
        n = find(pattern)
        if n is not None: a = box(n); sh(f"input tap {(a[0] + a[2]) // 2} {(a[1] + a[3]) // 2}"); return True
        time.sleep(1)
    note("NOT FOUND", pattern, texts()[:30]); return False
def wait(pattern, seconds):
    end = time.time() + seconds
    while time.time() < end:
        t = [x for x in texts() if re.search(pattern, x)]
        if t: return t[0]
        time.sleep(1)
def until(f, seconds, every=1.0):
    begin = time.time()
    while time.time() - begin < seconds:
        if f(): return round(time.time() - begin, 1) or 0.1
        time.sleep(every)
def key(k, pause=1.0): sh("input keyevent KEYCODE_" + k); time.sleep(pause)
def focused():
    for n in nodes():
        if n.get("focused") == "true": return " | ".join(x.get("text") for x in n.iter("node") if x.get("text"))
    return ""
def press(label):
    """With the remote on a TV: the button has to have the focus already."""
    if not TV: return tap(re.escape(label))
    f = until(lambda: focused() == label, 8); expect(bool(f), f"the remote is on '{label}'" + ("" if f else f", not on '{focused()}'")); key("DPAD_CENTER", 0.5); return bool(f)
def shot(name):
    (SHOTS / f"{FLAVOR}{SDK}-{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout); note("SHOT", name)
def version():
    m = re.search(r"versionCode=(\d+)", sh("dumpsys package " + PKG)); return int(m[1]) if m else 0
def front(): return sh("dumpsys activity activities | grep -m1 ResumedActivity").strip()
def pid(): return sh("pidof " + PKG).strip()
def log(tag="UPD"): return [l.split(tag + "  ", 1)[-1].split(": ", 1)[-1] for l in adb("logcat", "-d", "-s", tag).splitlines() if tag in l]
def questions(): return [l.split("START u0", 1)[1][:140] for l in adb("logcat", "-d", "-s", "ActivityTaskManager:I").splitlines() if "START u0" in l and re.search("CONFIRM_INSTALL|CONFIRM_PERMISSIONS|PackageInstaller|InstallStart", l)]
def launch(*extra): sh(f"am start -n {PKG}/.MainActivity " + " ".join(extra)); time.sleep(1)
def home(): key("HOME", 1.5)
def allow(on): sh(f"appops set {PKG} REQUEST_INSTALL_PACKAGES " + ("allow" if on else "default"))
def allowed(): return "allow" in sh(f"appops get {PKG} REQUEST_INSTALL_PACKAGES")
def fresh(n, allowing=True, by=None):
    """The app as somebody installs it by hand. [by]: the app that did it."""
    home(); adb("uninstall", PKG); r = adb("install", "-g", *(["-i", by] if by else []), str(apk(n))).strip()
    allow(allowing); S.rate = 0; S.damage = S.down = False; adb("logcat", "-c"); note(f"build {n} installed by hand:", r, re.findall(r"installerPackageName=\S+|installInitiator\S+", sh("dumpsys package " + PKG))[:2])
def updated(n, seconds):
    t = until(lambda: version() == n, seconds, 0.5); return expect(bool(t), f"build {n} is installed" + (f" after {t} s" if t else f"; still {version()}; {log()[-6:]}"))
def kept(first):
    now = re.search(r"firstInstallTime=(.*)", sh("dumpsys package " + PKG))[1]; expect(now == first, "the app's data is still the same install's")
def first(): return re.search(r"firstInstallTime=(.*)", sh("dumpsys package " + PKG))[1]
def confirm(yes=True):
    """Android's own question."""
    shot("android-asks-" + ("yes" if yes else "no")); note("Android asks:", texts()[:12]); return tap("(?i)(update|install|continue|yes)" if yes else "(?i)(cancel|no|close)", 20)

# What is tried

def s1_from_before():
    """The version before this work brings itself to the first one with it."""
    fresh(9000); S.latest = 9001; f = first(); launch(); expect(wait("Update available", 40) is not None, "the old version says that there is a new one"); shot("old-message")
    tap("Update now") if not TV else (key("DPAD_CENTER") if focused() == "Update now" else tap("Update now"))
    time.sleep(3)
    if until(lambda: questions(), 60): time.sleep(2); confirm()
    updated(9001, 90); kept(f)
def s2_first_time():
    """Installed by hand, not allowed to install apps yet: one switch, then the rest by itself."""
    fresh(9001, allowing=False, by="com.android.documentsui"); S.latest = 9002; f = first(); launch()
    expect(wait("Version 0.1.9002 is out. (Allow|Android first)", 60) is not None, "the message asks to allow it once"); shot("allow"); press("Allow"); time.sleep(4); shot("android-switch"); note("Android's screen:", front(), texts()[:14])
    if not tap("Allow from this source|StreamForge", 10): allow(True)
    time.sleep(2); shot("android-switch-on"); expect(allowed(), "the switch is on")
    for _ in range(4):
        if "MainActivity" in front(): break
        key("BACK", 1.5)
    if "MainActivity" not in front(): note("back didn't lead there", front()); launch()
    if not SILENT: expect(bool(until(lambda: questions(), 60)), "Android asks"); time.sleep(2); confirm()
    updated(9002, 90); kept(f); SILENT and expect(not questions(), "without any question by Android %s" % questions()[:1])
    time.sleep(8); note("in front afterwards:", front(), "| process", pid()); shot("after-pressed-update")
    launch(); time.sleep(3); shot("updated-toast"); expect(wait("Update (ready|available)", 8) is None, "no message in the new version")
def s3_left_in_memory():
    """The app stays in memory while a version comes out: it says so on the way back, and updates itself after 'Later' and leaving."""
    fresh(9001); S.latest = 9001; launch(); time.sleep(12); p = pid(); home(); time.sleep(22); S.latest = 9002; t = time.time(); launch(); expect(pid() == p, "the app was still in memory")
    m = wait("Version 0.1.9002 is ready", 60); expect(m is not None, "it says by itself: %s (after %.0f s)" % (m, time.time() - t)); note(told(t)); shot("ready")
    if TV: f = until(lambda: focused() == "Update now", 6); expect(bool(f), "the remote is on 'Update now'"); key("DPAD_RIGHT"); expect(focused() == "Later", "right goes to 'Later'"); key("DPAD_CENTER")
    else: tap("Close")
    time.sleep(2); expect(find("Update ready") is None, "the message closes"); time.sleep(12); expect(find("Update ready") is None, "and stays away for now")
    expect(version() == 9001, "nothing is installed while the app is used"); expect(wait("Update ready", 70) is not None, "it comes back later"); key("BACK") if TV else tap("Close"); time.sleep(1)
    adb("logcat", "-c"); home()
    if SILENT:
        updated(9002, 120); expect(not questions(), "without any question by Android %s" % questions()[:1]); note(log()); expect("StreamForge" not in front() and PKG not in front(), "the TV's home screen stays in front"); launch(); time.sleep(2.5); shot("welcome"); expect(until(lambda: "MainActivity" in front(), 20) is not None, "the new version opens")
    else: time.sleep(50); expect(version() == 9001 and not questions(), "nothing is installed and nothing pops up over another app")
def s4_film():
    """Nothing is fetched or installed while a film plays."""
    fresh(9001); S.latest = 9001; launch(); time.sleep(10); S.latest = 9002; S.rate = 1_500_000; t = time.time(); launch("--es play http://10.0.2.2:8099/film.mp4")
    expect(bool(until(lambda: "PlayerActivity" in front(), 20)), "a film is open"); time.sleep(35); shot("film"); expect(not files(t), "nothing is fetched during the film %s" % told(t)); expect(find("Update (ready|available)") is None, "no message over the film")
    for _ in range(4):
        if "PlayerActivity" not in front(): break
        key("BACK", 1.5)
    t = time.time(); expect(bool(until(lambda: files(t), 40)), "it is fetched after the film"); time.sleep(4); t2 = time.time(); launch("--es play http://10.0.2.2:8099/film.mp4"); time.sleep(10); cut = [a for a in told(t) if "sent" in a[1]]; expect(len(cut) == 1, "another film stops the download %s" % cut)
    time.sleep(10); expect(not files(t2 + 5), "and it stays stopped"); S.rate = 0
    for _ in range(4):
        if "PlayerActivity" not in front(): break
        key("BACK", 1.5)
    t = time.time(); m = wait("Version 0.1.9002 is ready", 60); expect(m is not None, "after the film it is ready"); part = [a for a in told(t) if a[2]]; expect(len(part) == 1, "it went on where it had stopped %s" % part); key("BACK") if TV else tap("Close")
    if not SILENT: return
    # Left in the middle of a film: that stays as it is for a while.
    launch("--es play http://10.0.2.2:8099/film.mp4"); until(lambda: "PlayerActivity" in front(), 20); time.sleep(5); home(); t = time.time(); time.sleep(40); expect(version() == 9001, "a paused film is left alone at first"); updated(9002, 240); note("after %.0f s" % (time.time() - t), log()[-5:])
def s5_no_network():
    fresh(9001); S.latest = 9002; S.down = True; launch(); time.sleep(20); expect(find("Update (ready|available)") is None, "no message without a connection"); note(log())
    about(); shot("about-offline"); expect(wait("Couldn't reach GitHub", 5) is not None, "Settings says why"); S.down = False; expect(wait("Version 0.1.9002 is ready", 60) is not None, "it goes on by itself when the connection is back"); shot("about-ready")
    # The connection goes in the middle of the download.
    fresh(9001); S.rate = 2_000_000; launch(); t = time.time(); until(lambda: files(t), 40); time.sleep(4); S.down = True; time.sleep(12); note(told(t), log()[-3:]); S.down = False; S.rate = 0
    expect(wait("Version 0.1.9002 is ready", 60) is not None, "a download that was cut off goes on"); expect(any(a[2] for a in files(t)), "from where it was %s" % [a[2] for a in files(t)])
def about():
    """Settings → About, as a viewer gets there."""
    if TV:
        for _ in range(3):
            if focused() == "Settings": break
            key("BACK", 1.2)
        for _ in range(12):
            if focused() == "Settings": break
            key("DPAD_DOWN", 0.4)
        key("DPAD_CENTER", 2)
        for _ in range(4):
            if find("About and updates") is not None: break
            [key("DPAD_DOWN", 0.3) for _ in range(5)]
        tap("About and updates", 5)
    else: tap("Settings", 3) or sh("input tap 1000 180"); time.sleep(2); [sh("input swipe 500 1700 500 500 200") for _ in range(4)]; time.sleep(1); tap("About and updates", 5)
    time.sleep(2)
def s6_storage():
    fresh(9001); S.latest = 9002; free = int(sh("df -k /data | tail -1").split()[3]) * 1024; low = int(sh("dumpsys devicestoragemonitor | grep -o 'lowBytes=.*' | head -1").split("=")[-1].split()[0].replace(",", "") or 0) if "lowBytes=" in sh("dumpsys devicestoragemonitor") else 500_000_000
    note("free", free // 10**6, "MB; Android keeps", low, sh("dumpsys devicestoragemonitor | head -12")); fill = free - 560_000_000; sh(f"fallocate -l {fill} /data/local/tmp/fill", timeout=300); note("now free", sh("df -h /data | tail -1"))
    launch(); m = wait("Not enough free storage", 60); expect(m is not None, "it says what is missing: %s" % m); shot("storage"); t = time.time(); expect(not files(0) or not [f for f in files(t - 60)], "nothing was fetched"); sh("rm /data/local/tmp/fill"); time.sleep(1)
    press("Try again"); (SILENT or (until(lambda: questions(), 60) and (time.sleep(2), confirm()))); updated(9002, 120)
def s7_damaged():
    fresh(9001); S.latest = 9002; S.damage = True; launch(); t = time.time(); time.sleep(25); note(log()); expect(any("damaged" in l for l in log()), "a damaged file is refused"); home(); time.sleep(45); expect(version() == 9001, "and not installed"); S.damage = False; S.latest = 9004; launch()
    time.sleep(45); note(log()[-4:]); m = wait("can't replace the installed app", 30); expect(m is not None, "a file with another key is refused: %s" % m); shot("other-key"); home(); time.sleep(45); expect(version() == 9001, "and not installed")
def s8_off():
    """Automatic updates off: a message, and nothing without a press."""
    fresh(9001); S.latest = 9001; launch(); time.sleep(8); about(); shot("about"); tap("Update automatically"); time.sleep(2); shot("about-off"); home(); time.sleep(20); S.latest = 9002; t = time.time(); adb("logcat", "-c"); launch()
    expect(wait("Version 0.1.9002 is out. Your", 60) is not None, "the message comes"); expect(not files(t), "nothing is fetched without a press"); shot("off-message"); home(); time.sleep(45); expect(version() == 9001, "nothing is installed by itself"); launch(); time.sleep(2); S.rate = 4_000_000; press("Update now"); time.sleep(3); shot("off-downloading"); SILENT or (until(lambda: questions(), 60) and (time.sleep(2), confirm())); updated(9002, 120)
def s9_closed():
    """The app isn't running at all."""
    fresh(9001); S.latest = 9001; launch(); time.sleep(10); home(); time.sleep(3); sh(f"am kill {PKG}"); time.sleep(2); note("process:", pid() or "none"); S.latest = 9002; time.sleep(20); jobs = sh(f"dumpsys jobscheduler | grep -A3 'JOB #.*{PKG}'"); expect("/5510" in jobs, "the regular look is planned"); adb("logcat", "-c"); note(sh(f"cmd jobscheduler run -f {PKG} 5510"))
    if SILENT: updated(9002, 150); expect(not questions(), "without any question by Android"); note(log()); time.sleep(3); expect(PKG not in front(), "nothing opens on the TV")
    else: time.sleep(40); note(log()); expect(version() == 9001 and not questions(), "only the file is fetched"); launch(); expect(wait("Version 0.1.9002 is ready. Android asks", 40) is not None, "the message comes when the app is opened")
    time.sleep(2); jobs = sh(f"dumpsys jobscheduler | grep -A3 'JOB #.*{PKG}'"); SILENT and expect("/5510" in jobs, "the next look is planned by the new version")
def s10_refused():
    """Where Android asks: no, then yes."""
    fresh(9001); S.latest = 9002; launch(); m = wait("Version 0.1.9002 is ready. Android asks", 60); expect(m is not None, "%s" % m); press("Update now"); expect(bool(until(lambda: questions(), 30)), "Android asks"); time.sleep(2); confirm(False); time.sleep(3); expect(version() == 9001, "a no is a no"); note(log()[-3:]); shot("after-no"); adb("logcat", "-c"); t = time.time()
    press("Update now"); until(lambda: questions(), 30); time.sleep(2); confirm(); updated(9002, 90); expect(not files(t), "the file wasn't fetched again")

todo = [s1_from_before, s2_first_time, s3_left_in_memory, s4_film, s5_no_network, s6_storage, s7_damaged, s8_off, s9_closed] + ([] if SILENT else [s10_refused])
print("DEVICE", FLAVOR, "Android", sh("getprop ro.build.version.release").strip(), "SDK", SDK, ABI, sh("getprop ro.build.type").strip(), flush=True)
sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global package_verifier_include_adb 0; svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
for s in todo:
    if ONLY and s.__name__.split("_")[0] not in ONLY: continue
    print(f"\n== {s.__name__}: {(s.__doc__ or '').strip()}", flush=True); n = len(bad)
    try: s()
    except Exception: traceback.print_exc(); expect(False, s.__name__ + " ended with an error")
    sh("rm -f /data/local/tmp/fill")
    if len(bad) > n: shot("wrong-" + s.__name__); note(log()[-12:]); note(sh("logcat -b crash -d | tail -25")); note(front())
print("\nRESULT", "all right" if not bad else "WRONG: " + "; ".join(bad)); sys.exit(1 if bad else 0)
