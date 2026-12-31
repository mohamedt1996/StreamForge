"""Test channels: every format in m/, and masters where something is wrong with one quality."""
import gzip, os, re, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs
R = os.path.join(os.path.dirname(os.path.abspath(__file__)), "m")
LOG = open("/tmp/site.log", "w")
def inf(h, bw, extra=""): return f'#EXT-X-STREAM-INF:BANDWIDTH={bw},RESOLUTION={h*16//9}x{h},CODECS="avc1.64001f,mp4a.40.2"{extra}'
def master(top="h264-ts/i.m3u8", rest="h264-ts/i.m3u8", head=""):
    # what the app picks on mobile data is the middle one
    return "#EXTM3U\n" + head + f"{inf(1080,6000000)}\n{rest}?q=1\n{inf(720,2500000)}\n{top}\n{inf(360,700000)}\n{rest}?q=3\n"
MASTERS = {
 "good": master(), "v403": master("bad/403.m3u8"), "v404": master("bad/404.m3u8"), "v451": master("bad/451.m3u8"), "vempty": master("bad/empty.m3u8"), "vhtml": master("bad/html.m3u8"),
 "vhang": master("bad/hang.m3u8"), "s403": master("segs/403/i.m3u8"), "shtml": master("segs/html/i.m3u8"), "sempty": master("segs/empty/i.m3u8"),
 "noext": master("segs/noext/i.m3u8"), "jpg": master("segs/jpg/i.m3u8"), "php": master("segs/php/i.m3u8"), "css": master("segs/css/i.m3u8"), "pngwrap": master("segs/pngwrap/i.m3u8"),
 "fairplay": master("drm/fairplay.m3u8", "drm/fairplay.m3u8"), "widevine": master("drm/widevine.m3u8", "drm/widevine.m3u8"),
 "all403": master("bad/403.m3u8", "bad/403.m3u8"), "allsegs403": master("segs/403/i.m3u8", "segs/403/i.m3u8"),
 "cookie": master("cookie/h264-ts/i.m3u8", "cookie/h264-ts/i.m3u8"), "redir": master("redir/h264-ts/i.m3u8"), "gzip": master("gzip/h264-ts/i.m3u8"),
 "htmlq": master("bad/html.m3u8?token=abc.def"), "json": master("bad/json.m3u8?t=1"), "nested": master("master/good.m3u8"), "zeroseg": master("odd/zero.m3u8"), "bom": master("odd/bom.m3u8"), "blank": master("odd/blank.m3u8"), "crlf": master("odd/crlf.m3u8"), "space": master("odd/space.m3u8"),
 "discont": master("odd/discont.m3u8"), "gap": master("odd/gap.m3u8"), "keyrefused": master("keys/refused/i.m3u8","keys/refused/i.m3u8"), "keyrefusedmp4": master("keys/refusedmp4/i.m3u8","keys/refusedmp4/i.m3u8"), "initdead": master("odd/initdead.m3u8","odd/initdead.m3u8"), "ended": master("odd/ended.m3u8"),
 "define": master("{$p}/i.m3u8", "{$p}/i.m3u8", '#EXT-X-VERSION:8\n#EXT-X-DEFINE:NAME="p",VALUE="h264-ts"\n'),
 "sepaudio": "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"audio-aac/i.m3u8\"\n" + f'{inf(720,2500000,",AUDIO=" + chr(34) + "a" + chr(34))}\nvideo-ts/i.m3u8\n',
 "sepmp4": "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"sepmp4/s1.m3u8\"\n" + f'{inf(720,2500000,",AUDIO=" + chr(34) + "a" + chr(34))}\nsepmp4/s0.m3u8\n',
 "septs": "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"septs/s1.m3u8\"\n" + f'{inf(720,2500000,",AUDIO=" + chr(34) + "a" + chr(34))}\nsepts/s0.m3u8\n',
 "seppacked": "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"packed/i.m3u8\"\n" + f'{inf(720,2500000,",AUDIO=" + chr(34) + "a" + chr(34))}\nvideo-ts/i.m3u8\n',
 "sepdead": "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"bad/403.m3u8\"\n" + f'{inf(720,2500000,",AUDIO=" + chr(34) + "a" + chr(34))}\nvideo-ts/i.m3u8\n',
 "subs": "#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"bad/404.m3u8\"\n" + f'{inf(720,2500000,",SUBTITLES=" + chr(34) + "s" + chr(34))}\nh264-ts/i.m3u8\n',
}
TYPES = {"m3u8": "application/vnd.apple.mpegurl", "ts": "video/mp2t", "m4s": "video/iso.segment", "mp4": "video/mp4", "mpd": "application/dash+xml", "aac": "audio/aac", "mp3": "audio/mpeg", "flv": "video/x-flv"}
PNG = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c4944415408d763f8ffff3f0005fe02fedccc59e70000000049454e44ae426082")
class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, f, *a): LOG.write(f"{time.time():.2f} {self.command} {self.path} {a[1] if len(a) > 1 else a} UA={self.headers.get('User-Agent')} R={self.headers.get('Range')}\n"); LOG.flush()
    def send(self, body, type="text/plain", status=200, **h):
        size = len(body); rng = self.headers.get("Range"); m = re.match(r"bytes=(\d+)-(\d*)", rng or "")
        if m and status == 200 and int(m[1]) < size:
            a = int(m[1]); b = min(int(m[2] or size - 1), size - 1); body = body[a:b + 1]; status = 206; h["Content_Range"] = f"bytes {a}-{b}/{size}"
        self.send_response(status); self.send_header("Content-Type", type); self.send_header("Content-Length", str(len(body)))
        for k, v in h.items(): self.send_header(k.replace("_", "-"), v)
        self.end_headers()
        if self.command != "HEAD": self.wfile.write(body)
    do_HEAD = lambda self: self.do_GET()
    def do_GET(self):
        try: self.answer()
        except (BrokenPipeError, ConnectionResetError): pass
    def file(self, p): return open(os.path.join(R, p), "rb").read()
    def live(self, p): return self.file(p).replace(b"#EXT-X-ENDLIST\n", b"").replace(b"#EXT-X-PLAYLIST-TYPE:VOD\n", b"")
    def answer(self):
        p = urlsplit(self.path).path.lstrip("/"); q = parse_qs(urlsplit(self.path).query); ext = p.rsplit(".", 1)[-1]
        if p.startswith("master/"):
            rest = p[7:]
            if rest[:-5] in MASTERS and rest.endswith(".m3u8"):
                h = {"Set_Cookie": "pass=1; Path=/"} if rest == "cookie.m3u8" else {}
                return self.send(MASTERS[rest[:-5]].encode(), TYPES["m3u8"], **h)
            p = rest
        top, _, rest = p.partition("/")
        if top == "bad":
            k = rest.split(".")[0]
            if k == "hang": time.sleep(60); return
            if k == "empty": return self.send(b"", TYPES["m3u8"])
            if k == "json": return self.send(b'{"error":"geo"}', "application/json")
            if k == "html": return self.send(b"<!DOCTYPE html><html><body>This content is not available in your area</body></html>", "text/html")
            return self.send(b"Access denied", status=int(k))
        if top == "segs":
            k, _, f = rest.partition("/")
            if f == "i.m3u8":
                t = self.live("h264-ts/i.m3u8").decode()
                t = re.sub(r"(?m)^i(\d+)\.ts$", {"noext": r"seg/\1", "php": r"get.php?n=\1&t=ab.cd", "jpg": r"\1.jpg", "css": r"\1.css", "pngwrap": r"\1.png"}.get(k, r"\1.ts"), t)
                return self.send(t.encode(), TYPES["m3u8"])
            n = q["n"][0] if "n" in q else re.sub(r"\D", "", f)
            if k == "403": return self.send(b"Access denied", status=403)
            if k == "html": return self.send(b"<!DOCTYPE html><html><body>Not available</body></html>", "text/html")
            if k == "empty": return self.send(b"", "video/mp2t")
            return self.send((PNG if k == "pngwrap" else b"") + self.file(f"h264-ts/i{n}.ts"), {"jpg": "image/jpeg", "css": "text/css", "pngwrap": "image/png"}.get(k, "application/octet-stream"))
        if top == "odd":
            k = rest.split(".")[0]; t = self.live("h264-ts/i.m3u8").replace(b"\ni", b"\n../h264-ts/i")
            if k == "zero": t = b"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:5\n"
            if k == "bom": t = b"\xef\xbb\xbf" + t
            if k == "blank": t = b"\n" + t
            if k == "crlf": t = t.replace(b"\n", b"\r\n")
            if k == "space": t = t.replace(b"#EXTM3U", b"#EXTM3U ", 1)
            if k == "ended": t += b"#EXT-X-ENDLIST\n"
            if k == "discont": t = t.replace(b"#EXTINF", b"#EXT-X-DISCONTINUITY\n#EXTINF")
            if k == "gap": t = re.sub(rb"#EXTINF(.*)\n.*i0.ts", rb"#EXT-X-GAP\n#EXTINF\1\n../bad/404.ts", t)
            if k == "initdead": t = self.live("h264-fmp4/i.m3u8").replace(b'URI="', b'URI="../bad/403.m3u8?').replace(b"\ni", b"\n../h264-fmp4/i")
            return self.send(t, TYPES["m3u8"])
        if top == "keys":
            k, _, f = rest.partition("/"); d = "h264-fmp4" if k.endswith("mp4") else "aes128-ts"
            if f == "key.bin": return self.send(b"Access denied", status=403)
            if f == "i.m3u8":
                t = self.live(d + "/i.m3u8")
                if d == "h264-fmp4": t = t.replace(b"#EXT-X-MAP", b'#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://abc",KEYFORMAT="com.apple.streamingkeydelivery"\n#EXT-X-MAP')
                return self.send(t, TYPES["m3u8"])
            return self.send(self.file(d + "/" + f), "video/mp2t")
        if top == "drm":
            key = {"fairplay.m3u8": '#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://abc",KEYFORMAT="com.apple.streamingkeydelivery",KEYFORMATVERSIONS="1"\n',
                   "widevine.m3u8": '#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI="data:text/plain;base64,AAAA",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed",KEYFORMATVERSIONS="1"\n'}[rest]
            t = self.live("h264-ts/i.m3u8").decode().replace("#EXTINF", key + "#EXTINF", 1).replace("\ni", "\n../h264-ts/i")
            return self.send(t.encode(), TYPES["m3u8"])
        if top == "cookie":
            if "pass=1" not in (self.headers.get("Cookie") or ""): return self.send(b"no pass", status=403)
            p = rest
        if top == "redir":
            return self.send(b"", status=302, Location="/" + rest)
        if top == "gzip":
            if "gzip" in (self.headers.get("Accept-Encoding") or ""): return self.send(gzip.compress(self.live(rest).replace(b"\ni", b"\n../../h264-ts/i")), TYPES["m3u8"], Content_Encoding="gzip")
            return self.send(self.live(rest).replace(b"\ni", b"\n../../h264-ts/i"), TYPES["m3u8"])
        if top == "stream":  # one endless stream without an ending or length
            f = {"ts": "plain.ts", "flv": "plain.flv", "mp3": "plain.mp3", "aac": "plain.aac", "mkv": "plain.mkv"}[rest]
            data = self.file(f); self.send_response(200); self.send_header("Content-Type", "application/octet-stream"); self.send_header("Connection", "close"); self.end_headers()
            for i in range(0, len(data), 4096): self.wfile.write(data[i:i + 4096]); time.sleep(0.02)
            self.close_connection = True; return
        if p == "channels.txt": return self.send(open(os.path.join(R, "..", p), "rb").read())
        if not os.path.exists(os.path.join(R, p)): return self.send(b"not found", status=404)
        self.send(self.live(p) if ext == "m3u8" else self.file(p), TYPES.get(ext, "application/octet-stream"))
if __name__ == "__main__":
    ThreadingHTTPServer.daemon_threads = True
    ThreadingHTTPServer(("0.0.0.0", int(sys.argv[1]) if len(sys.argv) > 1 else 8099), H).serve_forever()
