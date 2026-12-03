"""Signal-to-distortion ratio of every estimate against the MUSDB references (higher is better)."""
import os
import sys

import numpy as np
import soundfile as sf

data, out = sys.argv[1], sys.argv[2]


def load(path):
    x, _ = sf.read(path, dtype="float32", always_2d=True)
    return x


def sdr(ref, est):
    n = min(len(ref), len(est))
    ref, est = ref[:n], est[:n]
    return 10 * np.log10((np.sum(ref**2) + 1e-9) / (np.sum((ref - est) ** 2) + 1e-9))


rows = {}
for track in sorted(os.listdir(out)):
    r, e = os.path.join(data, track), os.path.join(out, track)
    if not os.path.exists(f"{e}/vocals.wav"):
        continue
    ref = {k: load(f"{r}/{k}.wav") for k in ["vocals", "drums", "bass", "other", "accompaniment"]}
    est = lambda name: load(f"{e}/{name}.wav")
    scores = {
        "vocals  MDX Voc_FT": sdr(ref["vocals"], est("vocals")),
        "vocals  MDX Voc_FT+denoise": sdr(ref["vocals"], est("vocals_dn")),
        "vocals  Demucs on mix": sdr(ref["vocals"], est("d_vocals")),
        "accomp  MDX Voc_FT": sdr(ref["accompaniment"], est("accompaniment")),
        "lead+backing == vocals": sdr(est("vocals"), est("lead") + est("nonlead")),
        "drums   Demucs on instrumental": sdr(ref["drums"], est("drums")),
        "drums   Demucs on mix": sdr(ref["drums"], est("d_drums")),
        "bass    Demucs on instrumental": sdr(ref["bass"], est("bass")),
        "bass    Demucs on mix": sdr(ref["bass"], est("d_bass")),
        "other   Demucs on instrumental": sdr(ref["other"], est("other") + est("guitar") + est("piano")),
        "other   Demucs on mix": sdr(ref["other"], est("d_other") + est("d_guitar") + est("d_piano")),
    }
    print(f"SCORE track={track}")
    for k, v in scores.items():
        rows.setdefault(k, []).append(v)
        print(f"SCORE   {k:34s} {v:6.2f} dB")
print("SCORE mean over tracks")
for k, v in rows.items():
    print(f"SCORE   {k:34s} {np.mean(v):6.2f} dB")
