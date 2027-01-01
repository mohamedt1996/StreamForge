# How far the surround sound of the test film is from the stereo one the subtitles were measured with.
import subprocess,sys,numpy as np
def pcm(f,ch): return np.frombuffer(subprocess.run(['ffmpeg','-v','error','-ss','100','-t','120','-i',f,*ch,'-ar','8000','-f','s16le','-'],stdout=subprocess.PIPE,check=True).stdout,np.int16).astype(float)
a=pcm(sys.argv[1],['-ac','1']); b=pcm(sys.argv[2],['-af','pan=mono|c0=FC']); n=min(len(a),len(b)); a=a[:n]; b=b[:n]; e=lambda x: np.abs(x)[:n//40*40].reshape(-1,40).mean(1); a=e(a); b=e(b); a-=a.mean(); b-=b.mean()
m=2*len(a); c=np.fft.irfft(np.fft.rfft(b,m)*np.conj(np.fft.rfft(a,m)),m); k=int(np.argmax(c)); k=k-m if k>m//2 else k; print(f'the surround sound comes {k*5} ms after the stereo one (match {c.max()/np.sqrt((a*a).sum()*(b*b).sum()):.2f})')
