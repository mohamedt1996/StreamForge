# Reference version of what the apps do: sound -> voice track -> best shift.
import numpy as np, re
SR=8000; N=256; HOP=160; FPS=SR/HOP; BANDS=20
def melbank():
    m=lambda f:2595*np.log10(1+f/700); im=lambda x:700*(10**(x/2595)-1)
    e=im(np.linspace(m(100),m(3900),BANDS+2)); f=np.arange(N//2+1)*SR/N; b=np.zeros((BANDS,N//2+1))
    for i in range(BANDS):
        b[i]=np.clip(np.minimum((f-e[i])/(e[i+1]-e[i]),(e[i+2]-f)/(e[i+2]-e[i+1])),0,None)
        if b[i].sum()==0: b[i][int(round(e[i+1]/(SR/N)))]=1
        b[i]/=b[i].sum()
    return b
MB=melbank(); W=np.hanning(N+1)[:N]
def logmel(x):
    x=x.astype(np.float32)/32768; n=1+(len(x)-N)//HOP
    if n<=0: return np.zeros((0,BANDS),np.float32)
    out=np.empty((n,BANDS),np.float32)
    for a in range(0,n,20000):
        k=np.arange(a,min(n,a+20000)); fr=x[k[:,None]*HOP+np.arange(N)]*W
        out[a:a+len(k)]=np.log(np.abs(np.fft.rfft(fr))**2@MB.T+1e-7)
    return out
def parse(txt):
    "cues as (start,end), without those that hold no speech"
    c=[]; T=r'(?:(\d+):)?(\d+):(\d+)[,.](\d+)'
    for blk in re.split(r'\n\s*\n',txt.replace('\r','')):
        m=re.search(T+r'\s*-->\s*'+T,blk)
        if not m: continue
        g=m.groups(); t=lambda h,mi,s,f:int(h or 0)*3600+int(mi)*60+int(s)+float('0.'+f)
        a,b=t(*g[:4]),t(*g[4:]); body=re.sub(r'<[^>]*>|\{[^}]*\}','',blk[m.end():]).strip()
        said=re.sub(r'\[[^\]]*\]|\([^)]*\)|[♪♫#].*','',body).strip(' -\n\t')
        if said and 0.1<b-a<15: c.append((a,b))
    return sorted(c)
RATES=[1,24/25*1.0,23.976/25,25/24,25/23.976,24/23.976,23.976/24]
