@file:OptIn(UnstableApi::class)

package br.dg.editorvideo

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Mapa de "há voz" na linha do tempo do vídeo (uma posição a cada [stepMs]), usado para
 * abaixar a música enquanto alguém fala. [gainDb] é o quanto a música cai (negativo).
 */
class DuckPlan(val mask: BooleanArray, val stepMs: Int, val gainDb: Float)

/**
 * Processador de áudio (PCM 16 bits): corte de graves/agudos, equalizador de 3 bandas,
 * porta de ruído, compressor, redução automática sob a voz, fades e limitador.
 * Um processador novo é criado para cada item de áudio.
 */
class AudioFxProcessor(
    private val fx: AFx,
    private val itemDurMs: Long,
    private val duck: DuckPlan?,
    private val duckOffsetMs: Long,
) : BaseAudioProcessor() {

    private var ch = 2
    private var fs = 44100.0
    private var chain: Array<Array<Biquad>> = emptyArray()
    private var tmp = DoubleArray(2)
    private var framesDone = 0L

    // porta de ruído
    private var gateEnv = 0.0
    private var gateGain = 1.0
    private var gateOpen = true
    private var gateThr = -50.0
    private var gEnvAtk = 0.0
    private var gEnvRel = 0.0
    private var gOpen = 0.0
    private var gClose = 0.0

    // compressor
    private var cEnv = 0.0
    private var cGr = 0.0
    private var cThr = -20.0
    private var cRatio = 2.0
    private var cMakeup = 0.0
    private var cEnvAtk = 0.0
    private var cEnvRel = 0.0
    private var cGrAtk = 0.0
    private var cGrRel = 0.0

    // redução da música sob a voz
    private var dkState = 1.0
    private var dkLin = 1.0
    private var dkAtk = 0.0
    private var dkRel = 0.0

    override fun onConfigure(format: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (format.encoding != C.ENCODING_PCM_16BIT || format.channelCount !in 1..8 || format.sampleRate <= 0) {
            throw AudioProcessor.UnhandledAudioFormatException(format)
        }
        return format
    }

    override fun onFlush() {
        ch = inputAudioFormat.channelCount.coerceAtLeast(1)
        fs = inputAudioFormat.sampleRate.toDouble().coerceAtLeast(8000.0)
        tmp = DoubleArray(ch)
        chain = Array(ch) { buildChain() }
        framesDone = 0L

        fun coef(seconds: Double) = exp(-1.0 / (seconds * fs))
        gateEnv = 0.0
        gateGain = 1.0
        gateOpen = true
        gateThr = -62.0 + fx.gate * 32.0
        gEnvAtk = coef(0.002)
        gEnvRel = coef(0.08)
        gOpen = coef(0.005)
        gClose = coef(0.25)

        cEnv = 0.0
        cGr = 0.0
        cThr = -10.0 - fx.comp * 20.0
        cRatio = 1.5 + fx.comp * 3.5
        cMakeup = -cThr * (1.0 - 1.0 / cRatio) * 0.5
        cEnvAtk = coef(0.005)
        cEnvRel = coef(0.15)
        cGrAtk = coef(0.01)
        cGrRel = coef(0.15)

        dkState = 1.0
        dkLin = 10.0.pow((duck?.gainDb ?: 0f) / 20.0)
        dkAtk = coef(0.12)
        dkRel = coef(0.6)
    }

    private fun buildChain(): Array<Biquad> {
        val l = ArrayList<Biquad>(5)
        val nyq = fs * 0.45
        if (fx.highpassHz >= 40f) l += Biquad.highpass(min(fx.highpassHz.toDouble(), nyq), fs)
        if (fx.lowpassHz < 19000f) l += Biquad.lowpass(min(fx.lowpassHz.toDouble(), nyq), fs)
        if (fx.bass != 0f) l += Biquad.lowShelf(min(120.0, nyq), fx.bass.toDouble(), fs)
        if (fx.mid != 0f) l += Biquad.peak(min(1200.0, nyq), 0.8, fx.mid.toDouble(), fs)
        if (fx.treble != 0f) l += Biquad.highShelf(min(6000.0, nyq), fx.treble.toDouble(), fs)
        return l.toTypedArray()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val frames = remaining / (2 * ch)
        val inS = inputBuffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val out = replaceOutputBuffer(remaining)
        val outS = out.asShortBuffer()

        val useGate = fx.gate > 0f
        val useComp = fx.comp > 0f
        val useDuck = duck != null && duck.mask.isNotEmpty()
        val fadeIn = fx.fadeIn * 1000.0
        val fadeOut = fx.fadeOut * 1000.0

        for (f in 0 until frames) {
            val tMs = framesDone * 1000.0 / fs
            var det = 0.0
            for (c in 0 until ch) {
                var v = inS.get().toDouble() / 32768.0
                for (b in chain[c]) v = b.process(v)
                tmp[c] = v
                val a = abs(v)
                if (a > det) det = a
            }
            var g = 1.0
            if (useGate) g *= gate(det)
            if (useComp) g *= comp(det)
            if (useDuck) g *= duckGain(tMs)
            if (fadeIn > 0.0 && tMs < fadeIn) g *= tMs / fadeIn
            if (fadeOut > 0.0) {
                val left = itemDurMs - tMs
                if (left < fadeOut) g *= max(0.0, left / fadeOut)
            }
            for (c in 0 until ch) {
                var y = tmp[c] * g
                val a = abs(y)
                if (a > 0.9) {
                    val s = if (y < 0) -1.0 else 1.0
                    y = s * (0.9 + 0.1 * tanh((a - 0.9) / 0.1))
                }
                val q = (y * 32767.0).roundToInt().coerceIn(-32768, 32767)
                outS.put(q.toShort())
            }
            framesDone++
        }
        out.position(0)
        out.limit(frames * ch * 2)
        inputBuffer.position(inputBuffer.limit())
    }

    private fun gate(det: Double): Double {
        gateEnv = det + (gateEnv - det) * (if (det > gateEnv) gEnvAtk else gEnvRel)
        val db = 20.0 * log10(gateEnv + 1e-9)
        if (gateOpen && db < gateThr - 3.0) gateOpen = false
        else if (!gateOpen && db > gateThr) gateOpen = true
        val target = if (gateOpen) 1.0 else 0.12
        gateGain = target + (gateGain - target) * (if (target > gateGain) gOpen else gClose)
        return gateGain
    }

    private fun comp(det: Double): Double {
        cEnv = det + (cEnv - det) * (if (det > cEnv) cEnvAtk else cEnvRel)
        val lvl = 20.0 * log10(cEnv + 1e-9)
        val target = if (lvl > cThr) (lvl - cThr) * (1.0 - 1.0 / cRatio) else 0.0
        cGr = target + (cGr - target) * (if (target > cGr) cGrAtk else cGrRel)
        return 10.0.pow((cMakeup - cGr) / 20.0)
    }

    private fun duckGain(tMs: Double): Double {
        val d = duck ?: return 1.0
        // olha 150 ms à frente: a música já está baixa quando a voz começa
        val idx = ((tMs + duckOffsetMs + 150.0) / d.stepMs).toInt().coerceIn(0, d.mask.size - 1)
        val target = if (d.mask[idx]) dkLin else 1.0
        dkState = target + (dkState - target) * (if (target < dkState) dkAtk else dkRel)
        return dkState
    }

    /** Filtro biquad (fórmulas do "Audio EQ Cookbook"), um por canal e etapa. */
    private class Biquad(
        private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double,
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
                Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

            fun highpass(f: Double, fs: Double): Biquad {
                val w = 2 * PI * f / fs
                val c = cos(w)
                val al = sin(w) / (2 * 0.7071)
                return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
            }

            fun lowpass(f: Double, fs: Double): Biquad {
                val w = 2 * PI * f / fs
                val c = cos(w)
                val al = sin(w) / (2 * 0.7071)
                return make((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
            }

            fun peak(f: Double, q: Double, gainDb: Double, fs: Double): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w = 2 * PI * f / fs
                val c = cos(w)
                val al = sin(w) / (2 * q)
                return make(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
            }

            fun lowShelf(f: Double, gainDb: Double, fs: Double): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w = 2 * PI * f / fs
                val c = cos(w)
                val al = sin(w) / 2 * sqrt(2.0)
                val k = 2 * sqrt(a) * al
                return make(
                    a * ((a + 1) - (a - 1) * c + k),
                    2 * a * ((a - 1) - (a + 1) * c),
                    a * ((a + 1) - (a - 1) * c - k),
                    (a + 1) + (a - 1) * c + k,
                    -2 * ((a - 1) + (a + 1) * c),
                    (a + 1) + (a - 1) * c - k,
                )
            }

            fun highShelf(f: Double, gainDb: Double, fs: Double): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w = 2 * PI * f / fs
                val c = cos(w)
                val al = sin(w) / 2 * sqrt(2.0)
                val k = 2 * sqrt(a) * al
                return make(
                    a * ((a + 1) + (a - 1) * c + k),
                    -2 * a * ((a - 1) + (a + 1) * c),
                    a * ((a + 1) + (a - 1) * c - k),
                    (a + 1) - (a - 1) * c + k,
                    2 * ((a - 1) - (a + 1) * c),
                    (a + 1) - (a - 1) * c - k,
                )
            }
        }
    }
}
