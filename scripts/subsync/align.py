import numpy as np
RATES=[1,25/24,25/23.976,24/25,23.976/25,24/23.976,23.976/24]
def mask(cues,rate,t0,n,step):
    "share of each bin that is under a subtitle; t0 = time of bin 0"
    m=np.zeros(n+1)
    for a,b in cues:
        a=(a*rate-t0)/step; b=(b*rate-t0)/step
        if b<=0 or a>=n: continue
        a=max(a,0); b=min(b,n); i,j=int(a),int(b)
        if i==j: m[i]+=b-a
        else: m[i]+=i+1-a; m[i+1:j]+=1; m[j]+=b-j
    return np.minimum(m[:n],1)
def corr(v,ok,t0,cues,rate,lo,hi,step):
    "normalised correlation for each shift from lo to hi (seconds, whole steps)"
    L0,L1=int(round(lo/step)),int(round(hi/step)); n=len(v)
    m=mask(cues,rate,t0-hi if False else t0-L1*step,n+(L1-L0),step) # bin for shift d starts at index L1-d
    N=ok.sum(); z=np.where(ok,v,0); z=np.where(ok,z-z.sum()/N,0); f=len(m)+n; f=1<<int(np.ceil(np.log2(f)))
    M=np.fft.rfft(m,f); M2=np.fft.rfft(m*m,f)
    c=lambda A,B: np.fft.irfft(A*np.conj(np.fft.rfft(B,f)),f)[:L1-L0+1]
    s=c(M,z); mm=c(M,ok.astype(float))/N; m2=c(M2,ok.astype(float))/N
    sd=np.sqrt(np.maximum(m2-mm*mm,1e-9)); r=s/N/sd/np.sqrt((z*z).sum()/N+1e-12)
    r=np.where(sd<0.15,-1,r) # hardly any subtitle, or all subtitle: nothing to go by
    return r[::-1],(np.arange(L0,L1+1))*step
def align(v,ok,t0,cues,fps=50,reach=60,rates=RATES,coarse=5):
    "v: voice track, ok: which bins were heard. Returns (shift, rate, score, runner-up, score at no shift)"
    n=len(v)//coarse*coarse; k=ok[:n].reshape(-1,coarse).all(1); c=np.where(k,np.where(ok[:n],v[:n],0).reshape(-1,coarse).mean(1),0); step=coarse/fps
    best=[]
    for r in rates:
        q,d=corr(c,k,t0,cues,r,-reach,reach,step); best.append((q,d,r))
    tops=[]
    for q,d,r in best:
        q=q-0.0 if r==1 else q-0.0
        i=int(np.argmax(q)); tops.append((q[i],d[i],r))
    tops.sort(reverse=True); s,d,r=tops[0]
    # runner-up: the best that means another time for the middle of what was heard
    mid=t0+n/fps/2; here=(mid-d)/r; second=-1
    for q,dd,rr in best:
        far=np.abs((mid-dd)/rr-here)>1.0; second=max(second,q[far].max() if far.any() else -1)
    q0=best[[x[2] for x in best].index(1)]; at0=q0[0][np.argmin(abs(q0[1]))]
    q,dd=corr(v,ok,t0,cues,r,d-0.4,d+0.4,1/fps); i=int(np.argmax(q)); 
    return float(dd[i]),r,float(s),float(second),float(at0)
