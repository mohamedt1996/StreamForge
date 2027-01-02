"""A made-up TV that speaks docs/REMOTE.md and plays its films' first soundtrack on this computer's sound card, whose
own clock says exactly what is heard when: faketv.py <folder> <address of it for the phone> [port]"""
import hashlib, json, os, re, socket, struct, sys, threading, time, wave
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from phone import *
import numpy as np, sounddevice as sd
DIR, SITE, PORT = sys.argv[1], sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 47180
ID, pairs, phones = "fake-tv", {}, []

class Player:
    def __init__(s):
        s.noise = {n: wave.open("%s/n%d.wav" % (DIR, n)) for n in (1,)}; w = s.noise[1]; s.pcm = np.frombuffer(w.readframes(w.getnframes()), "<i2")
        s.lock = threading.Lock(); s.at = 0; s.on = False; s.film = 0; s.name = None; s.wait = 0; s.heard = None; s.turned = lambda: None
        s.out = sd.RawOutputStream(samplerate=48000, channels=1, dtype="int16", callback=s.fill, blocksize=4096, latency=0.3); s.out.start()
        print("TV sound: latency %.3f s, %s" % (s.out.latency, sd.query_devices(s.out.device)["name"]), flush=True)
    def fill(s, out, n, t, status):
        if status: print("TV sound gap", status, flush=True)
        with s.lock:
            if s.wait > 0: s.wait -= n
            if not s.on or s.wait > 0 or s.name is None: out[:] = bytes(2 * n); s.heard = None; return
            # Which moment of the film is heard when, by the sound card.
            s.heard = (t.outputBufferDacTime, s.at / 48000); part = s.pcm[s.at:s.at + n]; out[:] = (part // 3 * 1).astype("<i2").tobytes().ljust(2 * n, b"\0"); s.at += n
    def time(s):
        """ms of this computer, film seconds, rate"""
        a = time.monotonic(); card = s.out.time; b = time.monotonic(); now = (a + b) / 2
        with s.lock:
            if s.heard is None: return now * 1000, s.at / 48000, 0
            return now * 1000, s.heard[1] + card - s.heard[0], 1
    def go(s, to=None, on=None, name=None):
        with s.lock:
            if name is not None: s.name = name; s.film += 1; s.at = 0; s.on = True; s.wait = 24000
            if to is not None: s.at = int(max(0, min(to, 299)) * 48000); s.wait = 12000
            if on is not None: s.on = on
        threading.Thread(target=lambda: [(time.sleep(d), s.turned()) for d in (0.05, 0.4, 0.3)], daemon=True).start()
    def stop(s):
        with s.lock: s.name = None
tv = Player()
LANG = [("eng", "English"), ("fre", "French"), ("ara", "Arabic")]
def shares(): return tv.name is not None and not tv.name.endswith(".ts")
def state():
    o = {"t": "state", "tab": "home", "arrows": True, "kids": False, "clock": True}
    if tv.name:
        _, at, rate = tv.time(); sound = LANG if "hls" not in tv.name else [LANG[0], LANG[2]]
        o["player"] = {"title": tv.name, "live": False, "paused": not tv.on, "buffering": tv.on and not rate, "position": int(at), "duration": 300, "next": False, "shares": shares(), "file": tv.name,
                       "audio": [{"id": i + 1, "name": n, "on": i == 0, "lang": l} for i, (l, n) in enumerate(sound)],
                       "subtitles": [{"id": 1, "name": "English", "on": False, "lang": "eng", "text": True}, {"id": 2, "name": "Arabic", "on": False, "lang": "ara", "text": True}] if "film.m" in tv.name else []}
    return o
def clock(at=None):
    now, pos, rate = tv.time(); return {"t": "clock", "now": now, "position": pos, "rate": rate, "film": tv.film, **({"at": at} if at is not None else {})}
def turned():
    for l in list(phones):
        try: l.send(clock())
        except OSError: pass
tv.turned = turned

def pieces(path):
    """A Matroska file's head, and its clusters with their times in ms."""
    b = open(path, "rb").read()
    def num(i, keep):
        n = 9 - b[i].bit_length(); v = int.from_bytes(b[i:i + n], "big"); return (v if keep else v & ((1 << 7 * n) - 1)), i + n
    i = 0; head = b""; out = []
    while i < len(b):
        begin = i; id, i = num(i, True); size, i = num(i, False)
        if id == 0x18538067: head += b[begin:begin + 4] + b"\x01\xff\xff\xff\xff\xff\xff\xff"; continue
        if id in (0x1A45DFA3, 0x1549A966, 0x1654AE6B): head += b[begin:i + size]
        if id == 0x1F43B675:
            child, k = num(i, True); n, k = num(k, False)
            if child == 0xBF: child, k = num(k + n, True); n, k = num(k, False)  # a checksum comes first
            assert child == 0xE7; out.append((int.from_bytes(b[k:k + n], "big"), b[begin:i + size]))
        i += size
    return head, out
def lines(lang):
    t = lambda x: sum(float(p.replace(",", ".")) * 60 ** k for k, p in enumerate(reversed(x.split(":"))))
    return [(t(a), t(b), c) for a, b, c in re.findall(r"(\S+) --> (\S+)\n(.+)", open("%s/%s.srt" % (DIR, lang), encoding="utf-8").read())]

def feed(l, m, alive):
    film, n, at = tv.film, m["n"], m["at"]; ans = lambda **k: l.send({"t": "sound", "n": n, "film": film, "track": m["track"], **k})
    if m["film"] != film or not shares(): return ans(none=True)
    name = tv.name
    if "hls" in name: return ans(zero=1.458667, url=SITE + "/" + name, index=m["track"])
    ans(zero=0)
    if m["t"] == "read": todo = [(a, lambda a=a, b=b, c=c: l.send({"t": "line", "n": n, "start": a, "end": b, "text": c})) for a, b, c in lines(("en", "ar")[m["track"] - 1]) if b >= at]
    else:
        head, all = pieces("%s/%s.%d.mka" % (DIR, name, m["track"])); l.send(head, True); k = max([j for j, (t, _) in enumerate(all) if t / 1000 <= at] or [0])
        todo = [(t / 1000, lambda d=d: l.send(d, True)) for t, d in all[k:]]
    for t, send in todo:
        # As far as a TV has read ahead.
        while alive[0] and tv.film == film and t > tv.time()[1] + 30: time.sleep(0.1)
        if not alive[0]: return
        if tv.film != film: break
        send()
    if tv.film != film: ans(over=True)

def serve(c):
    c.setsockopt(6, 1, 1); l = Link.__new__(Link); l.c = c; c.settimeout(15); l.out = l.into = None; l.lock = threading.Lock(); alive = [True]
    try:
        m = l.read()
        if m["t"] == "who": return l.send({"t": "who", "v": 1, "id": ID, "name": "Test TV"})
        k, pub = fresh(); nonce = os.urandom(32)
        if m["t"] == "pair":
            l.send({"t": "pair", "v": 1, "id": ID, "name": "Test TV", "key": b64(pub), "nonce": b64(nonce)}); r = l.read(); key, pn = un(r, "key"), un(r, "nonce")
            assert hashlib.sha256(key + pn).digest() == un(m, "commit")
            pairs[m["id"]] = hkdf(ecdh(k, key), pn + nonce, "streamforge-remote-pair%s|%s" % (m["id"], ID)); time.sleep(1); l.send({"t": "allowed"}); time.sleep(1); return
        if m["id"] not in pairs: return l.send({"t": "unknown"})
        salt, mat = un(m, "nonce") + nonce, pairs[m["id"]] + ecdh(k, un(m, "key")); l.send({"t": "hello", "v": 1, "id": ID, "key": b64(pub), "nonce": b64(nonce)})
        l.out, l.into = [hkdf(mat, salt, "streamforge-remote-tv"), 0], [hkdf(mat, salt, "streamforge-remote-phone"), 0]; assert l.read()["t"] == "ready"
        sound = m.get("for") == "sound"; print("phone connected", "for sound" if sound else "", flush=True)
        if not sound:
            phones.append(l); last = [None]
            def push():
                while alive[0]:
                    s = state()
                    if s != last[0]: last[0] = s; l.send(s)
                    time.sleep(0.5)
            threading.Thread(target=push, daemon=True).start()
        mine = [False]
        while True:
            m = l.read(); t = m["t"]
            if t == "ping": l.send({"t": "pong"})
            elif t == "clock" and tv.name: l.send(clock(m["at"]))
            elif t == "play": tv.go(name=m["source"]["url"].split("8090/")[1]); print("play", tv.name, flush=True)
            elif t == "do":
                w, v = m["what"], m.get("value"); print("do", w, v, flush=True)
                if w == "toggle": tv.go(on=not tv.on)
                elif w == "seek": tv.go(to=v)
                elif w == "seekBy": tv.go(to=tv.time()[1] + v)
                elif w == "stop": tv.stop()
            elif t in ("hear", "read"): print(t, m["track"], "from %.1f" % m["at"], flush=True); mine[0] = False; mine = [True]; threading.Thread(target=lambda m=m, a=mine: quiet(lambda: feed(l, m, a)), daemon=True).start()
    except (EOFError, OSError) as e: print("phone gone", repr(e), flush=True)
    finally:
        alive[0] = False; phones.remove(l) if l in phones else None; c.close()
def quiet(f):
    try: f()
    except OSError: pass
s = socket.create_server(("0.0.0.0", PORT)); print("listening", flush=True)
while True: threading.Thread(target=serve, args=(s.accept()[0],), daemon=True).start()
