"""How many titles TMDB (data from JustWatch) lists with a service in Egypt. Tests only, never merged."""
import json, os, time, urllib.parse, urllib.request
from collections import Counter
KEY = os.environ["KEY"]

def get(path, **q):
    headers = {"Accept": "application/json"}
    if len(KEY) > 40: headers["Authorization"] = "Bearer " + KEY
    else: q["api_key"] = KEY
    for n in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request("https://api.themoviedb.org/3/" + path + "?" + urllib.parse.urlencode(q), headers=headers), timeout=20) as r:
                return json.load(r)
        except Exception as e:
            # Never print the address: it can hold the key.
            err = type(e).__name__ + " " + str(getattr(e, "code", ""))
            time.sleep(1 + n)
    print("FAILED", path, err); return {}

C = "EG"
regions = get("watch/providers/regions").get("results", [])
print("REGIONS", len(regions), [r["iso_3166_1"] for r in regions])
for kind in ("movie", "tv"):
    ps = get("watch/providers/" + kind, watch_region=C, language="en-US").get("results", [])
    print("PROVIDERS", kind, len(ps), "; ".join(f'{p["provider_id"]}={p["provider_name"]}' for p in sorted(ps, key=lambda p: p.get("display_priorities", {}).get(C, 999))))

totals = {}
def survey(name, kind, items):
    hits, subs, per = 0, 0, Counter()
    shown = []
    for it in items:
        d = get(f'{kind}/{it["id"]}/watch/providers').get("results", {}).get(C)
        kinds = {k: [p["provider_name"] for p in (d or {}).get(k, [])] for k in ("flatrate", "free", "ads", "rent", "buy") if (d or {}).get(k)}
        if kinds: hits += 1
        if set(kinds) & {"flatrate", "free", "ads"}: subs += 1
        for p in set(sum(kinds.values(), [])): per[p] += 1
        title = it.get("title") or it.get("name"); date = (it.get("release_date") or it.get("first_air_date") or "")[:4]
        shown.append(f'  {kind}/{it["id"]} {title} ({date}): {json.dumps(kinds, ensure_ascii=False) if kinds else "-"}')
        if d and len(shown) == 1: print("LINK", d.get("link"))
    print(f"== {name}: {hits} of {len(items)} listed, {subs} with a subscription or free service; {per.most_common(12)}")
    print("\n".join(shown))

def top(kind, pages, **q):
    out = []
    for p in range(1, pages + 1): out += get("discover/" + kind, page=p, language="en-US", include_adult="false", **q).get("results", [])
    return out
survey("Egyptian films, most popular", "movie", top("movie", 2, with_origin_country="EG", sort_by="popularity.desc"))
survey("Egyptian films, most rated", "movie", top("movie", 2, with_origin_country="EG", sort_by="vote_count.desc"))
survey("Egyptian series, most popular", "tv", top("tv", 2, with_origin_country="EG", sort_by="popularity.desc"))
survey("Arabic series not from Egypt", "tv", top("tv", 1, with_original_language="ar", with_origin_country="SA|LB|SY|KW|AE", sort_by="popularity.desc"))
survey("Foreign films, most popular", "movie", [m for m in top("movie", 2, sort_by="popularity.desc", **{"vote_count.gte": 500})])
survey("Foreign films, most rated", "movie", top("movie", 2, sort_by="vote_count.desc"))
survey("Foreign series, most rated", "tv", top("tv", 2, sort_by="vote_count.desc"))
named = [("tv", "Paranormal", 2020), ("tv", "الاختيار", 2020), ("tv", "لعبة نيوتن", 2021), ("tv", "جعفر العمدة", 2023), ("tv", "الحشاشين", 2024), ("tv", "Finding Ola", 2022),
         ("movie", "الفيل الأزرق", 2014), ("movie", "كيرة والجن", 2022), ("movie", "ولاد رزق", 2015), ("movie", "أصحاب ولا أعز", 2022), ("movie", "باب الحديد", 1958),
         ("tv", "The Last of Us", 2023), ("tv", "House of the Dragon", 2022), ("tv", "Stranger Things", 2016), ("tv", "Ted Lasso", 2020), ("tv", "The Boys", 2019),
         ("movie", "The Irishman", 2019), ("movie", "Inside Out 2", 2024), ("movie", "CODA", 2021), ("movie", "Dune: Part Two", 2024)]
found = []
for kind, t, y in named:
    r = get("search/" + kind, query=t, **{"first_air_date_year" if kind == "tv" else "year": y}).get("results", [])
    if r: found.append((kind, r[0]))
    else: print("NOT FOUND", t)
survey("Named films", "movie", [r for k, r in found if k == "movie"])
survey("Named series", "tv", [r for k, r in found if k == "tv"])
