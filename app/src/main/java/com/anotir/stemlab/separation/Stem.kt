package com.anotir.stemlab.separation

import androidx.annotation.DrawableRes
import com.anotir.stemlab.R
import com.anotir.stemlab.dsp.MdxConfig

/**
 * Every track the app knows how to produce, in mixer display order.
 * Which ones a song has is decided by the files on disk, so older songs keep working.
 */
enum class Stem(val id: String, val label: String, val colorArgb: Long, @DrawableRes val icon: Int) {
    LEAD_VOCALS("lead", "Voz principal", 0xFFFF5C8A, R.drawable.ic_stem_vocals),
    BACKING_VOCALS("backing", "Vozes de apoio", 0xFFE879F9, R.drawable.ic_stem_backing),
    HARMONY("harmony", "2ª voz (gerada)", 0xFFFDE047, R.drawable.ic_stem_harmony),
    VOCALS("vocals", "Voz", 0xFFFF5C8A, R.drawable.ic_stem_vocals),
    DRUMS("drums", "Bateria", 0xFFFFB020, R.drawable.ic_stem_drums),
    BASS("bass", "Baixo", 0xFF3DDC97, R.drawable.ic_stem_bass),
    GUITAR("guitar", "Guitarra/Violão", 0xFFFF7A45, R.drawable.ic_stem_guitar),
    PIANO("piano", "Piano/Teclado", 0xFF4DD0E1, R.drawable.ic_stem_piano),
    OTHER("other", "Outros", 0xFF5B8CFF, R.drawable.ic_stem_other),
    /** Everything except the voice; hidden once the individual instruments exist. */
    INSTRUMENTAL("instrumental", "Instrumental", 0xFF94A3B8, R.drawable.ic_stem_other);

    val fileName: String get() = "$id.wav"
    val isVoice: Boolean get() = this == LEAD_VOCALS || this == BACKING_VOCALS || this == HARMONY || this == VOCALS

    /** Short name for "Sem …" presets. */
    val shortLabel: String get() = when (this) {
        LEAD_VOCALS -> "voz principal"
        BACKING_VOCALS -> "vozes de apoio"
        HARMONY -> "2ª voz"
        GUITAR -> "guitarra"
        PIANO -> "piano"
        else -> label.lowercase()
    }
}

/** Separation engines the user can choose from when importing a song. */
enum class EngineType(
    val label: String,
    val description: String,
    /** Stems shown in the import sheet preview. */
    val stems: List<Stem>,
    /** Initial guess of processing time ÷ song duration; replaced by what this phone actually measures. */
    val defaultSpeedFactor: Float,
) {
    HIGH_QUALITY(
        "Completo",
        "Voz principal, vozes de apoio, bateria, baixo, guitarra, piano e outros. Voz e instrumental ficam prontos primeiro; os instrumentos chegam depois.",
        listOf(Stem.LEAD_VOCALS, Stem.BACKING_VOCALS, Stem.DRUMS, Stem.BASS, Stem.GUITAR, Stem.PIANO, Stem.OTHER),
        1.3f,
    ),
    VOICES(
        "Vozes",
        "Voz principal, vozes de apoio e instrumental, com a mesma qualidade de voz do Completo. Ideal para cantar e criar a 2ª voz.",
        listOf(Stem.LEAD_VOCALS, Stem.BACKING_VOCALS, Stem.INSTRUMENTAL),
        0.45f,
    ),
    FAST(
        "Rápido",
        "Voz, bateria, baixo e outros. Modelo leve, para celulares mais simples.",
        listOf(Stem.VOCALS, Stem.DRUMS, Stem.BASS, Stem.OTHER),
        0.25f,
    );

    companion object {
        fun parse(name: String?) = entries.firstOrNull { it.name == name } ?: FAST
    }
}

/** A downloadable ONNX model. */
data class ModelSpec(val fileName: String, val url: String, val approxBytes: Long)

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
    val SPEC = ModelSpec(
        "htdemucs_6s_fp16weights.onnx",
        "https://huggingface.co/StemSplitio/htdemucs-6s-onnx/resolve/main/htdemucs_6s_fp16weights.onnx",
        136_000_000L,
    )
    const val SEGMENT = 343_980
    /** `null` = discarded (the vocal residue left in the instrumental). */
    val OUTPUT_ORDER = listOf(Stem.DRUMS, Stem.BASS, Stem.OTHER, null, Stem.GUITAR, Stem.PIANO)
}

/** UVR MDX-Net models (MIT), mirrored on Hugging Face. */
object Mdx {
    private const val BASE = "https://huggingface.co/masszhou/mdxnet/resolve/main"
    val VOCALS = ModelSpec("UVR-MDX-NET-Voc_FT.onnx", "$BASE/UVR-MDX-NET-Voc_FT.onnx", 66_800_000L) to MdxConfig.VOC_FT
    val KARAOKE = ModelSpec("UVR_MDXNET_KARA_2.onnx", "$BASE/UVR_MDXNET_KARA_2.onnx", 52_800_000L) to MdxConfig.KARAOKE_2
}
