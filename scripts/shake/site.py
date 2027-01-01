"""The film's server: site.py <folder> <port>. Ranges; /count says what it sent."""
import sys, os, re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote
root, sent, asked = sys.argv[1], [0, 0], []
class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(s, *a): pass
    def do_GET(s):
        if s.path in ("/count", "/asked"):
            b = "\n".join(asked).encode() if s.path == "/asked" else ("%d requests, %.1f MB" % (sent[0], sent[1] / 1e6)).encode()
            s.send_response(200); s.send_header("Content-Length", str(len(b))); s.end_headers(); s.wfile.write(b); return
        p = os.path.join(root, unquote(s.path).lstrip("/").split("?")[0]); asked.append(s.path)
        if not os.path.isfile(p): s.send_response(404); s.send_header("Content-Length", "0"); s.end_headers(); return
        n = os.path.getsize(p); m = re.match(r"bytes=(\d+)-(\d*)", s.headers.get("Range", "")); a = int(m[1]) if m else 0; e = int(m[2]) if m and m[2] else n - 1
        sent[0] += 1; s.send_response(206 if m else 200)
        s.send_header("Content-Length", str(e - a + 1)); s.send_header("Accept-Ranges", "bytes")
        s.send_header("Content-Type", {"m3u8": "application/vnd.apple.mpegurl", "ts": "video/mp2t", "mp4": "video/mp4", "json": "application/json", "srt": "text/plain"}.get(p.split(".")[-1], "video/x-matroska"))
        if m: s.send_header("Content-Range", "bytes %d-%d/%d" % (a, e, n))
        s.end_headers()
        with open(p, "rb") as f:
            f.seek(a); left = e - a + 1
            try:
                while left > 0: d = f.read(min(left, 65536)); s.wfile.write(d); left -= len(d); sent[1] += len(d)
            except OSError: pass
ThreadingHTTPServer(("0.0.0.0", int(sys.argv[2])), H).serve_forever()
