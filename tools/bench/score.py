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
    candidates = {
        "vocals  MDX Voc_FT": (ref["vocals"], ["vocals"]),
        "accomp  MDX Voc_FT": (ref["accompaniment"], ["accompaniment"]),
        "drums   Demucs on instrumental": (ref["drums"], ["drums"]),
        "bass    Demucs on instrumental": (ref["bass"], ["bass"]),
        "other   Demucs on instrumental": (ref["other"], ["other", "guitar", "piano"]),
        "FAST vocals = kara lead + demucs backing": (ref["vocals"], ["f_lead", "f_backing"]),
        "FAST vocals lead only": (ref["vocals"], ["f_lead"]),
        "FAST accomp": (ref["accompaniment"], ["f_drums", "f_bass", "f_other", "f_guitar", "f_piano"]),
        "FAST drums": (ref["drums"], ["f_drums"]),
        "FAST bass": (ref["bass"], ["f_bass"]),
        "FAST other": (ref["other"], ["f_other", "f_guitar", "f_piano"]),
    }
    scores = {}
    for label, (reference, names) in candidates.items():
        if all(os.path.exists(f"{e}/{n}.wav") for n in names):
            scores[label] = sdr(reference, sum(est(n) for n in names))
    if os.path.exists(f"{e}/lead.wav"):
        scores["lead+backing == vocals"] = sdr(est("vocals"), est("lead") + est("nonlead"))
    print(f"SCORE track={track}")
    for k, v in scores.items():
        rows.setdefault(k, []).append(v)
        print(f"SCORE   {k:34s} {v:6.2f} dB")
print(f"SCORE mean over tracks ({out})")
for k, v in rows.items():
    print(f"SCORE   {k:34s} {np.mean(v):6.2f} dB")
