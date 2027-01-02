"""Finds the shift and the speed that put a subtitle on the voices, and says whether that is clear. SubtitleMatch and SyncPlan do the same."""
import numpy as np
from collections import namedtuple
RATES=[1,25/24,25/23.976,24/25,23.976/25]; REACH,STEP=60,.1
Fit=namedtuple('Fit','shift rate score lead margin lines')
def merge(cues):
    "without overlaps, in order"
    out=[]
    for a,b in sorted(cues):
        if out and a<=out[-1][1]: out[-1][1]=max(out[-1][1],b)
        else: out.append([a,b])
    return np.array(out,float).reshape(-1,2)
class Heard:
    "Voices from t0 on (0 to 1, fps times a second). Sums from the start make one shift cost one look-up per subtitle."
    def __init__(s,v,t0,fps=50):
        s.v,s.t0,s.fps,s.n=v,t0,fps,len(v); z=v-v.mean(); s.sd=z.std()+1e-9; s.Z=np.concatenate([[0],np.cumsum(z)]); s.turns=int(np.sum(np.diff((v>.5).astype(int),prepend=0)==1))
    def at(s,t):
        x=np.clip((t-s.t0)*s.fps,0,s.n); i=np.minimum(x.astype(int),s.n-1); return s.Z[i]+(s.Z[i+1]-s.Z[i])*(x-i),x
    def score(s,cues,rate,shifts):
        c=cues*rate; c=c[(c[:,1]>s.t0-shifts.max())&(c[:,0]<s.t0+s.n/s.fps-shifts.min())]
        if len(c)==0: return np.full(len(shifts),-1.)
        (za,xa),(zb,xb)=s.at(c[None,:,0]+shifts[:,None]),s.at(c[None,:,1]+shifts[:,None]); m=(xb-xa).sum(1)/s.n; sd=np.sqrt(np.maximum(m-m*m,0))
        return np.where(sd<.2,-1,(zb-za).sum(1)/s.n/np.maximum(sd,.2)/s.sd)
def align(h,cues,reach=REACH):
    d=np.arange(-round(reach/STEP),round(reach/STEP)+1)*STEP; mid=h.t0+h.n/h.fps/2
    q=[np.where((i>0)&(np.abs(d)>reach/2+1e-6),-1,h.score(cues,r,d)) for i,r in enumerate(RATES)]
    i,j=max(((i,int(np.argmax(x))) for i,x in enumerate(q)),key=lambda p:q[p[0]][p[1]]-(.02 if p[0] else 0)); here=(mid-d[j])/RATES[i]
    elsewhere=max(x[np.abs((mid-d)/r-here)>1].max(initial=-1) for x,r in zip(q,RATES)); speed=max(x.max() for k,x in enumerate(q) if (k+1)//2!=(i+1)//2)
    f=d[j]+np.arange(-10,11)*.02; x=h.score(cues,RATES[i],f); k=int(np.argmax(x)); top=max(q[i][j],x[k]); c=cues*RATES[i]+f[k]
    return Fit(float(f[k]),RATES[i],float(top),float(top-elsewhere),float(top-speed),min(h.turns,int(np.sum((c[:,1]>h.t0)&(c[:,0]<h.t0+h.n/h.fps)))))
def sure(fit,seconds): return fit.score>=.36 and fit.lead*seconds**.5>=1.5 and fit.margin>=.05 and fit.lines>=12
