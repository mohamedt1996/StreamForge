"""One film for the bench: its sound (small, in the job's log) and what a sound recogniser (PANNs) hears in it."""
import base64,gzip,json,subprocess,sys,urllib.request,urllib.parse,os
name,src,start,length,layout=sys.argv[1:6]
def put(tag,b): print("@@%s %d %s"%(tag,len(b),name)); s=base64.b64encode(b).decode(); [print("@"+s[i:i+4000]) for i in range(0,len(s),4000)]; print("@@end",flush=True)
def get(u): return urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":"filmbench"}),timeout=60).read()
if not src.startswith("http"):
    files=json.loads(get("https://archive.org/metadata/"+src))["files"]
    ok=[(int(f.get("size",0)),f["name"]) for f in files if f["name"].lower().rsplit(".",1)[-1] in("mp4","m4v","mkv","avi","ogv","mpg","mpeg","mov","webm","mp3","flac")]
    for s,n in sorted(ok): print("file",s,n)
    fit=[x for x in ok if x[0]<1_600_000_000] or ok
    src="https://archive.org/download/%s/%s"%(src,urllib.parse.quote(max(fit)[1]))
print("using",src)
subprocess.run(["curl","-sSLf","--retry","3","-o","film",src],check=True)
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
