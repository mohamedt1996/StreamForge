"""A phone that speaks docs/REMOTE.md, for trying the real TV app."""
import base64, hashlib, json, os, socket, struct, threading, time
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

b64 = lambda b: base64.b64encode(b).decode()
un = lambda o, k: base64.b64decode(o[k])
def hkdf(secret, salt, info): return HKDF(hashes.SHA256(), 32, salt, info.encode()).derive(secret)
def fresh():
    k = ec.generate_private_key(ec.SECP256R1())
    return k, k.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)
def ecdh(k, theirs): return k.exchange(ec.ECDH(), ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), theirs))

class Link:
    def __init__(s, at=("127.0.0.1", 47180)):
        s.c = socket.create_connection(at, 10); s.c.setsockopt(6, 1, 1); s.c.settimeout(15); s.out = s.into = None; s.lock = threading.Lock()
    def send(s, m):
        with s.lock:
            b = json.dumps(m).encode()
            if s.out: b = AESGCM(s.out[0]).encrypt(struct.pack(">IQ", 0, s.out[1]), b, None); s.out[1] += 1
            s.c.sendall(struct.pack(">I", len(b)) + b)
    def exactly(s, n):
        b = bytearray()
        while len(b) < n:
            d = s.c.recv(n - len(b))
            if not d: raise EOFError
            b += d
        return bytes(b)
    def read(s):
        b = s.exactly(struct.unpack(">I", s.exactly(4))[0])
        if s.into: b = AESGCM(s.into[0]).decrypt(struct.pack(">IQ", 0, s.into[1]), b, None); s.into[1] += 1
        return b[1:] if b[0] == 1 else json.loads(b)

def pair(me, allow, at=("127.0.0.1", 47180)):
    l = Link(at); k, pub = fresh(); nonce = os.urandom(32)
    l.send({"t": "pair", "v": 1, "id": me, "name": "Test phone", "commit": b64(hashlib.sha256(pub + nonce).digest())})
    a = l.read(); tv, tn = un(a, "key"), un(a, "nonce")
    l.send({"t": "reveal", "key": b64(pub), "nonce": b64(nonce)})
    code = "%06d" % (struct.unpack(">I", hashlib.sha256(b"streamforge-remote-code" + pub + tv + nonce + tn).digest()[:4])[0] % 1000000)
    l.c.settimeout(60); threading.Thread(target=allow, args=(code,), daemon=True).start()
    got = l.read(); assert got["t"] == "allowed", got
    return a["id"], hkdf(ecdh(k, tv), nonce + tn, "streamforge-remote-pair%s|%s" % (me, a["id"]))

def hello(me, tvid, key, purpose=None, at=("127.0.0.1", 47180)):
    l = Link(at); k, pub = fresh(); nonce = os.urandom(32)
    l.send({"t": "hello", "v": 1, "id": me, "key": b64(pub), "nonce": b64(nonce), **({"for": purpose} if purpose else {})})
    a = l.read(); assert a["t"] == "hello", a
    salt, m = nonce + un(a, "nonce"), key + ecdh(k, un(a, "key"))
    l.out, l.into = [hkdf(m, salt, "streamforge-remote-phone"), 0], [hkdf(m, salt, "streamforge-remote-tv"), 0]
    l.send({"t": "ready"})
    return l

class Remote:
    """The remote's connection: keeps the state and the clock."""
    def __init__(s, *who, at=("127.0.0.1", 47180)):
        s.l = hello(*who, at=at); s.state = {}; s.clocks = []; s.notes = []; s.pushed = []; s.shakes = []
        threading.Thread(target=s.run, daemon=True).start(); threading.Thread(target=s.ping, daemon=True).start()
    def run(s):
        try:
            while True:
                m = s.l.read(); now = time.monotonic() * 1000
                if m["t"] == "state": s.state = m
                elif m["t"] == "note": s.notes.append(m["text"]); print("NOTE", m["text"], flush=True)
                elif m["t"] == "shake": s.shakes.append((now, m))
                elif m["t"] == "clock":
                    if "at" in m: s.clocks.append((now - m["at"], m["now"] - (now + m["at"]) / 2, m, now))
                    else: s.pushed.append((now, m))
        except Exception as e: print("remote ended", repr(e), flush=True)
    def ping(s):
        while True: time.sleep(5); s.l.send({"t": "ping"})
    def ask(s, n=8):
        begin = len(s.clocks)
        for _ in range(n): s.l.send({"t": "clock", "at": time.monotonic() * 1000}); time.sleep(0.1)
        time.sleep(0.3); return s.clocks[begin:]
    def film(s):
        """Number, rate and position now."""
        got = s.ask()
        if not got: return None
        trip, ahead, m, _ = min(got, key=lambda g: g[0])
        return m["film"], m["rate"], m["position"] + (time.monotonic() * 1000 + ahead - m["now"]) / 1000 * m["rate"], trip
    def until(s, what, seconds=40):
        end = time.time() + seconds
        while time.time() < end:
            if what(s.state.get("player") or {}): return s.state["player"]
            time.sleep(0.1)
        raise TimeoutError("state: " + json.dumps(s.state)[:600])

class Listen:
    """The sound's connection: one question at a time."""
    def __init__(s, *who, at=("127.0.0.1", 47180)):
        s.l = hello(*who, purpose="sound", at=at); s.n = 0; s.answer = None; s.bytes = bytearray(); s.lines = []; s.over = False; s.first = None
        threading.Thread(target=s.run, daemon=True).start(); threading.Thread(target=s.ping, daemon=True).start()
    def run(s):
        mine = False
        try:
            while True:
                m = s.l.read()
                if isinstance(m, bytes):
                    if mine:
                        if s.first is None: s.first = time.monotonic()
                        s.bytes += m
                elif m["t"] == "sound":
                    mine = m["n"] == s.n
                    if mine and m.get("over"): s.over = True
                    elif mine: s.answer = m
                elif m["t"] == "line" and m["n"] == s.n: s.lines.append(m)
        except Exception as e: print("sound ended", repr(e), flush=True)
    def ping(s):
        while True: time.sleep(5); s.l.send({"t": "ping"})
    def ask(s, t, film, track, at, wait=40):
        s.n += 1; s.answer = None; s.bytes = bytearray(); s.lines = []; s.over = False; s.first = None; s.asked = time.monotonic()
        s.l.send({"t": t, "n": s.n, "film": film, "track": track, "at": at})
        end = time.time() + wait
        while s.answer is None and time.time() < end: time.sleep(0.02)
        return s.answer
