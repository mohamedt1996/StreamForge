#!/usr/bin/env python3
"""A playlist of made-up channels with a guide, for the pictures and for trying things out by hand.

python3 scripts/screens/sample.py [port]  →  http://127.0.0.1:8485/sample.m3u
Some channels answer, some refuse (403) and some are gone (404), so the server's channel check has something to find.
"""
import http.server, sys, time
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


def key(name): return name.split(" (")[0].replace(" ", "")


def playlist(host):
    out = [f'#EXTM3U url-tvg="http://{host}/guide.xml"']
    for name, country, language, group, answer, _ in CHANNELS:
        out += [f'#EXTINF:-1 tvg-id="{key(name)}.{country}" tvg-language="{language}" group-title="{group}",{name}', f"http://{host}/{answer}/{key(name)}.m3u8"]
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


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        path = self.path.split("?")[0]
        kind = path.split("/")[1]
        status, body = {"no": (403, ""), "gone": (404, ""), "ok": (200, "#EXTM3U\n#EXT-X-VERSION:3\n"),
                        "sample.m3u": (200, playlist(self.headers["Host"])), "guide.xml": (200, guide())}.get(kind, (404, ""))
        data = body.encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *_): pass


http.server.ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
