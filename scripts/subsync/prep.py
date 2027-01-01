# One film -> what the detector sees (log bands), the reference detector's opinion, and the subtitle's times.
import sys,os,subprocess,numpy as np,json,urllib.request,onnxruntime as ort,time
sys.path.insert(0,os.path.dirname(__file__)); import core
def fetch(u):
    for i in range(4):
        try: return urllib.request.urlopen(urllib.request.Request(u,headers={'User-Agent':'subtitle-timing-test/1.0 (automated test)'}),timeout=90).read()
        except Exception as e: err=e; time.sleep(20*(i+1))
    raise err
def text(b):
    for e in ('utf-8-sig','cp1252','latin1'):
        try: return b.decode(e)
        except UnicodeDecodeError: pass
def silero(x):
    s=ort.InferenceSession(SV,providers=['CPUExecutionProvider']); n=len(x)//512; x=x[:n*512].astype(np.float32)/32768
    p=np.concatenate([np.zeros(64,np.float32),x]); fr=np.stack([p[i*512:i*512+576] for i in range(n)]); h=np.zeros((1,1,128),np.float32); c=h.copy(); out=[]
    for a in range(0,n,4000):
        o,h,c=s.run(None,{'input':fr[a:a+4000],'h':h,'c':c}); out.append(o.reshape(-1))
    return np.concatenate(out)
def run(name,video,subs,out):
    t=time.time(); src=video
    if video.startswith('http'):
        src='/tmp/film.bin'; subprocess.run(['curl','-sSL','--retry','4','--retry-delay','15','-A','subtitle-timing-test/1.0 (automated test)','-o',src,video],check=True)
    pcm=lambda r: np.frombuffer(subprocess.run(['ffmpeg','-v','error','-i',src,'-map','0:a:0','-ac','1','-ar',str(r),'-f','s16le','-'],stdout=subprocess.PIPE,check=True).stdout,np.int16)
    x=pcm(8000); lm=core.logmel(x); sv=silero(pcm(16000))
    k=(np.arange(len(lm))*core.HOP+core.N/2)/core.SR; sp=np.interp(k,(np.arange(len(sv))+.5)*512/16000,sv)
    cues={}
    for l,u in subs.items():
        try: cues[l]=core.parse(text(fetch(u) if u.startswith('http') else open(u,'rb').read()))
        except Exception as e: print('  no',l,e)
    np.savez_compressed(out,lm=lm.astype(np.float16),sv=sp.astype(np.float16),cues=json.dumps(cues))
    print(f'{name}: {len(lm)/core.FPS/60:.0f} min, speech {np.mean(sp>.5)*100:.0f}%, subtitles {({l:len(c) for l,c in cues.items()})}, {time.time()-t:.0f} s',flush=True)
if __name__=='__main__':
    SV=sys.argv[1]; films=json.load(open(sys.argv[2])); i,n=int(sys.argv[3]),int(sys.argv[4]); os.makedirs(sys.argv[5],exist_ok=True)
    for f in films[i::n]:
        o=f"{sys.argv[5]}/{f['name']}.npz"
        if os.path.exists(o): continue
        try: run(f['name'],f['video'],f['subs'],o)
        except Exception as e: print(f['name'],'failed:',repr(e)[:300],flush=True)
