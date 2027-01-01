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
PD="""Night of the Living Dead|1968;Charade|1963;His Girl Friday|1940;D.O.A.|19;The Stranger|1946;Detour|1945;Scarlet Street|1945;Carnival of Souls|1962;The Little Shop of Horrors|1960;My Man Godfrey|1936;Meet John Doe|1941;The Last Man on Earth|1964;House on Haunted Hill|1959;Suddenly|1954;Beat the Devil|1953;Penny Serenade|1941;The Hitch-Hiker|1953;Kansas City Confidential|1952;Angel and the Badman|1947;A Star Is Born|1937;McLintock|1963;Royal Wedding|1951;The Inspector General|1949;Nothing Sacred|1937;Dementia 13|1963;The Terror|1963;Love Affair|1939;The Strange Love of Martha Ivers|1946;Impact|1949;Quicksand|1950;Too Late for Tears|1949;He Walked by Night|1948;Gulliver's Travels|1939;Sita Sings the Blues|200;TPB AFK|2013;Star Wreck|2005;Pioneer One|201;Steal This Film|200"""
def titled(t):
    name,year=t.split('|'); out=[]
    try: ids=search(f'title:("{name}") AND mediatype:movies AND format:(SubRip)',25)
    except Exception as e: return []
    for i in ids:
        try: m=get('https://archive.org/metadata/'+i)
        except Exception: continue
        md=m.get('metadata',{}); f=m.get('files',[])
        if year not in str(md.get('year',''))+str(md.get('date',''))+str(md.get('title',''))+i+str(md.get('description',''))[:600]: continue
        srt=[x for x in f if x['name'].lower().endswith('.srt') and not re.search('asr|whisper|auto',x['name'],re.I) and float(x.get('size',0))>8000]
        num=lambda x: float(x) if re.match(r'^[\d.]+$',str(x)) else 0
        vid=[x for x in f if x['name'].lower().endswith(('.ogv','.mp4','.mkv','.avi')) and 2000<num(x.get('length',0))<11000 and 8e7<num(x.get('size',0))<1.6e9]
        if not srt or not vid or len(vid)>8: continue
        v=min(vid,key=lambda x:num(x['size'])); stem=v['name'].rsplit('.',1)[0][:12].lower()
        u='https://archive.org/download/'+i+'/'
        out.append(dict(name=re.sub(r'\W','_',name)[:22]+'_'+str(len(out)),year=year,title=i,video=u+q(v['name']),subs={f'{k}':u+q(x['name']) for k,x in enumerate(srt[:6])}))
        if len(out)==2: break
    return out
with ThreadPoolExecutor(5) as p: w=[x for r in p.map(titled,PD.split(';')) for x in r]
ids=[i for i in search('collection:feature_films AND mediatype:movies AND licenseurl:*publicdomain* AND year:[1935 TO 1975]',90) if not (i in seen or seen.add(i))]
with ThreadPoolExecutor(8) as p: r=[x for x in p.map(one,ids) if x]
o=[x for x in r if not x['subs']][:12]
for x in w+o: print(x['name'],x['year'],x['title'],[urllib.parse.unquote(u.rsplit('/',1)[1])[-50:] for u in x['subs'].values()])
json.dump(films+w+o,open(sys.argv[1],'w'))
