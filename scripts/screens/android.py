#!/usr/bin/env python3
"""Photographs Live TV and its channel filter in the Android apps, on an emulator that is already running.

Starts a sync server of its own with the made-up playlist of sample.py, puts it into both apps and goes through
the filter: by touch on the phone, with the remote's keys on the TV. Then it plays a filtered channel, on a fast and
a slow line, and once more with the sync server out of reach. The pictures are printed into the log as
base64 ("@@name data"). Used by .github/workflows/android-screens.yml; needs Go, adb and the debug APKs.
"""
import base64, glob, json, os, pathlib, re, subprocess, sys, tempfile, time, urllib.request, uuid
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
PKG = "com.mohamedt.streamforge.debug"
API = "http://127.0.0.1:8484"
OUT = pathlib.Path("/tmp/sf-shots")
HOME = "192.168.8.208" # HomeServer.kt; the emulator's firewall leads it to this machine
wrong = []


def adb(*args, **kw): return subprocess.run(["adb", *args], check=kw.pop("check", True), capture_output=True, **kw).stdout


def api(method, path, body=None, token=None):
    req = urllib.request.Request(API + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + token} if token else {})})
    with urllib.request.urlopen(req, timeout=30) as r:
        text = r.read()
    return json.loads(text) if text else None


def expect(ok, what):
    print("OK" if ok else "WRONG", what, flush=True)
    if not ok: wrong.append(what)


def home(up):
    """Whether the sync server can be reached, as at home or with Tailscale."""
    rule = f"OUTPUT -p tcp -d {HOME} --dport 8484 -j DNAT --to-destination 10.0.2.2:8484"
    adb("shell", f"iptables -t nat -D {rule}", check=False)
    if up: adb("shell", f"iptables -t nat -A {rule}")


