"""What was heard in the room: room.py <recording> <the TV's soundtrack> <the phone's>. How much later the phone was."""
import sys, wave, numpy as np
def load(p):
    w = wave.open(p); d = np.frombuffer(w.readframes(w.getnframes()), "<i2").astype(float) / 32768
    return d.reshape(-1, w.getnchannels())[:, 0][::4], w.getframerate() // 4  # the noise ends at 4 kHz
room, sr = load(sys.argv[1]); tv, s1 = load(sys.argv[2]); ph, s2 = load(sys.argv[3]); assert sr == s1 == s2, (sr, s1, s2)
n = sr * 2; N = 1 << int(np.ceil(np.log2(len(tv) + n))); T, P = np.fft.rfft(tv, N), np.fft.rfft(ph, N); out = []
def find(F, w):
    c = np.fft.irfft(F * np.conj(np.fft.rfft(w, N)), N)[:len(tv)]; k = int(np.argmax(c)); return k / sr, c[k] / (np.std(c) + 1e-12)
for i in range(0, len(room) - n, n // 2):
    w = room[i:i + n]
    if w.std() < 1e-4: continue
    a, qa = find(T, w); b, qb = find(P, w)
    if qa > 8 and qb > 8: out.append((i / sr, (a - b) * 1000)); print("ROOM %5.1f s: TV at %.3f, phone at %.3f: phone %.0f ms later (%.0f, %.0f)" % (i / sr, a, b, (a - b) * 1000, qa, qb))
g = np.array([o for _, o in out])
if len(g): print("ROOM phone later than TV: median %.1f ms, 5%% %.1f, 95%% %.1f (%d windows)" % (np.median(g), *np.percentile(g, [5, 95]), len(g)))
else: print("ROOM nothing recognised, loudness", room.std())
