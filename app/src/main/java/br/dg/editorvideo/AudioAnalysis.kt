package br.dg.editorvideo

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Detecta onde há voz para abaixar a música automaticamente.
 * Decodifica o áudio de cada fonte de voz, mede o nível a cada 50 ms e marca as janelas
 * claramente acima do ruído de fundo daquela própria fonte.
 */
object AudioAnalysis {
    const val STEP_MS = 50

    /** Fontes de voz: faixas marcadas como Voz e o áudio original dos clipes de vídeo. */
    fun hasVoiceSource(p: Project): Boolean =
        p.audios.any { it.role == Role.VOICE } || p.clips.any { it.kind == Kind.VIDEO && !it.muted }

    fun voiceMask(ctx: Context, p: Project): DuckPlan? {
        val total = p.videoTotalMs
        if (total <= 0L) return null
        val n = (total / STEP_MS).toInt() + 2
        val mask = BooleanArray(n)
        var analysed = 0

        fun mark(uri: Uri, inMs: Long, outMs: Long, baseMs: Long, speed: Float) {
            val flags = voiceWindows(ctx, uri, inMs, outMs) ?: return
            analysed++
            val sp = if (speed > 0f) speed.toDouble() else 1.0
            for (w in flags.indices) {
                if (!flags[w]) continue
                val from = ((baseMs + w * STEP_MS / sp) / STEP_MS).toInt()
                val to = ((baseMs + (w + 1) * STEP_MS / sp) / STEP_MS).toInt()
                for (i in from..max(from, to)) if (i in 0 until n) mask[i] = true
            }
        }

        val starts = p.starts()
        p.audios.filter { it.role == Role.VOICE }.forEach { a ->
            mark(a.uri, a.inMs, a.outMs, a.startMs, 1f)
        }
        p.clips.forEachIndexed { i, c ->
            if (c.kind == Kind.VIDEO && !c.muted) mark(c.uri, c.inMs, c.outMs, starts[i], c.speed)
        }
        if (analysed == 0) return null

        // segura a música baixa um pouco depois da fala e antes dela (pausas curtas entre palavras)
        val held = BooleanArray(n)
        for (i in 0 until n) {
            if (mask[i]) for (k in max(0, i - 2)..min(n - 1, i + 6)) held[k] = true
        }
        return DuckPlan(held, STEP_MS, p.duckDb)
    }

    /** Para cada janela de 50 ms da origem entre [inMs] e [outMs]: tem voz? Null se não der para analisar. */
    private fun voiceWindows(ctx: Context, uri: Uri, inMs: Long, outMs: Long): BooleanArray? {
        val db = windowLevels(ctx, uri, inMs, outMs) ?: return null
        val valid = db.filter { it > -119.0 }.sorted()
        if (valid.isEmpty()) return BooleanArray(db.size)
        val p10 = valid[(valid.size * 0.10).toInt().coerceIn(0, valid.size - 1)]
        val p90 = valid[(valid.size * 0.90).toInt().coerceIn(0, valid.size - 1)]
        val median = valid[valid.size / 2]
        if (p90 - p10 < 6.0) {
            // nível quase constante: ou tudo é voz ou tudo é ruído de fundo
            return BooleanArray(db.size) { median > -42.0 }
        }
        val thr = max(-45.0, p10 + 10.0)
        return BooleanArray(db.size) { db[it] > thr }
    }

    /** Nível (dBFS, potência média) de cada janela de [STEP_MS]. -120 = sem amostras. */
    private fun windowLevels(ctx: Context, uri: Uri, inMs: Long, outMs: Long): DoubleArray? {
        if (outMs <= inMs) return null
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    fmt = f
                    break
                }
            }
            if (track < 0 || fmt == null) return null
            ex.selectTrack(track)
            ex.seekTo(inMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()

            val nWin = ((outMs - inMs) / STEP_MS).toInt() + 2
            val sum = DoubleArray(nWin)
            val cnt = LongArray(nWin)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            val info = MediaCodec.BufferInfo()
            val limitUs = outMs * 1000
            val inUs = inMs * 1000
            var inputDone = false
            var outputDone = false
            var firstPts = -1L
            var frameCount = 0L
            val deadline = System.nanoTime() + 180_000_000_000L

            while (!outputDone && System.nanoTime() < deadline) {
                if (!inputDone) {
                    val ii = dec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = dec.getInputBuffer(ii)!!
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0 || ex.sampleTime > limitUs) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = dec.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi >= 0) {
                    if (info.size > 0 && channels > 0 && rate > 0) {
                        if (firstPts < 0) firstPts = info.presentationTimeUs
                        val ob = dec.getOutputBuffer(oi)!!
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        ob.order(ByteOrder.nativeOrder())
                        val frames: Int
                        val sb = if (isFloat) null else ob.asShortBuffer()
                        val fb = if (isFloat) ob.asFloatBuffer() else null
                        frames = (if (sb != null) sb.remaining() else fb!!.remaining()) / channels
                        for (f in 0 until frames) {
                            var s2 = 0.0
                            for (c in 0 until channels) {
                                val v = if (sb != null) sb.get().toDouble() / 32768.0 else fb!!.get().toDouble()
                                s2 += v * v
                            }
                            val tUs = firstPts + frameCount * 1_000_000L / rate
                            frameCount++
                            val w = ((tUs - inUs) / (STEP_MS * 1000L)).toInt()
                            if (w < 0) continue
                            if (w >= nWin) break
                            sum[w] += s2 / channels
                            cnt[w]++
                        }
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            return DoubleArray(nWin) { if (cnt[it] == 0L) -120.0 else 10.0 * log10(sum[it] / cnt[it] + 1e-12) }
        } catch (e: Exception) {
            return null
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            ex.release()
        }
    }
}
