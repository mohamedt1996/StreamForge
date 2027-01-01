import subprocess,sys,re,os,numpy as np
M="0.5*FL+0.5*FR+0.7*FC+0.35*BL+0.35*BR"
GRAPH=("aformat=sample_fmts=fltp:channel_layouts=5.1,pan=stereo|FL={m}|FR=LFE,aresample=8000,pan=4.0|FL=FL|FR=FL|FC=FL|BC=FR,"
 "lowpass=f=70:c=FL,lowpass=f=70:c=FL,highpass=f=80:c=FR,lowpass=f=250:c=FR,highpass=f=400:c=FC,lowpass=f=3000:c=FC,"
 "astats=metadata=1:reset=1:measure_perchannel=RMS_level:measure_overall=none,ametadata=mode=print:file=-").format(m=M)
def feats(path):
    c=path+".npy"
    if os.path.exists(c): return np.load(c)
    o=subprocess.run(["ffmpeg","-v","error","-i",path,"-af","asetnsamples=n=960:p=0,"+GRAPH,"-f","null","-"],capture_output=True,text=True)
    if o.stderr: print(o.stderr[:300])
    v=[-120.0 if x in("-inf","nan") else float(x) for x in re.findall(r"RMS_level=(\S+)",o.stdout)]
    a=np.array(v,dtype=np.float32).reshape(-1,4); np.save(c,a); return a
if __name__=="__main__":
    for p in sys.argv[1:]:
        a=feats(p); print(p,a.shape,len(a)*0.02,"s; median/95/99.5 per band",np.percentile(a,50,0).round(1),np.percentile(a,95,0).round(1),np.percentile(a,99.5,0).round(1))
