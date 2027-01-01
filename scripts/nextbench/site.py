"""The bench's addon and film host: answers slowly like real ones, and notes what was asked for.
usage: site.py <dir with the clips> <port> <address the app reaches it at> <file with the torrents' hashes>"""
import http.server, json, os, socketserver, sys, threading, time
ROOT, PORT, SELF, HASHES = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
ADDON_WAIT, FIRST_BYTE, KBPS = 3.0, 0.3, 30000
LOG, ASKED = [], {}
FILES = {1: "pack/Show.S01E01.mkv", 2: "pack/Show.S01E02.mkv"}
def hashes(): return dict(reversed(l.split()[:2]) for l in open(HASHES) if l.strip())
def torrent(name, index, group):
    return {"name": "Bench", "title": name + " 1080p", "infoHash": hashes()[name], "fileIdx": index, "sources": ["tracker:http://127.0.0.1:7201/announce"],
            "behaviorHints": {"bingeGroup": group}}
def streams(show, ep):
    ASKED[(show, ep)] = n = ASKED.get((show, ep), 0) + 1
    web = {"name": "Bench", "title": "web 1080p", "url": f"{SELF}/video/{show}/{ep}/{n}.mkv", "behaviorHints": {"bingeGroup": "web", "proxyHeaders": {"request": {"X-Bench": f"{show}-{ep}"}}}}
    if show.startswith("tt2"): return [torrent("pack", ep - 1, "pack")]
    if show.startswith("tt3"): return [torrent("pack", 0, "t") if ep == 1 else torrent("Show.S01E03.mkv", 0, "t")]
    if show.startswith("tt4"): return [web] if ep == 1 else [torrent("Show.S01E03.mkv", 0, "t")]
    return [web]
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def do_GET(self):
        p = self.path.split("?")[0]
        if p == "/clear": LOG.clear(); return self.say({})
        if p == "/log": return self.say([dict(e, ago=round(time.time() - e["t"], 2)) for e in LOG])
        e = {"t": time.time(), "path": p, "header": self.headers.get("X-Bench"), "sent": 0}; LOG.append(e)
        if p == "/addon/manifest.json":
            return self.say({"id": "bench", "version": "1", "name": "Bench", "description": "", "types": ["series"], "catalogs": [], "resources": [{"name": "stream", "types": ["series"], "idPrefixes": ["tt"]}]})
        if p.startswith("/addon/stream/series/"):
            show, _, ep = p.split("/")[-1].removesuffix(".json").replace("%3A", ":").split(":")
            time.sleep(ADDON_WAIT); return self.say({"streams": streams(show, int(ep))})
        if p.startswith("/video/"):
            _, _, show, ep, n = p.split("/")
            # tt5: the first link to the second episode has expired by the time it is used.
            if show.startswith("tt5") and ep == "2" and n == "1.mkv": return self.say({}, 410)
            return self.film(os.path.join(ROOT, FILES[int(ep)]), e)
        self.say({}, 404)
    do_HEAD = do_GET
    def say(self, o, code=200):
        b = json.dumps(o).encode(); self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def film(self, path, e):
        size = os.path.getsize(path); r = self.headers.get("Range"); a = int(r.split("=")[1].split("-")[0]) if r else 0
        time.sleep(FIRST_BYTE)
        self.send_response(206 if r else 200); self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Type", "video/x-matroska"); self.send_header("Content-Length", str(size - a))
        if r: self.send_header("Content-Range", f"bytes {a}-{size-1}/{size}")
        self.end_headers()
        try:
            with open(path, "rb") as f:
                f.seek(a)
                while b := f.read(32768):
                    self.wfile.write(b); e["sent"] += len(b); time.sleep(len(b) * 8 / (KBPS * 1000))
        except OSError: self.close_connection = True
class S(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    def server_bind(self):  # http.server's own asks for this computer's name, which takes a Mac on GitHub over a minute.
        socketserver.TCPServer.server_bind(self); self.server_name, self.server_port = "bench", PORT
S(("0.0.0.0", PORT), H).serve_forever()
