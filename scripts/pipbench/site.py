"""Slow film, a channel that allows one connection, HLS, and a file whose name lies. usage: site.py <clips> <port>"""
import http.server, os, socketserver, sys, threading, time
ROOT, PORT = sys.argv[1], int(sys.argv[2]); LOCK, LIVE = threading.Lock(), [0]
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): print(time.strftime("%H:%M:%S"), self.path, *a[1:2], flush=True)
    def do_GET(self):
        p = self.path.split("?")[0]
        if p == "/one.ts":
            with LOCK:
                busy = LIVE[0] > 0
                if not busy: LIVE[0] += 1
            if busy: self.send_response(403); self.send_header("Content-Length", "0"); self.end_headers(); return
            try:
                self.send_response(200); self.send_header("Content-Type", "video/mp2t"); self.send_header("Connection", "close"); self.end_headers()
                d = open(ROOT + "/live.ts", "rb").read(); step = len(d) // 1200  # 120 s long, sent at that speed after 3 s at once
                for i in range(0, len(d), step): self.wfile.write(d[i:i + step]); (i // step > 30) and time.sleep(.1)
            except OSError: pass
            finally:
                with LOCK: LIVE[0] -= 1
            self.close_connection = True; return
        f = ROOT + ("/film.mkv" if p in ("/slow.mkv", "/lies.mp4") else p); 
        if not os.path.isfile(f): self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers(); return
        n = os.path.getsize(f); a, b = 0, n - 1; r = self.headers.get("Range")
        if r: x, y = r.split("=")[1].split("-"); a = int(x); b = min(int(y) if y else b, n - 1)
        if p == "/slow.mkv": time.sleep(2.5)  # like a torrent that looks for the piece, for every request
        try:
            self.send_response(206 if r else 200); self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Length", str(b - a + 1))
            if r: self.send_header("Content-Range", f"bytes {a}-{b}/{n}")
            self.send_header("Content-Type", {"m3u8": "application/vnd.apple.mpegurl", "ts": "video/mp2t", "mp4": "video/mp4"}.get(p.rsplit(".")[-1], "video/x-matroska")); self.end_headers()
            with open(f, "rb") as h:
                h.seek(a); left = b - a + 1
                while left > 0:
                    d = h.read(min(65536, left)); self.wfile.write(d); left -= len(d); p == "/slow.mkv" and time.sleep(len(d) / 850000)
        except OSError: pass
class S(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    def server_bind(self): socketserver.TCPServer.server_bind(self); self.server_name, self.server_port = "bench", PORT
S(("0.0.0.0", PORT), H).serve_forever()
