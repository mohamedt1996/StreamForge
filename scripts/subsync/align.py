"Finds the shift (and speed) that puts the subtitles on the voices. The apps do exactly this."
import numpy as np
RATES=[1,25/24,25/23.976,24/25,23.976/25]
def merge(cues):
    out=[]
    for a,b in sorted(cues):
        if out and a<=out[-1][1]+0.0: out[-1][1]=max(out[-1][1],b)
        else: out.append([a,b])
    return np.array(out,float).reshape(-1,2)
class Heard:
    "prefix sums of the voice track, so a shift costs one look-up per subtitle instead of one per moment"
    def __init__(s,v,ok,t0,fps=50):
        s.t0,s.fps,s.n=t0,fps,len(v); N=ok.sum(); z=np.where(ok,v,0.); m=z.sum()/max(1,N); z=np.where(ok,z-m,0.)
        s.N=N; s.sd=np.sqrt((z*z).sum()/max(1,N))+1e-9; s.Z=np.concatenate([[0],np.cumsum(z)]); s.C=np.concatenate([[0],np.cumsum(ok.astype(float))])
    def at(s,P,t):
        x=np.clip((t-s.t0)*s.fps,0,s.n); i=np.minimum(x.astype(int),s.n-1); return P[i]+(P[i+1]-P[i])*(x-i)
    def score(s,cues,rate,shifts):
        c=cues*rate; lo,hi=s.t0-shifts.max(),s.t0+s.n/s.fps-shifts.min(); c=c[(c[:,1]>lo)&(c[:,0]<hi)]
        if len(c)==0: return np.full(len(shifts),-1.)
        a=c[None,:,0]+shifts[:,None]; b=c[None,:,1]+shifts[:,None]
        q=(s.at(s.Z,b)-s.at(s.Z,a)).sum(1)/s.N; m=(s.at(s.C,b)-s.at(s.C,a)).sum(1)/s.N; sd=np.sqrt(np.maximum(m-m*m,0))
        return np.where(sd<.2,-1,q/np.maximum(sd,.2)/s.sd)
def align(h,cues,reach=60,step=.1,rates=RATES):
    "(shift, rate, score, runner-up, score of the subtitle as it is)"
    d=np.arange(-int(reach/step),int(reach/step)+1)*step; mid=h.t0+h.n/h.fps/2; q=[h.score(cues,r,d) for r in rates]
    i,j=max(((i,int(np.argmax(x))) for i,x in enumerate(q)),key=lambda p:q[p[0]][p[1]]-(0 if p[0]==0 else .02)); best=q[i][j]; here=(mid-d[j])/rates[i]
    second=max((x[np.abs((mid-d)/r-here)>1].max(initial=-1) for x,r in zip(q,rates)))
    f=d[j]+np.arange(-10,11)*.02; x=h.score(cues,rates[i],f); k=int(np.argmax(x))
    return float(f[k]),rates[i],float(max(best,x[k])),float(second),float(h.score(cues,1,np.zeros(1))[0])