def playlist():
    """The sample playlist on a fresh server, checked twice: its id."""
    subprocess.run(["go", "build", "-o", "/tmp/sf-server", "."], cwd=ROOT / "server", check=True)
    env = dict(os.environ, STREAMFORGE_DATA=tempfile.mkdtemp(), STREAMFORGE_NAME="Home", STREAMFORGE_NO_UPDATE_CHECK="1")
    subprocess.Popen(["/tmp/sf-server"], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    subprocess.Popen([sys.executable, str(ROOT / "scripts/screens/sample.py")])
    # An address of the internet, for documents only, that leads to this machine: from the emulator too.
    subprocess.run(["sudo", "ip", "addr", "replace", "203.0.113.5/32", "dev", "lo"], check=True)
    for _ in range(40):
        try:
            api("GET", "/api/setup"); break
        except OSError:
            time.sleep(0.5)
    device = {"id": "11111111-2222-4333-8444-555555555555", "name": "Emulator", "platform": "web", "model": "", "appVersion": ""}
    token = api("POST", "/api/setup", {"username": "sample", "password": "sample-password", "device": device})["token"]
    id = api("POST", "/api/playlists", {"label": "Sample channels", "url": "http://127.0.0.1:8485/sample.m3u?at=203.0.113.5:8485", "address": f"http://{HOME}:8484"}, token)["id"]

    def settled(key):
        while api("GET", "/api/playlists", None, token)["playlists"][0][key]: time.sleep(0.2)
    settled("loading")
    for _ in range(2):
        api("POST", f"/api/playlists/{id}/check", {}, token); settled("checking")
    return id


def sample(path):
    with urllib.request.urlopen("http://127.0.0.1:8485/" + path, timeout=10) as r: return json.loads(r.read())


def live(name, back, away=False):
    """The filtered list's first channel plays: the next ones are the filter's next, and a slow line brings the lower quality."""
    def until(channel, quality, seconds):
        end = time.time() + seconds
        while time.time() < end:
            if any(c == channel and q in quality for c, q in sample("seen")[begin:]): return print("LIVE", channel, quality, flush=True)
            time.sleep(0.5)
        picture("-stuck")
        raise RuntimeError(f"no {channel} in {quality}, only {sample('seen')[begin:][-5:]}")

    def leave():
        for _ in range(3):
            if b"PlayerActivity" not in adb("shell", "dumpsys activity activities | grep -m1 ResumedActivity", check=False): break
            key("BACK", wait=2)
        expect(find(back, exact=False) is not None, name + ": the filter is still there after the player")

    def picture(what):
        if not alive(): raise RuntimeError("the app closed in the player")
        (OUT / (name + what + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))
    begin = len(sample("seen"))
    if away: # in the quality for the slow line it remembers
        until("NileNews", "180 360", 40); time.sleep(8); picture("")
        return leave()
    until("NileNews", "360", 40); time.sleep(8); picture("-high")
    # Either quality: a busy machine makes the phone's line look slow.
    key("CHANNEL_UP"); until("NileCinemaHD", "180 360", 30); time.sleep(4)
    key("CHANNEL_UP"); until("AlexandriaTV", "180 360", 30); time.sleep(4)
    sample("speed/700"); until("AlexandriaTV", "180", 90); time.sleep(12); picture("-low")
    begin = len(sample("seen")); time.sleep(8)
    print("LIVE then", sample("seen")[begin:])
    sample("speed/0")
    leave()


def install(flavor, id):
    """The app as after signing in to the sync server, which then sends it the playlist."""
    apk = sorted(glob.glob(str(ROOT / f"android/app/build/outputs/apk/{flavor}/debug/*universal*.apk")))[0]
    adb("root", check=False); adb("wait-for-device")
    adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed") # or Android's hint takes the first key in the player
    adb("shell", f"iptables -C OUTPUT -d 192.168.8.0/24 -j DROP 2>/dev/null || iptables -A OUTPUT -d 192.168.8.0/24 -j DROP")
    home(True)
    adb("uninstall", PKG, check=False)
    print(adb("install", "-g", apk).decode().strip())
    sample("speed/0")
    device = {"id": str(uuid.uuid4()), "name": "Emulator", "platform": "android" + ("tv" if flavor == "tv" else ""), "model": "", "appVersion": ""}
    token = api("POST", "/api/auth/login", {"username": "sample", "password": "sample-password", "device": device})["token"]
    values = {"active.server": id, "sync.url": f"http://{HOME}:8484", "sync.username": "sample", "sync.deviceId": device["id"], "secret.sync.token": token}
    prefs = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>" + "".join(f'<string name="{k}">{v}</string>' for k, v in values.items()) + "</map>"
    adb("shell", f"run-as {PKG} sh -c 'mkdir -p files shared_prefs; cat > shared_prefs/streamforge.xml'", input=prefs.encode())


def nodes():
    for _ in range(5):
        text = adb("exec-out", "uiautomator", "dump", "/dev/tty", check=False).decode(errors="replace")
        m = re.search(r"<\?xml.*</hierarchy>", text, re.S)
        if m: return list(ET.fromstring(m.group(0)).iter("node"))
        time.sleep(1)
    return []


def center(n):
    x0, y0, x1, y1 = map(int, re.findall(r"\d+", n.get("bounds")))
    return (x0 + x1) // 2, (y0 + y1) // 2


def find(label, exact=True):
    for n in nodes():
        for t in (n.get("text"), n.get("content-desc")):
            if t and (t == label if exact else label in t): return n


def tap(label, exact=True, wait=2.0):
    for _ in range(15):
        n = find(label, exact)
        if n is not None:
            x, y = center(n)
            adb("shell", "input", "tap", str(x), str(y)); time.sleep(wait)
            return True
        time.sleep(1)
    print("NOT FOUND", label, "among", [n.get("text") or n.get("content-desc") for n in nodes() if n.get("text") or n.get("content-desc")])
    return False


def key(*names, wait=0.7):
    for n in names:
        adb("shell", "input", "keyevent", "KEYCODE_" + n); time.sleep(wait)


def focused():
    """The texts inside what the remote is on."""
    for n in nodes():
        if n.get("focused") == "true": return " | ".join(t for x in n.iter("node") for t in (x.get("text"), x.get("content-desc")) if t)
    return None


def go(direction, *labels):
    """Presses a direction until the remote is on something with one of the labels."""
    for _ in range(12):
        on = focused() or ""
        if any(on.startswith(l) for l in labels): return
        print("  on:", on, "->", direction)
        key(direction)
    print("NOT REACHED", labels, "stopped on:", on)


def alive():
    """Whether the app still runs; prints what ended it when it doesn't."""
    if adb("shell", "pidof", PKG, check=False).strip(): return True
    log = adb("logcat", "-b", "all", "-d", check=False).decode(errors="replace").splitlines()
    print("APP ENDED", *[l for l in log if re.search(r"am_kill|am_proc_died|am_crash|am_anr|FATAL|Fatal signal|AndroidRuntime|Killing", l)][-40:], sep="\n  ")
    return False


def shoot(name):
    time.sleep(1.5)
    if not alive(): raise RuntimeError("the app closed before " + name)
    png = adb("exec-out", "screencap", "-p")
    (OUT / (name + ".png")).write_bytes(png)
    print("SHOT", name, "focus:", focused(), flush=True)


def start(size, density, landscape):
    adb("shell", "wm", "size", size); adb("shell", "wm", "density", str(density))
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0"); adb("shell", "settings", "put", "system", "user_rotation", "0")
    time.sleep(3)
    launch()


def launch():
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/com.mohamedt.streamforge.MainActivity")
    time.sleep(12)


def asks():
    """The app says that the server can't be seen, and offers Tailscale."""
    return find("Can't see your server") is not None and find("Open Tailscale") is not None


def settings(what):
    """Some sample channels answer only to the headers that the playlist names: nothing may ask without them."""
    without = sample("refused")
    expect(not without, f"{what}: channels are always asked with their connection settings {without[:4]}")


def phone(id):
    install("mobile", id)
    start("1080x2280", 420, False)
    shoot("phone-0-start")
    tap("Live TV", wait=6); shoot("phone-1-live")
    tap("Filter"); shoot("phone-2-filter")
    tap("Country"); shoot("phone-3-country")
    tap("Egypt"); tap("Check result"); shoot("phone-4-result")
    tap("Works"); shoot("phone-5-chosen")
    tap("Close"); shoot("phone-6-filtered")
    tap("Nile News", exact=False, wait=0); live("phone-7-live", "Works")
    # Away without Tailscale, the app opened anew.
    home(False); launch(); time.sleep(20)
    expect(not asks(), "phone: away, opening the app doesn't ask for Tailscale")
    if asks(): key("BACK", wait=2)
    tap("Live TV", wait=4); shoot("phone-8-away")
    tap("Filter"); tap("Country"); tap("Egypt"); tap("Check result"); tap("Works"); tap("Close"); shoot("phone-8-away-filtered")
    tap("Nile News", exact=False, wait=0); live("phone-8-away-live", "Works", away=True)
    expect(not asks(), "phone: away, playing a playlist channel doesn't ask for Tailscale")
    tap("Home", wait=3); tap("Settings", wait=2); tap("Sync", wait=2); tap("Sync now", wait=45); shoot("phone-9-away-sync") # it looks twice, 15 s each
    expect(asks(), "phone: away, syncing by hand asks for Tailscale")
    settings("phone")
    home(True)


def tv(id):
    install("tv", id)
    start("1920x1080", 320, True)
    shoot("tv-0-start")

    def page():
        # The menu on the left, Live TV, into the page.
        menu = ("Home", "Search", "Live TV", "Settings")
        go("DPAD_LEFT", *menu); go("DPAD_UP", "Search"); go("DPAD_DOWN", "Live TV"); key("DPAD_CENTER", wait=6)
        if (focused() or "").startswith(menu): key("DPAD_RIGHT")

    def groups(): go("DPAD_LEFT", "All Channels", "Filter", "News", "Movies"); go("DPAD_UP", "Filter")

    def pick(facet, value): go("DPAD_DOWN", facet); key("DPAD_CENTER", wait=1.5); go("DPAD_DOWN", value); key("DPAD_CENTER", wait=1.5)
    # Left to the groups, and up to the filter on top of them.
    page(); shoot("tv-1-live")
    groups(); shoot("tv-2-row")
    key("DPAD_CENTER", wait=2); shoot("tv-3-filter")
    go("DPAD_DOWN", "Country"); key("DPAD_CENTER", wait=1.5); shoot("tv-4-country")
    go("DPAD_DOWN", "Egypt"); key("DPAD_CENTER", wait=1.5); shoot("tv-5-chosen")
    go("DPAD_UP", "Check result"); pick("Check result", "Works")
    key("BACK", wait=2); shoot("tv-6-filtered")
    go("DPAD_RIGHT", "NN | 1  Nile News"); key("DPAD_CENTER", wait=0); live("tv-6-live", "Works")
    # Back in the filter, one step up at a time: out of the choices, then out of the filter.
    groups(); key("DPAD_CENTER", wait=1.5); go("DPAD_DOWN", "Quality"); key("DPAD_CENTER", wait=1.5)
    key("BACK", wait=1.5); shoot("tv-7-back"); go("DPAD_DOWN", "Clear filters"); key("DPAD_CENTER", wait=2); shoot("tv-8-cleared")
    # Away without Tailscale, the app opened anew.
    home(False); launch(); time.sleep(20)
    expect(not asks(), "tv: away, opening the app doesn't ask for Tailscale")
    if asks(): key("BACK", wait=2)
    page(); groups(); key("DPAD_CENTER", wait=2); pick("Check result", "Works"); pick("Country", "Egypt")
    key("BACK", wait=2); shoot("tv-9-away-filtered")
    go("DPAD_RIGHT", "NN | 1  Nile News"); key("DPAD_CENTER", wait=0); live("tv-9-away-live", "Works", away=True)
    expect(not asks(), "tv: away, playing a playlist channel doesn't ask for Tailscale")
    settings("tv")
    home(True)


OUT.mkdir(parents=True, exist_ok=True)
playlist_id = playlist()
failed = False
for run in (phone, tv):
    # Twice: a new emulator updates Google's services in its first minutes, which ends apps that use them.
    for last in (False, True):
        try:
            del wrong[:]
            run(playlist_id)
            failed = failed or bool(wrong)
            break
        except Exception as e:
            failed = failed or last
            print("FAILED", run.__name__, repr(e), getattr(e, "stderr", b""))
for png in sorted(OUT.glob("*.png")):
    jpg = png.with_suffix(".jpg")
    subprocess.run(["convert", str(png), "-resize", "1280x1280>", "-quality", "80", str(jpg)], check=True)
    data = base64.b64encode(jpg.read_bytes()).decode()
    for i in range(0, len(data), 3000): print(f"@@{png.stem} {data[i:i + 3000]}")
sys.exit(failed)
