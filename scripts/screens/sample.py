#!/usr/bin/env python3
"""A playlist of made-up channels with a guide, for the pictures and for trying things out by hand.

python3 scripts/screens/sample.py [port]  →  http://127.0.0.1:8485/sample.m3u
/sample.m3u?at=203.0.113.5:8485 puts the channels at that address instead, which has to lead here: the apps don't save
addresses of the home network, so only such channels play without the sync server.
Some channels answer, some refuse (403) and some are gone (404), so the server's channel check has something to find.
Those that answer play an endless picture in two qualities, LOW and HIGH, to try the change of quality with:
/speed/600 sends the pictures at 600 kbit/s from then on (0: as fast as it goes), /seen says what was fetched, newest last.
Some of them answer only when they are asked with the headers that the playlist names for them, in every way there is to
write them; /refused says what was asked without.
"""
import http.server, json, pathlib, sys, threading, time
from urllib.parse import quote
from xml.sax.saxutils import escape

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8485
# name, country, language, group, what its address answers, programme
CHANNELS = [
    ("Nile News (1080p)", "eg", "Arabic", "News", "ok", "Midday News"), ("Nile Cinema HD", "eg", "Arabic", "Movies", "ok", "Classic Film"),
    ("Delta Sports 4K", "eg", "Arabic", "Sports", "no", "Football: Cup Highlights"), ("Alexandria TV (576p)", "eg", "Arabic", "General", "ok", "City Morning"),
    ("Kuwait Bay (1080p)", "kw", "Arabic", "General", "ok", "Evening Show"), ("Kuwait Bay Sport (1080p)", "kw", "Arabic", "Sports", "no", "Handball"),
    ("Gulf News HD", "ae", "Arabic;English", "News", "ok", "Business Hour"), ("Desert Docs 4K", "ae", "English", "Documentary", "ok", "The Empty Quarter"),
    ("Thames One HD", "uk", "English", "General", "no", "Quiz Night"), ("Thames News HD", "uk", "English", "News", "ok", "World Report"),
    ("Thames Films (576p)", "uk", "English", "Movies", "gone", "Late Film"), ("Seine 1 (1080p)", "fr", "French", "General", "ok", "Le Journal"),
    ("Seine Sport (1080p)", "fr", "French", "Sports", "no", "Cyclisme"), ("Loire Info (720p)", "fr", "French", "News", "ok", "Matinale"),
    ("Hudson News (1080p)", "us", "English", "News", "ok", "Morning Briefing"), ("Hudson Movies 4K", "us", "English", "Movies", "gone", "Night Train"),
    ("Hudson Sports HD", "us", "English", "Sports", "ok", "Basketball Tonight"), ("Ebro TV (720p)", "es", "Spanish", "General", "ok", "La Tarde"),
    ("Ebro Cine (576p)", "es", "Spanish", "Movies", "gone", "Sesión de noche"), ("Bosphorus Haber (1080p)", "tr", "Turkish", "News", "ok", "Ana Haber"),
]


# What a channel must be asked with. named() says it in the playlist: lines before its address, and what is behind it.
SETTINGS = {
    "NileNews": {"User-Agent": "Sample Box/1.0 (TV; a, b)", "Referer": "https://sample.example/watch?a=1&b=2"},
    "NileCinemaHD": {"User-Agent": "Sample Box/2.0", "Referer": "https://sample.example/"},
    "AlexandriaTV": {"User-Agent": "Sample Box/3.0", "X-Sample": "yes"},
}


def named(name):
    s = SETTINGS.get(name)
    if name == "NileNews": return [f'#EXTVLCOPT:http-user-agent={s["User-Agent"]}', f'#EXTVLCOPT:http-referrer={s["Referer"]}'], ""
    if name == "NileCinemaHD": return [], "|" + "&".join(f"{k}={quote(v, safe='')}" for k, v in s.items())
    return ["#EXTHTTP:" + json.dumps(s)] if s else [], ""


def key(name): return name.split(" (")[0].replace(" ", "")


def playlist(host, at):
    out = [f'#EXTM3U url-tvg="http://{host}/guide.xml"']
    for name, country, language, group, answer, _ in CHANNELS:
        before, behind = named(key(name))
        out += [f'#EXTINF:-1 tvg-id="{key(name)}.{country}" tvg-language="{language}" group-title="{group}",{name}', *before, f"http://{at or host}/{answer}/{key(name)}.m3u8{behind}"]
    return "\n".join(out) + "\n"


def guide():
    now = int(time.time()) // 1800 * 1800
    at = lambda t: time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(t))
    out = ["<tv>"]
    for name, country, *_ in CHANNELS:
        out.append(f'<channel id="{key(name)}.{country}"><display-name>{escape(name)}</display-name></channel>')
    for name, country, _, _, _, title in CHANNELS:
        for i, t in enumerate([title, "Coming Up", title]):
            out.append(f'<programme start="{at(now + (i * 2 - 1) * 1800)}" stop="{at(now + (i * 2 + 1) * 1800)}" channel="{key(name)}.{country}"><title>{escape(t)}</title></programme>')
    return "\n".join(out + ["</tv>"])


