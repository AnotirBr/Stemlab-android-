package com.anotir.stemlab.separation

/** The four tracks produced by the Spleeter 4-stems model, in model output order. */
enum class Stem(val id: String, val label: String, val colorArgb: Long) {
    VOCALS("vocals", "Voz", 0xFFFF5C8A),
    DRUMS("drums", "Bateria", 0xFFFFB020),
    BASS("bass", "Baixo", 0xFF3DDC97),
    OTHER("other", "Outros instrumentos", 0xFF5B8CFF);

    val fileName: String get() = "$id.wav"
}

/** Model precision. FP16 halves the download; FP32 is the fallback if a device lacks FP16 kernels. */
enum class ModelVariant(val suffix: String, val approxBytesPerStem: Long) {
    FP16(".fp16.onnx", 19_700_000L),
    FP32(".onnx", 39_400_000L);

    fun fileName(stem: Stem) = stem.id + suffix
}
