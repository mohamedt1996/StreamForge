# Lists films on Wikimedia Commons that have subtitles in several languages (for tests only).
import json,urllib.error,urllib.request,urllib.parse,collections,time
API='https://commons.wikimedia.org/w/api.php'
def api(**p):
    p.update(format='json',formatversion=2,maxlag=5)
    r=urllib.request.Request(API+'?'+urllib.parse.urlencode(p),headers={'User-Agent':'subtitle-timing-test/1.0 (automated test)'})
    for i in range(6):
        try: return json.load(urllib.request.urlopen(r,timeout=60))
        except urllib.error.HTTPError as e:
            err=e; w=e.headers.get('Retry-After'); print(e.code,'retry after',w,e.read(200),flush=True); time.sleep(min(240,int(w) if (w or '').isdigit() else 30))
        except Exception as e: err=e; time.sleep(5)
    raise err
subs=collections.defaultdict(set); c={}
while True:
    d=api(action='query',list='allpages',apnamespace=102,aplimit=500,**c)
    for p in d['query']['allpages']:
        t=p['title'].split(':',1)[1].rsplit('.',2)
        if len(t)==3 and t[2]=='srt': subs[t[0]].add(t[1])
    if 'continue' not in d: break
    c=d['continue']
print(len(subs),'files with subtitles')
pick=[f for f,l in subs.items() if 'en' in l and ('ar' in l or len(l)>=3) or 'ar' in l]
print(len(pick),'candidates')
out=[]
for i in range(0,len(pick),50):
    d=api(action='query',prop='videoinfo',viprop='size|url',titles='|'.join('File:'+f for f in pick[i:i+50]))
    for p in d['query']['pages']:
        v=(p.get('videoinfo') or [{}])[0]
        if v.get('duration',0)>=420: out.append((v['duration'],v['size'],p['title'][5:],sorted(subs[p['title'][5:]])))
for d,s,t,l in sorted(out,reverse=True): print(f'{d/60:6.1f} min {s/1e6:7.0f} MB | {t} | {" ".join(l)}'[:330])
