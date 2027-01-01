# net.json (or a log with its NET line) -> VoiceWeights.kt and .swift, and what the apps' tests expect.
# python3 export.py net.json path/to/StreamForge
import base64,json,math,pathlib,re,sys,numpy as np
sys.path.insert(0,str(pathlib.Path(__file__).parent)); import core
text=open(sys.argv[1]).read(); app=pathlib.Path(sys.argv[2])
net=json.loads(re.search(r'^(?:NET )?(\{.*"blob".*\})\s*$',text,re.M)[1]); ch,dil,scales,blob=net['ch'],net['dil'],net['scales'],net['blob']
raw=np.frombuffer(base64.b64decode(blob),np.int8).astype(float); at=0; part=0
def take(*shape):
    global at,part; n=int(np.prod(shape)); w=raw[at:at+n].reshape(shape)*scales[part]; at+=n; part+=1; return w
layers=[(take(ch,20 if i==0 else ch,5),take(ch),d) for i,d in enumerate(dil)]+[(take(1,ch,1),take(1),1)]; assert at==len(raw) and part==len(scales)
def run(lm):
    x=(lm-lm.mean(0))/3; x=x.T.astype(float); n=x.shape[1]
    for l,(w,b,d) in enumerate(layers):
        k=w.shape[2]; p=np.pad(x,((0,0),(k//2*d,k//2*d))); y=b[:,None]+sum(w[:,:,j]@p[:,j*d:j*d+n] for j in range(k)); x=np.maximum(y,0) if l<len(layers)-1 else y
    return 1/(1+np.exp(-x[0]))
def sound():
    s=1; out=[]
    for i in range(8000*12):
        s=(s*1103515245+12345)&0x7fffffff; t=i/8000; v=(s/0x7fffffff-.5)*.01
        if 4<=t<=8: p=2*math.pi*(130*t+4*math.sin(2*math.pi*.7*t)); v+=sum(math.sin(h*p)/h for h in range(1,21))*(.5-.5*math.cos(2*math.pi*4*t))*.15
        out.append(v)
    return np.array(out)*32768
if __name__=='__main__':
    v=run(core.logmel(sound())); at=[20,100,150,190,210,250,300,330,370,395,420,500,580]; print({i:round(float(v[i]),3) for i in at})
    num=lambda f:', '.join(f'{x:.9g}{f}' for x in scales); gaps=', '.join(map(str,dil)); lines=[blob[i:i+150] for i in range(0,len(blob),150)]
    (app/'android/app/src/main/java/com/mohamedt/streamforge/player/VoiceWeights.kt').write_text(f'''package com.mohamedt.streamforge.player

/** What [VoiceNet] learned: one signed byte for each weight. Written by scripts/subsync/export.py. */
internal object VoiceWeights {{
    const val CHANNELS = {ch}
    val GAPS = intArrayOf({gaps})
    val SCALES = floatArrayOf({num("f")})
    const val DATA = "" +
'''+' +\n'.join(f'        "{x}"' for x in lines)+'\n}\n')
    (app/'Sources/Shared/Player/VoiceWeights.swift').write_text(f'''/// What `VoiceNet` learned: one signed byte for each weight. Written by scripts/subsync/export.py.
enum VoiceWeights {{
    static let channels = {ch}
    static let gaps = [{gaps}]
    static let scales: [Float] = [{num("")}]
    static let data = """
'''+'\n'.join(f'    {x}\\' for x in lines[:-1])+f'\n    {lines[-1]}\n    """\n}}\n')
    for p,a,b in((app/'Tests/SubtitleSyncTests.swift',r'(static let expected: \[Int: Float\] = \[).*(\])',lambda i:f'{i}: {v[i]:.3f}'),(app/'android/app/src/test/java/com/mohamedt/streamforge/SubtitleSyncTests.kt',r'(val EXPECTED = mapOf\().*(\))',lambda i:f'{i} to {v[i]:.3f}f')):
        s=p.read_text(); s,n=re.subn(a,lambda m:m[1]+', '.join(map(b,at))+m[2],s); assert n==1; p.write_text(s)
