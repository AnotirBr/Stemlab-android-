"""Writes N vocal-heavy MUSDB18 excerpts (mixture + reference stems) as 16-bit WAV folders."""
import os
import sys

import musdb
import numpy as np
import soundfile as sf

out, count = sys.argv[1], int(sys.argv[2])
db = musdb.DB(download=True, subsets="test")
tracks = sorted(db.tracks, key=lambda t: -float(np.abs(t.targets["vocals"].audio).mean()))
for t in tracks[:count]:
    d = os.path.join(out, "".join(c if c.isalnum() else "_" for c in t.name))
    os.makedirs(d, exist_ok=True)
    sf.write(f"{d}/mixture.wav", t.audio, 44100, subtype="PCM_16")
    for k in ["vocals", "drums", "bass", "other", "accompaniment"]:
        sf.write(f"{d}/{k}.wav", t.targets[k].audio, 44100, subtype="PCM_16")
    print("prepared", d, t.audio.shape)

# One longer track (all excerpts back to back) for timing chunk-level parallelism.
long_dir = os.path.join(out, "_long")
os.makedirs(long_dir, exist_ok=True)
sf.write(f"{long_dir}/mixture.wav", np.concatenate([t.audio for t in tracks[:count]]), 44100, subtype="PCM_16")
