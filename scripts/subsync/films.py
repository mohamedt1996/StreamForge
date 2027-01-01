# The films to measure with: Blender's open films, and public domain features from archive.org's feature_films collection.
import json,urllib.request,urllib.parse,re,sys
from concurrent.futures import ThreadPoolExecutor
UA={'User-Agent':'subtitle-timing-test/1.0 (automated test)'}
get=lambda u: json.load(urllib.request.urlopen(urllib.request.Request(u,headers=UA),timeout=60))
q=urllib.parse.quote
B='https://durian.blender.org/wp-content/content/subtitles/sintel_'; T='https://download.blender.org/demo/movies/ToS/subtitles/TOS-'
C='https://archive.org/download/CosmosLaundromatFirstCycle/CosmosLaundromat-FirstCycle1080p.'
films=[dict(name='sintel',video='https://media.xiph.org/sintel/sintel-master-st.flac',subs={l:B+l+'.srt' for l in 'de en es fr it nl pl pt ru'.split()}),
 dict(name='tears',video='https://media.xiph.org/mango/tearsofsteel-stereo.flac',subs={l:T+l+'.srt' for l in 'en de es it nl no ru Persian HE HU JP GK Indonesian'.split()}),
 dict(name='cosmos',video='https://archive.org/download/CosmosLaundromatFirstCycle/'+q('Cosmos Laundromat - First Cycle (1080p).ogv'),subs={l:C+l+'.srt' for l in 'en es fr it'.split()})]
seen=set()
def search(query,rows):
    d=get('https://archive.org/advancedsearch.php?'+urllib.parse.urlencode({'q':query,'fl[]':'identifier','sort[]':'downloads desc','rows':rows,'page':1,'output':'json'}))
    return [x['identifier'] for x in d['response']['docs']]
def one(i):
    try: m=get('https://archive.org/metadata/'+i)
    except Exception: return None
    md=m.get('metadata',{}); f=m.get('files',[]); y=re.search(r'(19\d\d)',str(md.get('year') or md.get('date') or md.get('title','')))
    if 'publicdomain' not in str(md.get('licenseurl','')) or not y or int(y[1])>1975: return None
    srt=[x for x in f if x['name'].lower().endswith('.srt') and 'asr' not in x['name'].lower()]
    vid=[x for x in f if x['name'].lower().endswith(('.ogv','.mp4')) and 3000<float(x.get('length',0) if re.match(r'^[\d.]+$',str(x.get('length',0))) else 0)<9000 and 1e8<float(x.get('size',0))<9e8]
    if not vid: return None
    v=min(vid,key=lambda x:float(x['size'])); u='https://archive.org/download/'+i+'/'
    return dict(name=re.sub(r'\W','_',i)[:40],year=y[1],title=str(md.get('title'))[:60],video=u+q(v['name']),subs={re.sub(r'.*?([A-Za-z]*)\.srt$',r'\1',x['name'],flags=re.I)[-12:] or 'srt':u+q(x['name']) for x in srt[:6]})
ids=search('collection:feature_films AND mediatype:movies AND format:SubRip',300)+search('collection:feature_films AND mediatype:movies AND licenseurl:*publicdomain* AND year:[1935 TO 1975]',90)
ids=[i for i in ids if not (i in seen or seen.add(i))]
with ThreadPoolExecutor(8) as p: r=[x for x in p.map(one,ids) if x]
w=[x for x in r if x['subs']][:26]; o=[x for x in r if not x['subs']][:16]
for x in w+o: print(x['name'],x['year'],x['title'],list(x['subs']))
json.dump(films+w+o,open(sys.argv[1],'w'))
