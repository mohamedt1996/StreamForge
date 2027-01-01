"""One film for the bench: its sound (small, in the job's log) and what a sound recogniser (PANNs) hears in it."""
import base64,gzip,json,subprocess,sys,urllib.request,urllib.parse,os
name,src,start,length,layout=sys.argv[1:6]
def put(tag,b): print("@@%s %d %s"%(tag,len(b),name)); s=base64.b64encode(b).decode(); [print("@"+s[i:i+4000]) for i in range(0,len(s),4000)]; print("@@end",flush=True)
def get(u): return urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":"filmbench"}),timeout=60).read()
if not src.startswith("http"):
    files=json.loads(get("https://archive.org/metadata/"+src))["files"]
    ok=[(int(f.get("size",0)),f["name"]) for f in files if f["name"].lower().rsplit(".",1)[-1] in("mp4","m4v","mkv","avi","ogv","mpg","mpeg","mov","webm","mp3","flac")]
    for s,n in sorted(ok): print("file",s,n)
    vid=[x for x in ok if not x[1].lower().endswith(('mp3','flac'))] or ok
    fit=[x for x in vid if x[0]<500_000_000] or [min(vid)]
    src="https://archive.org/download/%s/%s"%(src,urllib.parse.quote(max(fit)[1]))
print("using",src)
subprocess.run(["aria2c","-q","-x","8","-s","8","-k","4M","--max-tries=5","-o","film",src],check=True)
subprocess.run("ffprobe -v error -show_entries stream=codec_type,codec_name,channels,channel_layout,sample_rate:format=duration -of compact film",shell=True)
cut=["-ss",start,"-t",length]
if layout=="51": enc=["-af","aformat=channel_layouts=5.1","-c:a","libopus","-mapping_family","1","-b:a","112k"]
else: enc=["-ac","1","-c:a","libopus","-b:a","24k","-vbr","on"]
subprocess.run(["ffmpeg","-v","error","-y",*cut,"-i","film","-map","0:a:0","-ar","48000",*enc,"out.opus"],check=True)
subprocess.run(["ffmpeg","-v","error","-y",*cut,"-i","film","-map","0:a:0","-ac","1","-ar","32000","-f","f32le","m.raw"],check=True)
put("opus",open("out.opus","rb").read())
import numpy as np,torch
# The published weights are an old-style file; this runs on a throwaway machine.
load=torch.load; torch.load=lambda *a,**k: load(*a,**{**k,"weights_only":False})
from panns_inference import SoundEventDetection,labels
a=np.fromfile("m.raw",dtype="<f4"); print("seconds",len(a)/32000,"peak",float(abs(a).max()))
sed=SoundEventDetection(checkpoint_path=None,device="cpu")
want=["Explosion","Boom","Gunshot, gunfire","Machine gun","Fusillade","Artillery fire","Cap gun","Fireworks","Firecracker","Burst, pop","Eruption","Thunder","Thunderstorm","Engine","Light engine (high frequency)","Medium engine (mid frequency)","Heavy engine (low frequency)","Engine starting","Jet engine","Aircraft","Aircraft engine","Propeller, airscrew","Helicopter","Fixed-wing aircraft, airplane","Car","Car passing by","Race car, auto racing","Truck","Motorcycle","Vehicle","Train","Ship","Rumble","Smash, crash","Breaking","Crushing","Bang","Slam","Thump, thud","Whoosh, swoosh, swish","Roar","Thunk","Rub","Wind","Water","Music","Singing","Drum","Bass drum","Timpani","Cymbal","Speech","Shout","Screaming","Yell","Laughter","Applause","Cheering","Silence"]
idx=[labels.index(w) for w in want if w in labels]; kept=[w for w in want if w in labels]; print("missing",[w for w in want if w not in labels])
step=30*32000; rows=[]
for i in range(0,len(a),step):
    x=a[i:i+step]; n=len(x)
    if n<32000: x=np.pad(x,(0,32000-n))
    y=sed.inference(x[None,:])[0][:, idx]            # 100 frames a second
    k=y.shape[0]//10; rows.append(y[:k*10].reshape(k,10,-1).max(1)[:max(1,n//3200)])
y=(np.concatenate(rows)*255).astype(np.uint8)
put("labels",json.dumps(kept).encode()); put("panns",gzip.compress(y.tobytes(),9)); print("shape",y.shape)

# Pictures of every moment that might be one, and of those that only the recogniser heard: 4 in a row, half a second apart.
if os.environ.get("PICTURES"):
    sys.path.insert(0,"scripts/shakebench")
    from feat import feats
    from pulse import Pulse
    import math
    f=np.maximum(feats("out.opus"),-120); low=10*np.log10(10**(f[:,0]/10)+10**(f[:,3]/10)+1e-12); p=Pulse(bias=-9.5,minloud=0.0)
    for i in range(len(f)): p.feed(i*.02,float(low[i]),float(f[i,1]),float(f[i,2]))
    ev=[]
    for a,b,m,e in p.events:
        if ev and a-ev[-1][1]<2: ev[-1][1]=b; ev[-1][2]=max(ev[-1][2],p.score(m)); continue
        ev.append([a,b,p.score(m)])
    ev=sorted(sorted(ev,key=lambda x:-x[2])[:72]); loud=[kept.index(w) for w in["Explosion","Boom","Gunshot, gunfire","Fusillade","Artillery fire","Eruption","Thunder","Smash, crash","Burst, pop","Bang","Machine gun","Jet engine","Heavy engine (low frequency)","Truck"]]
    h=y[:,loud].astype(float).sum(1)/255; only=[]
    for t in np.flatnonzero(h>.4)/10:
        if all(not(a-2<t<b+2) for a,b,_ in ev) and (not only or t-only[-1]>4): only.append(float(t))
    only=sorted(sorted(only,key=lambda t:-h[int(t*10)])[:24])
    at=sorted([e[0] for e in ev]+only); print("@@at %d"%len(at)); print("@"+base64.b64encode(json.dumps(dict(at=at,only=only)).encode()).decode()); print("@@end")
    spec=dict(at=[float(start)+t for t in at]); body=open("scripts/shakebench/sheets.py").read(); exec("tiles=[]"+body.split("tiles=[]",1)[1])
