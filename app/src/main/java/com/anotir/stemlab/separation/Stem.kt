package com.anotir.stemlab.separation

import androidx.annotation.DrawableRes
import com.anotir.stemlab.R

/** Every track the app knows how to produce. Which ones a song has depends on its [EngineType]. */
enum class Stem(val id: String, val label: String, val colorArgb: Long, @DrawableRes val icon: Int) {
    VOCALS("vocals", "Voz", 0xFFFF5C8A, R.drawable.ic_stem_vocals),
    DRUMS("drums", "Bateria", 0xFFFFB020, R.drawable.ic_stem_drums),
    BASS("bass", "Baixo", 0xFF3DDC97, R.drawable.ic_stem_bass),
    GUITAR("guitar", "Guitarra", 0xFFFF7A45, R.drawable.ic_stem_guitar),
    PIANO("piano", "Piano/Teclado", 0xFF4DD0E1, R.drawable.ic_stem_piano),
    OTHER("other", "Outros", 0xFF5B8CFF, R.drawable.ic_stem_other);

    val fileName: String get() = "$id.wav"
}

/** Separation engines the user can choose from when importing a song. */
enum class EngineType(
    val label: String,
    val description: String,
    /** Display order. */
    val stems: List<Stem>,
) {
    HIGH_QUALITY(
        "Alta qualidade",
        "6 faixas: voz, bateria, baixo, guitarra, piano e outros. Modelo HT-Demucs, o mesmo tipo usado por apps profissionais.",
        listOf(Stem.VOCALS, Stem.DRUMS, Stem.BASS, Stem.GUITAR, Stem.PIANO, Stem.OTHER),
    ),
    FAST(
        "Rápido",
        "4 faixas: voz, bateria, baixo e outros. Modelo Spleeter, leve, para celulares mais simples.",
        listOf(Stem.VOCALS, Stem.DRUMS, Stem.BASS, Stem.OTHER),
    );

    companion object {
        fun parse(name: String?) = entries.firstOrNull { it.name == name } ?: FAST
    }
}

/** Spleeter model precision. FP16 halves the download; FP32 is the fallback if a device lacks FP16 kernels. */
enum class ModelVariant(val suffix: String, val approxBytesPerStem: Long) {
    FP16(".fp16.onnx", 19_700_000L),
    FP32(".onnx", 39_400_000L);

    fun fileName(stem: Stem) = stem.id + suffix

    companion object {
        /** Output order of the Spleeter 4-stems models. */
        val SPLEETER_STEMS = listOf(Stem.VOCALS, Stem.DRUMS, Stem.BASS, Stem.OTHER)
    }
}

/** HT-Demucs 6-source export: output tensor order is fixed by the model. */
object Demucs {
    const val FILE_NAME = "htdemucs_6s_fp16weights.onnx"
    const val URL = "https://huggingface.co/StemSplitio/htdemucs-6s-onnx/resolve/main/$FILE_NAME"
    const val APPROX_BYTES = 136_000_000L
    const val SEGMENT = 343_980
    val OUTPUT_ORDER = listOf(Stem.DRUMS, Stem.BASS, Stem.OTHER, Stem.VOCALS, Stem.GUITAR, Stem.PIANO)
}
