# Lists public domain and open films on archive.org that come with their own subtitle files (for tests only).
import json,urllib.request,urllib.parse
from concurrent.futures import ThreadPoolExecutor
def get(u): return json.load(urllib.request.urlopen(urllib.request.Request(u,headers={'User-Agent':'subtitle-timing-test/1.0 (automated test)'}),timeout=60))
q='mediatype:movies AND format:SubRip AND (collection:feature_films OR collection:moviesandfilms OR licenseurl:*creativecommons*)'
d=get('https://archive.org/advancedsearch.php?'+urllib.parse.urlencode({'q':q,'fl[]':'identifier','sort[]':'downloads desc','rows':400,'page':1,'output':'json'}))
ids=[x['identifier'] for x in d['response']['docs']]; print(d['response']['numFound'],len(ids))
def one(i):
    try: m=get('https://archive.org/metadata/'+i)
    except Exception as e: return None
    f=m.get('files',[]); srt=[x for x in f if x['name'].lower().endswith('.srt') and 'asr' not in x['name'].lower()]
    vid=[x for x in f if x['name'].lower().endswith(('.mp4','.mkv','.avi','.ogv','.mpeg','.mpg')) and float(x.get('size',0))>5e7]
    if not srt or not vid: return None
    v=min(vid,key=lambda x:float(x['size'])); md=m['metadata']
    return f"{i} | {md.get('year') or md.get('date','')} | {md.get('licenseurl','-')} | {v['name']} {float(v['size'])/1e6:.0f} MB {v.get('length','?')} s | {len(vid)} videos | "+'; '.join(x['name'] for x in srt[:12])
with ThreadPoolExecutor(8) as p:
    for r in p.map(one,ids):
        if r: print(r[:420])
