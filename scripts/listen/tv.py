"""The real TV app in an emulator, with phones that listen: tv.py <folder of films> <address of them for the TV>"""
import glob, hashlib, json, os, pathlib, re, subprocess, sys, time, uuid, xml.etree.ElementTree as ET
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from phone import *
DIR, SITE = sys.argv[1:3]; PKG = "com.mohamedt.streamforge.debug"; wrong = []
def adb(*a, **k): return subprocess.run(["adb", *a], capture_output=True, **k).stdout
def say(ok, what): print("OK   " if ok else "WRONG", what, flush=True); ok or wrong.append(what)
def nodes():
    for _ in range(5):
        m = re.search(r"<\?xml.*</hierarchy>", adb("exec-out", "uiautomator", "dump", "/dev/tty").decode(errors="replace"), re.S)
        if m: return list(ET.fromstring(m.group(0)).iter("node"))
        time.sleep(1)
    return []
def tap(label, seconds=40):
    end = time.time() + seconds
    while time.time() < end:
        for n in nodes():
            if n.get("text") == label:
                a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); adb("shell", "input", "tap", str((a + c) // 2), str((b + d) // 2)); return True
        time.sleep(1)
    print("no", label, [n.get("text") for n in nodes() if n.get("text")][:40]); return False
def shot(name):
    open("/tmp/listen-%s.png" % name, "wb").write(adb("exec-out", "screencap", "-p"))
def count():
    import urllib.request; return urllib.request.urlopen("http://127.0.0.1:8090/count").read().decode()

if __name__ == "__main__":
    apk = (glob.glob("android/app/build/outputs/apk/tv/debug/*x86_64*.apk") + glob.glob("*.apk"))[0]
    print(adb("install", "-r", "-g", apk).decode().strip())
    adb("logcat", "-c"); adb("shell", "wm", "size", "1920x1080"); adb("shell", "wm", "density", "320")
    adb("shell", "settings", "put", "system", "user_rotation", "1"); adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1"); adb("forward", "tcp:47180", "tcp:47180"); time.sleep(12); shot("start")
    me = str(uuid.uuid4())
    def allow(code):
        time.sleep(2); shot("pair"); seen = " ".join(n.get("text") or "" for n in nodes())
        say(code[:3] in seen and code[3:] in seen, "the TV shows the phone's number"); tap("Allow")
    tvid, key = pair(me, allow); say(True, "paired")
    r = Remote(me, tvid, key); time.sleep(1); print(json.dumps(r.state)[:300])

    def play(name):
        r.l.send({"t": "play", "item": {"type": "other", "id": "bench:" + name, "title": name},
                  "source": {"id": name, "title": name, "provider": "Test", "url": SITE + "/" + name, "filename": name}})
    def packets(data, name):
        """Times and contents of a file's sound, as ffmpeg reads them."""
        p = "/tmp/" + name; open(p, "wb").write(data)
        out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "packet=pts_time,data_hash", "-show_data_hash", "md5", "-of", "csv=p=0", p], capture_output=True, text=True)
        return [(float(l.split(",")[0]), l.split(",")[1]) for l in out.stdout.splitlines() if "," in l], out.stderr[:300]
    def original(name, i):
        out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a:%d" % i, "-show_entries", "packet=pts_time,data_hash", "-show_data_hash", "md5", "-of", "csv=p=0", DIR + "/" + name], capture_output=True, text=True)
        return [(float(l.split(",")[0]), l.split(",")[1]) for l in out.stdout.splitlines() if "," in l]
    def check(l, name, i, at, zero, slack=0.1):
        time.sleep(1.5); got, err = packets(bytes(l.bytes), "got.mka"); want = {h: t for t, h in original(name, i)}
        if not got: return say(False, "%s track %d: nothing came (%d bytes) %s" % (name, i, len(l.bytes), err))
        known = [(t, want[h]) for t, h in got if h in want]; off = max((abs(t - w) for t, w in known), default=9)
        gaps = max((b[0] - a[0] for a, b in zip(got, got[1:])), default=0)
        say(len(known) >= len(got) - 1 and off < 0.002 and gaps < 0.1 and got[0][0] - zero <= at + slack,
            "%s track %d from %.1f: %d of %d packets as in the film, at most %.1f ms off, largest step %.0f ms, %.1f to %.1f s, %d kB" % (name, i, at, len(known), len(got), off * 1000, gaps * 1000, got[0][0], got[-1][0], len(l.bytes) // 1000))

    say(True, "site before: " + count())
    play("film.mkv"); p = r.until(lambda p: p.get("position", 0) >= 4 and not p.get("buffering"), 60); shot("film")
    print(json.dumps(p, ensure_ascii=False)[:900])
    say(p.get("shares") is True, "the TV can share film.mkv"); say([t.get("lang") for t in p["audio"]] in (["eng", "fre", "ara"], ["en", "fr", "ar"]), "languages of the soundtracks: %s" % [t.get("lang") for t in p["audio"]])
    say([bool(t.get("text")) for t in p["subtitles"]] == [True, True], "both subtitles can be read")
    f = r.film(); print("clock", f); t0 = time.monotonic()
    # Does the clock run evenly?
    time.sleep(3); g = r.film(); say(abs((g[2] - f[2]) - (time.monotonic() - t0)) < 0.08, "clock went %.3f s on in %.3f s, answers take %.1f ms" % (g[2] - f[2], time.monotonic() - t0, g[3]))

    even = []
    for _ in range(40): r.l.send({"t": "clock", "at": time.monotonic() * 1000}); time.sleep(0.25)
    for trip, ahead, m, got in r.clocks[-40:]: even.append((got / 1000, m["now"] / 1000 - m["position"] / (m["rate"] or 1), m["rate"]))
    print("when the film began, by each answer, in ms from the first:", [round((b - even[0][1]) * 1000) if q else "still" for _, b, q in even])
    l = Listen(me, tvid, key); before = r.film(); t0 = time.monotonic()
    a = l.ask("hear", before[0], p["audio"][1]["id"], before[2] - 1); took = time.monotonic() - t0
    say(a is not None and "zero" in a, "first phone: answer after %.1f s: %s" % (took, a)); after = r.film(); gone = time.monotonic() - t0
    say(after is not None and after[0] == before[0] and after[2] >= before[2] - 0.5, "the TV stood still for %.1f s in all" % (gone - (after[2] - before[2])))
    check(l, "film.mkv", 1, before[2] - 1, a.get("zero", 0), 1.1); shot("joined") # the film was opened anew where it was, not before
    l2 = Listen(me, tvid, key); f = r.film(); t0 = time.monotonic(); a = l2.ask("hear", f[0], p["audio"][2]["id"], f[2] - 1)
    say(a is not None and "zero" in a, "second phone: answer after %.2f s" % (time.monotonic() - t0)); g = r.film()
    say(abs((g[2] - f[2]) - (time.monotonic() - t0)) < 0.3, "the TV didn't stop for the second phone"); check(l2, "film.mkv", 2, f[2] - 1, a.get("zero", 0))
    a = l.ask("read", f[0], p["subtitles"][1]["id"], f[2]); time.sleep(3); print(json.dumps(l.lines[:3], ensure_ascii=False))
    say(len(l.lines) > 5 and "السطر" in l.lines[0]["text"] and abs((l.lines[0]["start"] - 3) % 4) < 0.01, "%d lines of Arabic subtitles came" % len(l.lines))
    r.pushed.clear(); r.ask(2); r.l.send({"t": "do", "what": "seek", "value": 180}); time.sleep(3); f = r.film()
    say(f and 178 < f[2] < 190 and len(r.pushed) > 0, "jump to 180: at %.1f, told unasked %d times" % (f[2], len(r.pushed)))
    a = l.ask("hear", f[0], p["audio"][0]["id"], f[2] - 1); say(a is not None and "zero" in a, "after the jump: " + str(a)); check(l, "film.mkv", 0, f[2] - 1, a.get("zero", 0))
    r.l.send({"t": "do", "what": "pause"}); time.sleep(1); f = r.film(); say(f[1] == 0, "paused: rate %s" % f[1]); r.l.send({"t": "do", "what": "play"}); time.sleep(1); say(r.film()[1] == 1, "goes on")
    print(count())
    for name, kind in (("film.mp4", "here"), ("hls/master.m3u8", "there"), ("film.ts", "none"), ("film.mkv", "here")):
        old = r.film()[0]; play(name); time.sleep(2)
        try: p = r.until(lambda p: p.get("title") == name and p.get("position", 0) >= 3 and not p.get("buffering"), 60)
        except TimeoutError as e: say(False, name + " doesn't play: " + str(e)); continue
        say(l.over or kind != "here" or name == "film.mkv", name + ": the phone heard that the last film is over: %s" % l.over)
        f = r.film(); t0 = time.monotonic(); i = 1; a = l.ask("hear", f[0], p["audio"][i]["id"], f[2] - 1); print(name, "new film", f[0] != old, "shares", p.get("shares"), "answer", a, "after %.2f s" % (time.monotonic() - t0))
        if kind == "here": say(a and "zero" in a, name + ": shared"); check(l, name, i, f[2] - 1, (a or {}).get("zero", 0))
        elif kind == "there": say(a and "url" in a and a.get("index") == 2, name + ": the phone opens it itself")
        else: say(a and a.get("none") is True and not p.get("shares"), name + ": the TV says that it can't")
    shot("end"); print(count())
    print(adb("logcat", "-d").decode(errors="replace").count("FATAL EXCEPTION"), "crashes")
    for line in adb("logcat", "-d").decode(errors="replace").splitlines():
        if "FATAL" in line or "AndroidRuntime" in line: print(line)
    print("%d wrong" % len(wrong), *wrong, sep="\n"); sys.exit(1 if wrong else 0)
