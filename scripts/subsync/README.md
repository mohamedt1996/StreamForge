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
python3 eval.py data voice.npz                                    # shifted and wrong subtitles; truth.json
python3 steps.py data voice.npz truth.json                        # the same, piece by piece as in the apps
python3 export.py net.json ../..                                  # VoiceWeights.kt and .swift, and the tests' numbers
```

The teacher is [Silero VAD](https://github.com/snakers4/silero-vad) (MIT); nothing of it is in the apps. `align.py` and `core.py` are what the Kotlin and Swift code do, and the unit tests hold them against each other.
