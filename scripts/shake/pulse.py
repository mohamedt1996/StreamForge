"""The judge, frame by frame, as FilmPulse.kt does it. Numbers in dB, frames of 20 ms."""
import math
AHEAD=20
def regular(S):
    """How regular the beats of the last 10 s are, 0 to 1."""
    import numpy as np
    if len(S)<250: return 0.0
    X=np.array(S).T; 
    def strength(x):
        # Only the louder 25 dB count.
        x=np.maximum(x,x.max()-25); return np.minimum(np.maximum(np.r_[0,x[2:]-x[:-2],0],0),12)
    q=[strength(x) for x in X]; out=0.0
    for s in (q[1],q[0]+q[1]+q[2]):
        # A song goes on all the time; a lone blast repeats nothing.
        k=s[:len(s)//50*50].reshape(-1,50).sum(1)
        if (k>=0.3*k.mean()).mean()<0.75: continue
        s=np.convolve(s,np.ones(3)/3,"same"); s=s-s.mean(); e=(s*s).sum()
        if e>=1:
            n=len(s); ac=np.correlate(s,s,"full")[n-1:]; out=max(out,(ac[15:130]/e*n/(n-np.arange(15,130))).max())
    return float(out)
class Pulse:
    K=dict(hold=0.098,loud=0.257,rough=1.162,top=0.165,bias=-2.95,stay=-1.2,tau=750,heat=0.0,free=0.15,beat=10.0,above=9.0,from_=0.3)
    def __init__(s,**k): s.k={**s.K,**k}; s.normal=-22.0; s.seen=0; s.warm=0.0; s.beat=0.0; s.usual=-60.0; s.less=0.0; s.S=[]; s.events=[]; s.reset()
    def reset(s): s.L=[];s.T=[];s.E=[];s.on=False;s.len=0;s.tired=False
    def feed(s,t,low,bass,mid):
        if s.T and not 0.005<t-s.T[-1]<0.1: s.reset()
        s.T.append(t); s.L.append(low)
        s.S.append((max(-60,low),max(-60,bass),max(-60,mid))); s.seen3=getattr(s,'seen3',0)+1
        if s.seen3%25==0 and s.k['beat']: s.S=s.S[-500:]; s.beat=regular(s.S); s.usual=sorted(x[0] for x in s.S)[len(s.S)*9//10]
        if mid>-50:
            r=0.03 if s.seen<3000 else 0.012
            s.normal+= r*0.9 if mid>s.normal else -r*0.1; s.seen+=1
        n=len(s.L)
        if n>=3: s.E.append(10*math.log10((10**(s.L[-3]/10)+10**(s.L[-2]/10)+10**(s.L[-1]/10))/3+1e-12)) # of frame n-2
        elif n==1: s.E.append(-120.0)
        i=n-2-AHEAD
        if i>=1:
            r=s.judge(i)
            if n>AHEAD+60:
                for a in(s.L,s.T,s.E): del a[:40]
            return r
    def score(s,i):
        w=sorted(s.E[i:i+AHEAD]); k=s.k
        rough=sum(min(10,abs(s.L[x]-(s.L[x-1]+s.L[x+1])/2)) for x in range(i,i+AHEAD))/AHEAD
        s.m=dict(hold=w[6],rough=min(3.5,rough),top=min(20,w[-1]-s.normal),normal=s.normal)
        return k["loud"]*min(12,w[6]-s.normal)+k["hold"]*w[6]+k["rough"]*s.m["rough"]+k["top"]*s.m["top"]+k["bias"]
    def judge(s,i):
        e=s.E[i]; raw=s.score(i); s.warm+=((1 if raw>0 else 0)-s.warm)/s.k['tau']; c=raw-s.k['heat']*max(0,s.warm-s.k['free'])
        if not s.on: s.less=s.k['beat']*max(0,s.beat-s.k['from_'])*max(0,min(1,(s.usual+s.k['above']-s.m['hold'])/s.k['above']))
        c-=s.less
        if not s.on:
            if s.tired:
                if c<s.k["stay"]: s.tired=False
                return 0.0
            if c<=0: return 0.0
            s.on=True; s.len=0; s.events.append([s.T[i],s.T[i],s.m,e,c])
        else:
            s.len+=1
            if c<s.k["stay"]: s.on=False; return 0.0
            if s.len>750: s.on=False; s.tired=True; return 0.0
            s.events[-1][1]=s.T[i]; s.events[-1][3]=max(s.events[-1][3],e); s.events[-1][4]=max(s.events[-1][4],c)
        return max(0.0,min(1.0,(e-0.33*(s.normal+25)+26)/22))*(1 if s.len<200 else max(0.35,1-(s.len-200)/400*0.65))
def levels(n):
    import numpy as np
    from feat import feats
    f=np.maximum(feats(f"films/{n}.opus"),-120); return 10*np.log10(10**(f[:,0]/10)+10**(f[:,3]/10)+1e-12),f[:,1],f[:,2]
def run(n,gain=0,**k):
    L,B,M=levels(n); p=Pulse(**k)
    return p,[p.feed(i*.02,float(l)+gain,float(b)+gain,float(m)+gain) for i,(l,b,m) in enumerate(zip(L,B,M))]
