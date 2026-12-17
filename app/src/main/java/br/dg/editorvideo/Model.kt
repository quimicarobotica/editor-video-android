package br.dg.editorvideo

import android.net.Uri
import kotlin.math.max

enum class Kind { VIDEO, IMAGE }

enum class Aspect(val label: String, val w: Int, val h: Int) {
    AUTO("Original", 0, 0),
    WIDE("16:9", 1280, 720),
    TALL("9:16", 720, 1280),
    SQUARE("1:1", 1080, 1080),
}

/**
 * Ajustes de imagem de um clipe.
 * Brilho, contraste, temperatura, tinta, realces, sombras, meios-tons e vibração: -1..1.
 * Exposição: -2..2 (stops). Saturação: -100..100. Matiz: 0..360.
 * Reflexo, nitidez e vinheta: 0..1. Ponto preto: 0..0,3. Ponto branco: 0,7..1.
 */
data class Fx(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val hue: Float = 0f,
    val exposure: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val glare: Float = 0f,
    val blackPoint: Float = 0f,
    val whitePoint: Float = 1f,
    val gamma: Float = 0f,
    val vibrance: Float = 0f,
    val sharpness: Float = 0f,
    val vignette: Float = 0f,
) {
    val isNeutral: Boolean get() = this == Fx()
}

data class Clip(
    val id: Long,
    val uri: Uri,
    val name: String,
    val kind: Kind,
    val srcDurMs: Long,
    val inMs: Long,
    val outMs: Long,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val fx: Fx = Fx(),
    val takenAtMs: Long? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val width: Int = 0,
    val height: Int = 0,
) {
    /** Duração na linha do tempo (já considerando a velocidade). */
    val durMs: Long
        get() = (((outMs - inMs) / speed).toLong()).coerceAtLeast(1L)
}

/** Música (pode ser abaixada sob a voz) ou voz (áudio original, fala). */
enum class Role { MUSIC, VOICE }

/**
 * Ajustes de áudio de uma faixa.
 * Corte de graves: 0 (desligado) ou 40..400 Hz. Corte de agudos: 2000..20000 Hz (20000 = desligado).
 * Graves, médios e agudos em dB (-12..12). Ruído (porta) e compressor: 0..1. Fades em segundos.
 */
data class AFx(
    val highpassHz: Float = 0f,
    val lowpassHz: Float = 20000f,
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val gate: Float = 0f,
    val comp: Float = 0f,
    val fadeIn: Float = 0f,
    val fadeOut: Float = 0f,
) {
    val isNeutral: Boolean get() = this == AFx()
}

data class AudioClip(
    val id: Long,
    val uri: Uri,
    val name: String,
    val srcDurMs: Long,
    val inMs: Long,
    val outMs: Long,
    val startMs: Long = 0L,
    val volume: Float = 1f,
    val afx: AFx = AFx(),
    val role: Role = Role.MUSIC,
) {
    val durMs: Long
        get() = (outMs - inMs).coerceAtLeast(1L)
}

/**
 * Linha (faixa) de cada áudio. Áudios que se sobrepõem no tempo vão para linhas diferentes
 * e tocam juntos (mixados) na exportação; a linha do tempo usa a mesma regra.
 */
fun audioLanes(audios: List<AudioClip>): Map<Long, Int> {
    val ends = mutableListOf<Long>()
    val out = mutableMapOf<Long, Int>()
    for (a in audios.sortedBy { it.startMs }) {
        val end = a.startMs + a.durMs
        val lane = ends.indexOfFirst { it <= a.startMs }
        if (lane >= 0) {
            ends[lane] = end
            out[a.id] = lane
        } else {
            ends += end
            out[a.id] = ends.size - 1
        }
    }
    return out
}

data class TextItem(
    val id: Long,
    val text: String,
    val color: Int = 0xFFFFFFFF.toInt(),
    val sizePct: Float = 7f,
    /** -1 (base) .. 1 (topo) */
    val yPos: Float = -0.7f,
    val startMs: Long,
    val durMs: Long = 3000L,
)

data class Project(
    val clips: List<Clip> = emptyList(),
    val audios: List<AudioClip> = emptyList(),
    val texts: List<TextItem> = emptyList(),
    val aspect: Aspect = Aspect.AUTO,
    val watermark: Boolean = true,
    val stamp: Boolean = false,
    val duckMusic: Boolean = false,
    val duckDb: Float = -12f,
) {
    val videoTotalMs: Long get() = clips.sumOf { it.durMs }
    val totalMs: Long get() = max(videoTotalMs, audios.maxOfOrNull { it.startMs + it.durMs } ?: 0L)

    fun starts(): List<Long> {
        var s = 0L
        return clips.map { val r = s; s += it.durMs; r }
    }
}

sealed interface Sel {
    data class C(val id: Long) : Sel
    data class A(val id: Long) : Sel
    data class T(val id: Long) : Sel
}

sealed interface ExportUi {
    data object Idle : ExportUi
    data class Running(val progress: Float) : ExportUi
    data class Done(val where: String, val uri: Uri?) : ExportUi
    data class Failed(val msg: String) : ExportUi
}

/** Tamanho de saída (largura x altura, sempre pares). */
fun outputSize(p: Project): Pair<Int, Int> {
    if (p.aspect != Aspect.AUTO) return p.aspect.w to p.aspect.h
    val c = p.clips.firstOrNull { it.width > 0 && it.height > 0 } ?: return 1280 to 720
    val scale = minOf(1f, 1920f / max(c.width, c.height))
    val w = ((c.width * scale).toInt() / 2) * 2
    val h = ((c.height * scale).toInt() / 2) * 2
    return max(w, 2) to max(h, 2)
}