LENGTH, WINDOW, BEGAN = 2, 6, time.time()
QUALITIES = {"180": 400, "360": 2500}  # height: kbit/s, padded to that
CLIPS = {q: (pathlib.Path(__file__).parent / f"live-{q}.ts").read_bytes() for q in QUALITIES}
speed, seen, refused, turn = 0, [], [], threading.Lock()


def piece(quality, n):
    """The n-th two seconds of the endless picture: always the same clip, with its clock moved on."""
    clip, out, counts, of = CLIPS[quality], bytearray(), {}, {}
    packets = [clip[i:i + 188] for i in range(0, len(clip), 188)]
    pid = lambda p: (p[1] & 0x1F) << 8 | p[2]
    for p in packets:
        if p[3] & 0x10: of[pid(p)] = of.get(pid(p), 0) + 1
    ahead = n * LENGTH * 90000
    for p in map(bytearray, packets):
        id, at = pid(p), 4
        if p[3] & 0x10:
            p[3] = p[3] & 0xF0 | (n * of[id] + counts.get(id, 0)) % 16
            counts[id] = counts.get(id, 0) + 1
        if p[3] & 0x20:
            if p[4] and p[5] & 0x10:
                clock = (int.from_bytes(p[6:10], "big") << 1 | p[10] >> 7) + ahead
                p[6:10] = (clock >> 1 & 0xFFFFFFFF).to_bytes(4, "big"); p[10] = p[10] & 0x7F | (clock & 1) << 7
            at += 1 + p[4]
        if p[1] & 0x40 and p[at:at + 3] == b"\0\0\1":
            for stamp in range(at + 9, at + 9 + 5 * (p[at + 7] >> 6).bit_count(), 5):  # when to show it, when to decode it
                b = p[stamp:stamp + 5]
                t = ((b[0] >> 1 & 7) << 30 | b[1] << 22 | (b[2] >> 1) << 15 | b[3] << 7 | b[4] >> 1) + ahead
                p[stamp:stamp + 5] = bytes([b[0] & 0xF1 | (t >> 30 & 7) << 1, t >> 22 & 255, (t >> 15 & 127) << 1 | 1, t >> 7 & 255, (t & 127) << 1 | 1])
        out += p
    empty = b"\x47\x1f\xff\x10" + b"\xff" * 184
    return bytes(out) + empty * max(0, (QUALITIES[quality] * 125 * LENGTH - len(out)) // 188)


def master(name):
    return "#EXTM3U\n#EXT-X-VERSION:3\n" + "".join(
        f'#EXT-X-STREAM-INF:BANDWIDTH={rate * 1000},RESOLUTION={int(q) * 16 // 9}x{q},CODECS="avc1.4d400d"\n/live/{name}/{q}/list.m3u8\n' for q, rate in QUALITIES.items())


def window():
    now = int((time.time() - BEGAN) / LENGTH) + WINDOW
    return f"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:{LENGTH}\n#EXT-X-MEDIA-SEQUENCE:{now - WINDOW}\n" + "".join(
        f"#EXTINF:{LENGTH}.0,\n{n}.ts\n" for n in range(now - WINDOW, now))


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        global speed
        path, _, query = self.path.partition("?")
        kind = path.split("/")[1]
        if kind in ("ok", "live") and not self.asked(path.split("/")[2].removesuffix(".m3u8")):
            refused.append([path, self.headers["User-Agent"]])
            return self.send_error(403)
        if kind == "live": return self.live(*path.split("/")[2:])
        if kind == "speed": speed = int(path.split("/")[2])
        status, body = {"no": (403, ""), "gone": (404, ""), "ok": (200, master(path.split("/")[-1].removesuffix(".m3u8"))),
                        "speed": (200, str(speed)), "seen": (200, json.dumps(seen)), "refused": (200, json.dumps(refused)),
                        "sample.m3u": (200, playlist(self.headers["Host"], query.removeprefix("at="))), "guide.xml": (200, guide())}.get(kind, (404, ""))
        data = body.encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def asked(self, name): return all(self.headers[k] == v for k, v in SETTINGS.get(name, {}).items())

    def live(self, name, quality, file):
        if file == "list.m3u8":
            data = window().encode()
        else:
            data = piece(quality, int(file.removesuffix(".ts")))
            seen.append([name, quality])
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.apple.mpegurl" if file == "list.m3u8" else "video/mp2t")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        for i in range(0, len(data), 8192):
            if speed and file != "list.m3u8":
                with turn: time.sleep(8192 / (speed * 125))  # all share the one slow line
            try: self.wfile.write(data[i:i + 8192])
            except OSError: return

    def log_message(self, *_): pass


http.server.ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
