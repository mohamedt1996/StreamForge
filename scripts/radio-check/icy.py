#!/usr/bin/env python3
"""A radio station of its own for the bench: endless MP3 with titles. /utf8, /old (Arabic in the old Windows alphabet),
/latin, /emoji say their titles that way, once and then only on a change, as stations do; /repeat says it every second. /cut drops every listener and refuses for 8 seconds. /seen: seconds sent per path."""
import json, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# Silence: MPEG 1 layer III frames of 24 ms, 128 kbps at 48 kHz, with nothing in them.
MP3 = (b"\xff\xfb\x94\x00" + b"\0" * 380) * 1250
RATE = 16000 # bytes a second: 128 kbps
TITLES = {"/repeat": b"Repeat - Song", "/utf8": "عمرو دياب - تملي معاك".encode(), "/old": "عمرو دياب - تملي معاك".encode("cp1256"), "/latin": "Beyoncé - Déjà vu".encode("cp1252"), "/emoji": "Party 🎉 - Song".encode()}
cut = 0.0
refuse = 0.0
seen = {}


class Station(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        global cut, refuse
        if self.path == "/seen" or self.path == "/cut":
            if self.path == "/cut": cut = time.time(); refuse = cut + 8
            body = json.dumps(seen).encode()
            self.send_response(200); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body); return
        if time.time() < refuse: self.send_error(503); return
        title = TITLES.get(self.path)
        icy = title is not None and self.headers.get("Icy-MetaData") == "1"
        self.send_response(200); self.send_header("Content-Type", "audio/mpeg"); self.send_header("icy-name", "Bench")
        if icy: self.send_header("icy-metaint", str(RATE))
        self.end_headers()
        meta = b"StreamTitle='" + (title or b"") + b"';"
        meta += b"\0" * (-len(meta) % 16)
        begin, sent, pos = time.time(), 0, 0
        try:
            while cut < begin:
                block = (MP3 + MP3)[pos:pos + RATE]; pos = (pos + RATE) % len(MP3)
                say = bytes([len(meta) // 16]) + meta if sent == 0 or self.path == "/repeat" else b"\0"
                self.wfile.write(block + (say if icy else b"")); sent += 1
                seen[self.path] = seen.get(self.path, 0) + 1
                ahead = sent - 4 - (time.time() - begin)
                if ahead > 0: time.sleep(ahead)
        except OSError: pass
        self.close_connection = True


ThreadingHTTPServer(("0.0.0.0", 8486), Station).serve_forever()
