"""The device's normal DNS (port 53) and a torrent tracker (port 8098), both writing down who asks.
Names in MINE only lead to the test site here: Control D blocks the first and doesn't know the other two."""
import socket, socketserver, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
site, upstream = sys.argv[1], sys.argv[2]
MINE = {"doubleclick.net", "film.sfbench.example.com", "tracker.sfbench.example.com"}
log = open("/tmp/net.log", "w", buffering=1)
def note(*a): print(f"{time.time():.1f}", *a, file=log)
def question(q):
    i, parts = 12, []
    while q[i]: parts.append(q[i + 1:i + 1 + q[i]].decode("latin1")); i += q[i] + 1
    return ".".join(parts).lower(), int.from_bytes(q[i + 1:i + 3], "big"), i + 5
def answer(q):
    name, kind, end = question(q)
    note("dns", name, kind)
    if name in MINE:
        rr = b"\xc0\x0c\0\x01\0\x01\0\0\0\x01\0\x04" + socket.inet_aton(site) if kind == 1 else b""
        return q[:2] + b"\x81\x80\0\x01" + (b"\0\x01" if rr else b"\0\0") + b"\0\0\0\0" + q[12:end] + rr
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.settimeout(4)
    try: s.sendto(q, (upstream, 53)); return s.recv(4096)
    except OSError: return None
    finally: s.close()
class U(socketserver.BaseRequestHandler):
    def handle(self):
        a = answer(self.request[0])
        if a: self.request[1].sendto(a, self.client_address)
class T(socketserver.StreamRequestHandler):
    def handle(self):
        while (n := self.rfile.read(2)):
            a = answer(self.rfile.read(int.from_bytes(n, "big")))
            if a: self.wfile.write(len(a).to_bytes(2, "big") + a)
class Tracker(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        note("tracker", self.headers.get("Host"), self.path.split("?")[0])
        body = b"d8:intervali60e5:peers0:e"
        self.send_response(200); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
socketserver.ThreadingUDPServer.allow_reuse_address = socketserver.ThreadingTCPServer.allow_reuse_address = True
for s in (socketserver.ThreadingUDPServer(("0.0.0.0", 53), U), socketserver.ThreadingTCPServer(("0.0.0.0", 53), T), ThreadingHTTPServer(("0.0.0.0", 8098), Tracker)):
    s.daemon_threads = True
    threading.Thread(target=s.serve_forever, daemon=True).start()
note("up"); threading.Event().wait()
