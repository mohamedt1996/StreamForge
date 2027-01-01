# Lining up subtitles with the voices

How StreamForge puts an addon's subtitle on the voices, and how that was taught and measured.

1. The player writes a piece of what it has already loaded to a small file (mpv's `dump-cache`), a second, silent player turns it into plain sound (8 kHz, the middle channel of surround sound).
2. `VoiceDetector` says 50 times a second how likely somebody is speaking: 20 loudness bands, four layers of 24 channels, about 11,000 weights of one byte.
3. `HeardVoices` tries every shift up to 60 seconds either way, and the speeds that come from 23.976, 24 and 25 pictures a second, and keeps the one where the subtitle's lines fall on the voices best.
4. `SyncPlan.sure` decides whether that is clear enough. If it isn't, more is listened to; nothing is moved on a guess.

Running it again (Linux, Python with numpy, onnxruntime and torch, and ffmpeg):

```bash
python3 films.py films.json                                       # open and public domain films with subtitles
python3 prep.py silero_vad_16k_sequence.onnx films.json 0 1 data  # bands and the teacher's opinion for each film
python3 train.py data                                             # voice.npz, net.json
python3 truth.py data                                             # which of the subtitles are right: truth.json
python3 steps.py data voice.npz truth.json net.json               # shifted and wrong subtitles, piece by piece as in the apps
python3 export.py net.json ../..                                  # VoiceWeights.kt and .swift, and the tests' numbers
```

`FOLD=0`, `1` or `2` before `train.py` holds back a third of the films, which `steps.py` then measures with; `FOLD=9` learns from all of them, for the apps.

Measured in January 2027 with the apps' own code, 9,000 simulated viewings of 12 films (15 versions) the detector had not learned from, up to ten minutes of sound each. The limits were chosen with the same films:

| | |
|---|---|
| Early, late (up to 30 s) or other speed, lined up | 90 % |
| of those within 0.2 s / 0.3 s | 84 % / 91 % |
| put 0.6 to 0.75 s off | 0.2 % |
| Subtitles of another film moved | 2 of 4,056 |
| Sound needed | half within 2 minutes, 9 in 10 within 5 |

The rest is left as it is: films where hardly anybody speaks or nearly everything is sung, and subtitles that were cut or retold.

The teacher is [Silero VAD](https://github.com/snakers4/silero-vad) (MIT); nothing of it is in the apps. `core.py` and `align.py` are the same steps in Python; the unit tests hold the apps' detector against `core.py`.
