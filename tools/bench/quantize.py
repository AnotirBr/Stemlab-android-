"""
Builds int8 versions of the separation models and checks they still load.

- MDX-Net (Voc_FT, Karaoke 2): static QDQ quantisation of Conv/MatMul/Gemm, calibrated on real
  spectrogram chunks computed exactly like the app (torch-style centred STFT, low bins zeroed).
- HT-Demucs: dynamic int8 quantisation of the transformer MatMuls only (the in-graph STFT and
  convolutions stay fp32, they are sensitive and cheap enough).

Usage: quantize.py <modelsDir> <dataDir>
"""
import glob
import os
import sys

import numpy as np
import onnxruntime as ort
import soundfile as sf
from onnxruntime.quantization import (
    CalibrationDataReader,
    CalibrationMethod,
    QuantFormat,
    QuantType,
    quantize_dynamic,
    quantize_static,
)
from onnxruntime.quantization.shape_inference import quant_pre_process

models, data = sys.argv[1], sys.argv[2]


def mdx_tensors(path, n_fft, dim_f, dim_t, hop=1024, max_chunks=3):
    wav, _ = sf.read(path, dtype="float32", always_2d=True)
    x = wav.T
    chunk = hop * (dim_t - 1)
    trim = n_fft // 2
    gen = chunk - 2 * trim
    padded = np.pad(x, ((0, 0), (trim, trim + chunk)))
    win = (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(n_fft) / n_fft)).astype(np.float32)
    out = []
    for start in list(range(0, x.shape[1], gen))[:max_chunks]:
        seg = padded[:, start:start + chunk]
        segp = np.pad(seg, ((0, 0), (n_fft // 2, n_fft // 2)), mode="reflect")
        frames = np.stack([segp[:, t * hop:t * hop + n_fft] * win for t in range(dim_t)], -1)
        spec = np.fft.rfft(frames, axis=1)[:, :dim_f, :]
        tensor = np.stack([spec[0].real, spec[0].imag, spec[1].real, spec[1].imag])[None].astype(np.float32)
        tensor[:, :, :3, :] = 0
        out.append(tensor)
    return out


class Reader(CalibrationDataReader):
    def __init__(self, name, tensors):
        self.it = iter([{name: t} for t in tensors])

    def get_next(self):
        return next(self.it, None)


def static_mdx(src, dst, n_fft, dim_f, dim_t, stem):
    tensors = []
    for track in sorted(glob.glob(f"{data}/*/")):
        tensors += mdx_tensors(os.path.join(track, stem), n_fft, dim_f, dim_t, max_chunks=2)
    name = ort.InferenceSession(src, providers=["CPUExecutionProvider"]).get_inputs()[0].name
    pre = dst + ".pre.onnx"
    quant_pre_process(src, pre)
    quantize_static(
        pre,
        dst,
        Reader(name, tensors),
        quant_format=QuantFormat.QDQ,
        per_channel=True,
        weight_type=QuantType.QInt8,
        activation_type=QuantType.QUInt8,
        op_types_to_quantize=["Conv", "MatMul", "Gemm"],
        calibrate_method=CalibrationMethod.MinMax,
    )
    os.remove(pre)


def check(path):
    s = ort.InferenceSession(path, providers=["CPUExecutionProvider"])
    print("QUANT ok", os.path.basename(path), f"{os.path.getsize(path) / 1e6:.1f} MB", [i.shape for i in s.get_inputs()])


static_mdx(f"{models}/UVR-MDX-NET-Voc_FT.onnx", f"{models}/UVR-MDX-NET-Voc_FT.int8.onnx", 7680, 3072, 256, "mixture.wav")
check(f"{models}/UVR-MDX-NET-Voc_FT.int8.onnx")
static_mdx(f"{models}/UVR_MDXNET_KARA_2.onnx", f"{models}/UVR_MDXNET_KARA_2.int8.onnx", 5120, 2048, 256, "vocals.wav")
check(f"{models}/UVR_MDXNET_KARA_2.int8.onnx")
quantize_dynamic(
    f"{models}/htdemucs_6s.onnx",
    f"{models}/htdemucs_6s_fp16weights.int8.onnx",
    op_types_to_quantize=["MatMul"],
    weight_type=QuantType.QInt8,
)
check(f"{models}/htdemucs_6s_fp16weights.int8.onnx")
