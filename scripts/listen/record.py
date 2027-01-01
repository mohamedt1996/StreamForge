"""record.py <device> <file>: until Ctrl-C."""
import sys, wave, signal, time, sounddevice as sd
print(sd.query_devices())
w = wave.open(sys.argv[2], "wb"); w.setnchannels(1); w.setsampwidth(2); w.setframerate(48000)
def got(data, n, t, status): w.writeframes(bytes(data))
stop = []; signal.signal(signal.SIGINT, lambda *a: stop.append(1))
with sd.RawInputStream(device=sys.argv[1], channels=1, samplerate=48000, dtype="int16", callback=got):
    while not stop: time.sleep(0.1)
w.close()
