"""Asks the Radio Browser directory what the app would ask, and plays a sample of its stations with mpv and the app's options."""
import concurrent.futures as cf, collections, json, random, subprocess, sys, time, urllib.request, urllib.parse
AGENT = "StreamForge/1.0"
def get(host, path, **q):
    url = f"https://{host}{path}" + ("?" + urllib.parse.urlencode(q) if q else "")
    t = time.time()
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": AGENT}), timeout=30) as r:
        b = r.read()
    print(f"  {path} {q} {len(b)//1024} kB {time.time()-t:.1f}s")
    return json.loads(b)
servers = get("all.api.radio-browser.info", "/json/servers")
print("servers", servers)
names = sorted({s["name"] for s in servers}); random.shuffle(names); host = names[0]
for n in names:
    try: print(n, get(n, "/json/stats"))
    except Exception as e: print(n, "FAILED", e)
S = "/json/stations/search"
base = dict(hidebroken="true", order="clickcount", reverse="true")
one = get(host, S, countrycode="EG", limit=1, **base); print(json.dumps(one, indent=1, ensure_ascii=False))
countries = get(host, "/json/countries", hidebroken="true", order="stationcount", reverse="true")
print("countries", len(countries), countries[:12]); ar = "EG SA AE KW QA BH OM JO LB SY IQ PS YE LY TN DZ MA SD".split()
print("arab", {c["iso_3166_1"]: c["stationcount"] for c in countries if c["iso_3166_1"] in ar})
langs = get(host, "/json/languages", hidebroken="true", order="stationcount", reverse="true"); print("languages", len(langs), langs[:25])
tags = get(host, "/json/tags", hidebroken="true", order="stationcount", reverse="true", limit=60); print("tags", [(t["name"], t["stationcount"]) for t in tags])
print("quran tag", len(get(host, S, tag="quran", limit=1000, **base)), "name=nogoum", [(s["name"], s["countrycode"]) for s in get(host, S, name="nogoum", limit=5, **base)],
      "arabic name", [(s["name"], s["countrycode"]) for s in get(host, S, name="القرآن", limit=5, **base)])
two = get(host, S, countrycode="EG", language="arabic", limit=3, **base)
print("byuuid", len(get(host, "/json/stations/byuuid", uuids=",".join(s["stationuuid"] for s in two))))
print("url", get(host, "/json/url/" + two[0]["stationuuid"]))
groups = {
 "Egypt": get(host, S, countrycode="EG", limit=60, **base),
 "Arabic": get(host, S, language="arabic", limit=80, **base),
 "World popular": get(host, S, limit=60, **base),
 "World random": get(host, S, limit=60, hidebroken="true", order="random"),
}
big = get(host, S, limit=5000, **base)
print("codecs of the 5000 most played", collections.Counter(s["codec"] for s in big).most_common(), "hls", sum(s["hls"] for s in big),
      "http only", sum(s["url_resolved"].startswith("http:") for s in big), "picture", sum(bool(s["favicon"]) for s in big), "picture http", sum(s["favicon"].startswith("http:") for s in big),
      "schemes", collections.Counter(s["url_resolved"].split(":")[0] for s in big), "no resolved", sum(not s["url_resolved"] for s in big))
def play(s, key="url_resolved"):
    url = s[key] or s["url"]
    cmd = ["timeout", "45", "mpv", "--no-config", "--vid=no", "--vo=null", "--ao=null", "--length=6", "--ytdl=no", "--cache=yes", "--network-timeout=20", "--term-status-msg=T=${=time-pos} ${codec=audio-codec-name}",
           "--user-agent=StreamForge/1.0 (mpv)", "--stream-lavf-o=reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6", "--term-playing-msg=START title=${media-title} codec=${audio-codec-name}", url]
    t = time.time(); p = subprocess.run(cmd, capture_output=True, text=True, errors="replace"); out = (p.stdout + p.stderr).replace("\r", "\n")
    pos = [float(l[2:].split()[0]) for l in out.split("\n") if l.startswith("T=") and l[2:3].isdigit()]
    ok = bool(pos) and max(pos) - min(pos) > 3
    bad = [l for l in out.split("\n") if any(w in l for w in ("rror", "ailed", "Unrec", "HTTP"))][:2]
    return ok, round(time.time() - t, 1), bad
seen = {}
with cf.ThreadPoolExecutor(8) as ex:
    for g, l in groups.items():
        for s in l:
            if s["stationuuid"] not in seen: seen[s["stationuuid"]] = ex.submit(play, s)
for g, l in groups.items():
    r = [(s, *seen[s["stationuuid"]].result()) for s in l]
    print(f"\n=== {g}: {sum(x[1] for x in r)} of {len(r)} played")
    for s, ok, t, bad in r:
        if not ok or g == "Egypt": print("  ", "ok " if ok else "BAD", s["name"][:40].strip(), "|", s["countrycode"], s["codec"], s["bitrate"], "hls" if s["hls"] else "", s["url_resolved"][:90], t, bad if not ok else "")
again = [s for l in groups.values() for s in l if not seen[s["stationuuid"]].result()[0]]
with cf.ThreadPoolExecutor(4) as ex:
    r = list(ex.map(lambda s: play(s, "url"), again))
print("second try, from the address as entered:", sum(x[0] for x in r), "of", len(again))
