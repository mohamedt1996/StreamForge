"""The real TV app and the real Android phone app in two emulators, and a phone made of Python: app.py <films> <their address for the TV>"""
import glob, json, os, pathlib, re, statistics, subprocess, sys, time, uuid, xml.etree.ElementTree as ET
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from phone import *
DIR, SITE = sys.argv[1:3]; PKG = "com.mohamedt.streamforge.debug"; TV, PHONE = "emulator-5554", "emulator-5556"; ALONE = bool(os.environ.get("ALONE")); ABI = os.environ.get("ABI", "x86_64"); wrong = []
def adb(d, *a, **k): return subprocess.run(["adb", "-s", d, *a], capture_output=True, **k).stdout
def say(ok, what): print("OK   " if ok else "WRONG", what, flush=True); ok or wrong.append(what); return ok
def nodes(d):
    for _ in range(5):
        m = re.search(r"<\?xml.*</hierarchy>", adb(d, "exec-out", "uiautomator", "dump", "/dev/tty").decode(errors="replace"), re.S)
        if m: return list(ET.fromstring(m.group(0)).iter("node"))
        time.sleep(1)
    return []
def texts(d): return [n.get("text") for n in nodes(d) if n.get("text")]
def tap(d, label, seconds=40, scroll=False):
    end = time.time() + seconds
    while time.time() < end:
        for n in nodes(d):
            if n.get("text") == label:
                a, b, c, e = map(int, re.findall(r"\d+", n.get("bounds")))
                if e - b > 8: adb(d, "shell", "input", "tap", str((a + c) // 2), str((b + e) // 2)); return True
        if scroll: adb(d, "shell", "input", "swipe", "500", "1700", "500", "900", "300")
        time.sleep(1)
    print("no", label, texts(d)[:40]); return False
def shot(d, name): open("/tmp/shake-%s.png" % name, "wb").write(adb(d, "exec-out", "screencap", "-p"))
def cpu(d):
    """Seconds of processor time the app has used, in all and by thread name."""
    pid = adb(d, "shell", "pidof", PKG).decode().split()[0]; out = {}
    for l in adb(d, "shell", "cat /proc/%s/task/*/stat" % pid).decode(errors="replace").splitlines():
        m = re.match(r"\d+ \((.*)\) \S (.*)", l)
        if m: f = m[2].split(); out[m[1]] = out.get(m[1], 0) + (int(f[10]) + int(f[11])) / 100
    return sum(out.values()), out
def ahead_of(d):
    """What the emulator's wall clock shows when the host's monotonic clock shows 0, in s."""
    best = None
    for _ in range(12):
        a = time.monotonic(); t = float(adb(d, "shell", "date +%s.%N").decode()); b = time.monotonic()
        if best is None or b - a < best[0]: best = (b - a, t - (a + b) / 2)
    return best
def plays(d): return [l.strip()[:200] for l in adb(d, "shell", "dumpsys", "audio").decode(errors="replace").splitlines() if "AudioPlaybackConfiguration" in l and "state:started" in l]

tv_apk = glob.glob("apk/**/*tv*%s*.apk" % ABI, recursive=True)[0]; phone_apk = glob.glob("apk/**/*mobile*x86_64*.apk", recursive=True)[0]
for d, apk in ((TV, tv_apk), (PHONE, phone_apk))[:1 if ALONE else 2]: print(d, adb(d, "install", "-r", "-g", apk).decode().strip()); adb(d, "logcat", "-c"); adb(d, "shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
adb(TV, "shell", "wm", "size", "1280x720"); adb(TV, "shell", "wm", "density", "213"); adb(TV, "shell", "settings", "put", "system", "user_rotation", "1")
adb(TV, "shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1"); adb(TV, "forward", "tcp:47180", "tcp:47180"); time.sleep(12); shot(TV, "tv-start")
me = str(uuid.uuid4()); tvid, key = pair(me, lambda code: (time.sleep(2), tap(TV, "Allow"))); r = Remote(me, tvid, key); time.sleep(1)
say(r.state.get("shake") is True, "the TV says that it can find big moments: %s" % r.state.get("shake"))

def steady(name, turns):
    """Does the film run as smoothly and cheaply while it is measured?"""
    play(name, " steady"); time.sleep(3)
    for on in turns:
        r.l.send({"t": "shake", "on": on}); time.sleep(4); a, ta = cpu(TV); t0 = time.monotonic(); p0 = r.film()[2]; t1 = time.monotonic(); time.sleep(12); p1 = r.film()[2]; t2 = time.monotonic(); b, tb = cpu(TV)
        top = sorted(((round(tb[k] - ta.get(k, 0), 2), k) for k in tb), reverse=True)[:6]
        print("STEADY %s %-9s plays at %.1f %% of its speed, the TV app takes %.1f %% of a core %s" % (name, "measured" if on else "as before", 100 * (p1 - p0) / (t2 - t1), 100 * (b - a) / (time.monotonic() - t0), top))
    r.l.send({"t": "shake", "on": False}); r.l.send({"t": "do", "what": "stop"}); time.sleep(3)

def play(name, tag=""):
    r.l.send({"t": "play", "item": {"type": "other", "id": "bench:" + name + tag, "title": name},
              "source": {"id": name, "title": name, "provider": "Test", "url": SITE + "/" + name, "filename": name}})
    p = r.until(lambda p: p.get("title") == name and not p.get("buffering") and p.get("duration", 0) > 0, 90); time.sleep(4); p = r.state.get("player") or p
    if p.get("paused"): print("PAUSED at its start:", name); r.l.send({"t": "do", "what": "play"})
    return r.until(lambda p: p.get("title") == name and p.get("position", 0) >= 2 and not p.get("buffering"), 90)
def expected(name):
    from feat import feats
    from pulse import Pulse
    import numpy as np
    f = np.maximum(feats(DIR + "/" + name), -120); low = 10 * np.log10(10 ** (f[:, 0] / 10) + 10 ** (f[:, 3] / 10) + 1e-12); step = 960 / (44100 if name.endswith("mp4") else 48000)
    p = Pulse(); on = [p.feed(i * step, float(l), float(b), float(m)) for i, (l, b, m) in enumerate(zip(low, f[:, 1], f[:, 2]))]
    return [(a, b) for a, b, *_ in p.events], step, [(x or 0) > 0 for x in on]
def clock():
    """Host's monotonic s, and the same at film second 0 (while it plays)."""
    f = r.film(); t = time.monotonic(); return t, t - f[2]
def nearest(zeros, t): return min(zeros, key=lambda z: abs(z[0] - t))[1]

def follow(name, begin, length):
    """Collects a film's shakes and compares them with what the judge says about the same sound."""
    r.shakes.clear(); zeros = [clock()]; end = time.time() + length - begin - 6
    while time.time() < end: time.sleep(1); zeros.append(clock())
    got = [(t / 1000, m) for t, m in r.shakes]; steps = sorted(abs(b[1] - a[1]) for a, b in zip(zeros, zeros[1:]))
    print(name, "from %.0f s, the film stood still for %.0f ms in all, middle step between two looks %.1f ms" % (begin, 1000 * (zeros[-1][1] - zeros[0][1]), 1000 * statistics.median(steps)), "messages", len(got), json.dumps([m for _, m in got[:2]]))
    lead = sorted(m["at"] - (t - nearest(zeros, t)) for t, m in got)
    if say(len(got) > 1, "messages came"): say(lead[len(lead) // 5] > 0.25, "messages come before the sound: %.0f to %.0f ms, middle %.0f" % (1000 * lead[0], 1000 * lead[-1], 1000 * statistics.median(lead)))
    want, step, _ = expected(name); mine = [(m["at"], m["at"] + m["step"] * len(m["power"])) for _, m in got]
    start = begin + 12; stop = length - 8; w = [e for e in want if e[0] > start and e[1] - e[0] > 0.15 and e[1] < stop]
    missed = [e for e in w if not any(a < e[1] + 0.1 and b > e[0] - 0.1 for a, b in mine)]; extra = [a for a in mine if a[0] > start and not any(a[0] < e[1] + 0.3 and a[1] > e[0] - 0.3 for e in want)]
    say(len(w) > 0 and len(missed) <= max(1, len(w) // 10) and len(extra) <= max(1, len(mine) // 10), "%s: %d moments, %d not found on the TV %s, %d of %d pieces elsewhere %s" % (name, len(w), len(missed), missed[:5], len(extra), len(mine), extra[:5]))
    return zeros, got

if not ALONE:
    # The phone app pairs with the same TV.
    adb(PHONE, "shell", "am", "start", "-n", PKG + "/com.mohamedt.streamforge.MainActivity", "--es", "tv", "10.0.2.2"); time.sleep(8)
    say(tap(PHONE, "Yes, it's the same", 60), "the phone app reached the TV"); say(tap(TV, "Allow"), "the TV asks"); time.sleep(3)
    shot(PHONE, "phone-remote"); say(tap(PHONE, "Strong", 60, scroll=True), "the phone app has the setting"); time.sleep(0.4); shot(PHONE, "phone-strong")
    print("vibrator", adb(PHONE, "shell", "dumpsys", "vibrator_manager").decode(errors="replace")[:1500])

p = play("film.mkv"); print(json.dumps(p)[:400]); ALONE or adb(PHONE, "shell", "input", "tap", "500", "300")
# The phone app already wants to shake: off for a comparison of the work.
if ALONE:
    time.sleep(3); a, ta = cpu(TV); t0 = time.time(); time.sleep(15); b, tb = cpu(TV); idle = (b - a) / (time.time() - t0)
r.l.send({"t": "shake", "on": True})
if ALONE:
    time.sleep(3); a, ta = cpu(TV); t0 = time.time(); time.sleep(15); b, tb = cpu(TV); busy = (b - a) / (time.time() - t0)
    print("busiest threads while measuring", sorted(((round(tb[k] - ta.get(k, 0), 2), k) for k in tb), reverse=True)[:12])
    print("CPU of the TV app: %.1f %% of a core before, %.1f %% while measuring" % (100 * idle, 100 * busy)); say(busy - idle < 0.25, "measuring costs %.1f %% of a core here" % (100 * (busy - idle)))
zeros, got = follow("film.mkv", r.film()[2], 150); ALONE or shot(PHONE, "phone-dark"); shot(TV, "tv-film")

if not ALONE:
    # When did the phone app vibrate?
    dump = adb(PHONE, "shell", "dumpsys", "vibrator_manager").decode(errors="replace"); open("/tmp/shake-vibrator.txt", "w").write(dump)
    trip, offset = ahead_of(PHONE); year = time.gmtime().tm_year; starts = []
    for l in dump.splitlines():
        if PKG not in l: continue
        m = re.search(r"startTime: (\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})", l)
        if m:
            import calendar; base, ms = m[1].split("."); starts.append(calendar.timegm(time.strptime("%d-%s" % (year, base), "%Y-%m-%d %H:%M:%S")) + int(ms) / 1000)
    print("vibrations in the phone's log", len(starts)); zone = adb(PHONE, "shell", "date +%z").decode().strip(); print("zone", zone, "clock known to %.0f ms" % (500 * trip))
    when = sorted(set(round(s - offset - nearest(zeros, s - offset), 3) for s in starts)); ats = [m["at"] for _, m in got]
    off = [min((w - a for a in ats), key=abs) for w in when if any(abs(w - a) < 0.3 for a in ats)]
    if say(len(off) >= 5, "%d of %d vibrations belong to a piece" % (len(off), len(when))): say(abs(statistics.median(off)) < 0.04, "the phone vibrates %.0f ms after the film's moment (middle), %.0f to %.0f" % (1000 * statistics.median(off), 1000 * min(off), 1000 * max(off)))
    print("\n".join(l.strip()[:260] for l in dump.splitlines() if PKG in l)[:1500])

time.sleep(3); print("before the next film", json.dumps(r.state.get("player"))[:200]); p = play("film.mp4"); time.sleep(6); r.shakes.clear(); zeros, got = follow("film.mp4", r.film()[2], 60)
p = play("film.mkv"); r.l.send({"t": "do", "what": "seek", "value": 26}); time.sleep(6); r.l.send({"t": "do", "what": "pause"}); time.sleep(2); r.shakes.clear(); time.sleep(5); say(len(r.shakes) == 0, "paused: nothing is sent"); print("audio", plays(TV))
r.l.send({"t": "do", "what": "play"}); time.sleep(3); say(len(plays(TV)) > 0, "sound plays with the measuring on"); r.l.send({"t": "do", "what": "stop"}); time.sleep(2)

# All of it at once: a subtitle that comes late, shaking, the next episode loaded early, and a phone that listens.
def told():
    l = [l.split("TOGETHER: ", 1)[1] for l in adb(TV, "logcat", "-d", "-s", "TOGETHER").decode(errors="replace").splitlines() if "TOGETHER: " in l]; return [json.loads(x) for x in l if x.startswith("{")]
def start(*extra):
    adb(TV, "shell", "am", "force-stop", PKG); adb(TV, "shell", "am", "start", "-n", PKG + "/com.mohamedt.streamforge.MainActivity", *extra); time.sleep(10); r = Remote(me, tvid, key); time.sleep(1); return r
def asked(): import urllib.request; return urllib.request.urlopen("http://127.0.0.1:8090/asked").read().decode().split("\n")
try:
    r.l.send({"t": "shake", "on": False}); r = start("--es", "together", SITE); r.l.send({"t": "shake", "on": True})
    end = time.time() + 170
    while time.time() < end and not any(abs(x["delay"]) > 0.5 for x in told()): time.sleep(3)
    t = told(); print("together:", t[-1] if t else adb(TV, "logcat", "-d", "-s", "TOGETHER").decode()[-1500:])
    moved = [x for x in t if abs(x["delay"]) > 0.5]; say(bool(moved) and abs(moved[-1]["delay"] + 3.7) < 0.6, "the late subtitle was lined up while the sound is measured: %s" % (moved[-1:] or t[-1:]))
    begin = len(asked()); r.l.send({"t": "do", "what": "seek", "value": 262}); end = time.time() + 90
    while time.time() < end and told()[-1]["ep"] != 2: time.sleep(0.5)
    early = [x for x in asked()[begin:] if x.endswith("film.mkv")]; time.sleep(6); t = told(); two = [i for i, x in enumerate(t) if x["ep"] == 2]; go = [i for i in two if t[i]["started"] and not t[i]["waits"] and not t[i]["paused"]]
    last = [i for i, x in enumerate(t) if x["ep"] == 1 and not x["paused"] and x["at"] < x["of"] - 300]
    say(len(early) > 0, "the next episode was opened before it was due: %s" % early); say(bool(go) and (go[0] - last[-1]) * 0.25 < 8, "the next episode follows by itself after about %.1f s" % ((go[0] - last[-1]) * 0.25 if go else -1)); print(t[-1])
    say(len(plays(TV)) > 0, "the next episode has sound"); follow("film.mkv", r.film()[2], 90)
    from phone import Listen
    n, _, at, _ = r.film(); l = Listen(me, tvid, key); got = l.ask("hear", n, r.state["player"]["audio"][0]["id"], at); r.shakes.clear(); time.sleep(20); f = r.film()
    say(bool(got) and len(l.bytes) > 50000, "a phone hears it: %s, %d bytes" % (json.dumps(got)[:200], len(l.bytes))); say(f is not None and f[1] > 0 and len(r.shakes) > 0, "and the other still shakes: %d messages, film %s" % (len(r.shakes), f))
except Exception as e: import traceback; traceback.print_exc(); say(False, "together: %r" % e)
shot(TV, "tv-together")

# Night mode: a film that starts with it on needs its filters in the player library.
r = start("--ez", "night", "true"); play("film.mkv"); time.sleep(4); n = plays(TV); say(len(n) > 0, "a film started with Night mode on has sound: %s" % n[:1]); shot(TV, "tv-night")
for d in (TV,) if ALONE else (TV, PHONE):
    log = adb(d, "logcat", "-d").decode(errors="replace"); died = log.count("Process: " + PKG); say(died == 0, "%s: the app crashed %d times" % (d, died))
    print("\n".join([l for l in log.splitlines() if "AndroidRuntime" in l][:30]))
print("%d wrong" % len(wrong), *wrong, sep="\n"); sys.exit(1 if wrong else 0)
