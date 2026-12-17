@file:OptIn(UnstableApi::class)

package br.dg.editorvideo

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class Exporter(private val ctx: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null
    private var poll: Runnable? = null
    private var outFile: File? = null

    @Volatile private var cancelled = false

    /** Avisos para o usuário durante a exportação (ex.: detecção de voz indisponível). */
    var onNote: (String) -> Unit = {}

    fun start(
        p: Project,
        progress: (Float) -> Unit,
        done: (String, Uri?) -> Unit,
        fail: (String) -> Unit,
    ) {
        val needsDuck = p.duckMusic && p.audios.any { it.role == Role.MUSIC } && AudioAnalysis.hasVoiceSource(p)
        if (!needsDuck) {
            begin(p, null, progress, done, fail)
            return
        }
        // Detecta onde há voz (decodifica o áudio) fora da thread principal.
        Thread {
            val plan = try {
                AudioAnalysis.voiceMask(ctx, p)
            } catch (e: Throwable) {
                null
            }
            handler.post {
                if (!cancelled) {
                    if (plan == null) onNote("Não consegui detectar a voz: a música ficou sem redução automática")
                    begin(p, plan, progress, done, fail)
                }
            }
        }.start()
    }

    private fun begin(
        p: Project,
        duck: DuckPlan?,
        progress: (Float) -> Unit,
        done: (String, Uri?) -> Unit,
        fail: (String) -> Unit,
    ) {
        val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        outFile = out
        val composition = try {
            buildComposition(p, duck)
        } catch (e: Exception) {
            fail("Erro ao montar o projeto: ${e.message}")
            return
        }
        val t = Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H264) // mais rápido e compatível que H.265
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    stopPoll()
                    progress(1f)
                    // Copiar o arquivo para a galeria fora da thread principal (evita travar o app).
                    Thread {
                        try {
                            val (where, uri) = saveToMovies(out)
                            handler.post { done(where, uri) }
                        } catch (e: Exception) {
                            out.delete()
                            handler.post { fail("Exportou, mas não consegui salvar: ${e.message}") }
                        }
                    }.start()
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    stopPoll()
                    out.delete()
                    fail("Falha na exportação: ${exportException.message}")
                }
            })
            .build()
        transformer = t
        val holder = ProgressHolder()
        val r = object : Runnable {
            override fun run() {
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    progress(holder.progress / 100f)
                }
                handler.postDelayed(this, 300)
            }
        }
        poll = r
        t.start(composition, out.absolutePath)
        handler.postDelayed(r, 300)
    }

    fun cancel() {
        cancelled = true
        stopPoll()
        transformer?.cancel()
        outFile?.delete()
    }

    private fun stopPoll() {
        poll?.let { handler.removeCallbacks(it) }
        poll = null
    }

    private fun saveToMovies(src: File): Pair<String, Uri?> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "EditorDG_$stamp.mp4"
        return if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/EditorDG")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore recusou o arquivo")
            try {
                val os = ctx.contentResolver.openOutputStream(uri) ?: error("galeria indisponível")
                os.use { o -> src.inputStream().use { it.copyTo(o) } }
            } catch (e: Exception) {
                // não deixar um vídeo vazio/"pendente" na galeria
                try { ctx.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                throw e
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            src.delete()
            "Filmes/EditorDG/$name" to uri
        } else {
            // Android 8/9: pasta do próprio app; aberto/compartilhado por FileProvider.
            val dst = File(Library.legacyDir(ctx), name)
            src.copyTo(dst, overwrite = true)
            src.delete()
            dst.absolutePath to Library.uriForFile(ctx, dst)
        }
    }

    companion object {
        private val fmtStamp = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR"))

        fun stampText(c: Clip): String {
            val parts = mutableListOf<String>()
            c.takenAtMs?.let { parts += fmtStamp.format(Date(it)) }
            if (c.lat != null && c.lon != null) {
                parts += String.format(Locale.US, "%.5f, %.5f", c.lat, c.lon)
            }
            return parts.joinToString("  ·  ")
        }

        fun buildComposition(p: Project, duck: DuckPlan? = null): Composition {
            val (ow, oh) = outputSize(p)
            val videoItems = p.clips.map { clipItem(it, ow, oh) }
            val sequences = mutableListOf(EditedMediaItemSequence.Builder(videoItems).build())

            val limit = p.videoTotalMs
            val lanes = audioLanes(p.audios)
            val laneCount = (lanes.values.maxOrNull() ?: -1) + 1
            // Uma sequência por linha: o Transformer mistura as sequências de áudio.
            for (lane in 0 until laneCount) {
                val audioSeq = EditedMediaItemSequence.Builder()
                var cursor = 0L
                var hasAudio = false
                for (a in p.audios.filter { lanes[it.id] == lane }.sortedBy { it.startMs }) {
                    val start = max(a.startMs, cursor)
                    if (start >= limit) continue
                    val dur = min(a.durMs, limit - start)
                    if (dur < 100) continue
                    if (start > cursor) audioSeq.addGap((start - cursor) * 1000)
                    audioSeq.addItem(audioItem(a, dur, start, duck))
                    cursor = start + dur
                    hasAudio = true
                }
                if (hasAudio) sequences += audioSeq.build()
            }

            val overlays = mutableListOf<TextureOverlay>()
            if (p.watermark) overlays += watermarkOverlay(ow)
            p.texts.forEach { overlays += textOverlay(it, oh) }
            if (p.stamp) stampOverlay(p, oh)?.let { overlays += it }

            val builder = Composition.Builder(sequences).experimentalSetForceAudioTrack(true)
            // Vídeos HDR de celular convertidos para SDR: permite misturar com fotos, abertura e marcas.
            if (Build.VERSION.SDK_INT >= 29) {
                builder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            }
            if (overlays.isNotEmpty()) {
                builder.setEffects(
                    Effects(
                        emptyList<AudioProcessor>(),
                        listOf<Effect>(OverlayEffect(ImmutableList.copyOf(overlays))),
                    ),
                )
            }
            return builder.build()
        }

        private fun clipItem(c: Clip, ow: Int, oh: Int): EditedMediaItem {
            val mi = MediaItem.Builder().setUri(c.uri)
            if (c.kind == Kind.IMAGE) {
                mi.setImageDurationMs(c.outMs - c.inMs)
            } else {
                mi.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(c.inMs)
                        .setEndPositionMs(c.outMs)
                        .build(),
                )
            }
            val v = mutableListOf<Effect>()
            val a = mutableListOf<AudioProcessor>()
            if (c.kind == Kind.VIDEO && c.speed != 1f) {
                v += SpeedChangeEffect(c.speed)
                a += SonicAudioProcessor().apply {
                    setSpeed(c.speed)
                    setPitch(1f)
                }
            }
            if (c.kind == Kind.VIDEO && c.volume != 1f && !c.muted) a += volumeProcessor(c.volume)
            val f = c.fx
            if (!f.isNeutral) v += ImageAdjustEffect(f)
            v += Presentation.createForWidthAndHeight(ow, oh, Presentation.LAYOUT_SCALE_TO_FIT)

            val b = EditedMediaItem.Builder(mi.build())
                .setRemoveAudio(c.muted || c.kind == Kind.IMAGE)
                .setEffects(Effects(a, v))
            if (c.kind == Kind.IMAGE) {
                b.setDurationUs((c.outMs - c.inMs) * 1000).setFrameRate(30)
            }
            return b.build()
        }

        private fun audioItem(a: AudioClip, durMs: Long, startMs: Long, duck: DuckPlan?): EditedMediaItem {
            val mi = MediaItem.Builder().setUri(a.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(a.inMs)
                        .setEndPositionMs(a.inMs + durMs)
                        .build(),
                )
                .build()
            val procs = mutableListOf<AudioProcessor>()
            val itemDuck = if (a.role == Role.MUSIC) duck else null
            if (!a.afx.isNeutral || itemDuck != null) procs += AudioFxProcessor(a.afx, durMs, itemDuck, startMs)
            if (a.volume != 1f) procs += volumeProcessor(a.volume)
            return EditedMediaItem.Builder(mi)
                .setRemoveVideo(true)
                .setEffects(Effects(procs, emptyList<Effect>()))
                .build()
        }

        /** Gera um trecho curto (até [maxMs]) só do áudio, com os ajustes, para ouvir antes de exportar. */
        fun renderAudioPreview(
            ctx: Context,
            a: AudioClip,
            maxMs: Long,
            done: (File) -> Unit,
            fail: (String) -> Unit,
        ): Transformer? {
            val out = File(ctx.cacheDir, "aprev_${System.currentTimeMillis()}.mp4")
            val dur = min(a.durMs, maxMs)
            val item = try {
                audioItem(if (dur < a.durMs) a.copy(afx = a.afx.copy(fadeOut = 0f)) else a, dur, 0L, null)
            } catch (e: Exception) {
                fail("Erro ao montar a prévia: ${e.message}")
                return null
            }
            val t = Transformer.Builder(ctx)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) = done(out)

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        out.delete()
                        fail("Falha ao gerar a prévia: ${exportException.message}")
                    }
                })
                .build()
            try {
                t.start(
                    Composition.Builder(listOf(EditedMediaItemSequence.Builder(item).build())).build(),
                    out.absolutePath,
                )
            } catch (e: Exception) {
                fail("Falha ao gerar a prévia: ${e.message}")
                return null
            }
            return t
        }

        /** Ganho de volume para áudio de 1 a 8 canais (mono, estéreo e 5.1/7.1). */
        private fun volumeProcessor(vol: Float): AudioProcessor =
            ChannelMixingAudioProcessor().apply {
                for (n in 1..8) {
                    val coef = FloatArray(n * n) { i -> if (i / n == i % n) vol else 0f }
                    putChannelMixingMatrix(ChannelMixingMatrix(n, n, coef))
                }
            }

        // ---------- Sobreposições ----------

        private fun watermarkOverlay(ow: Int): TextureOverlay {
            val bmp = emblemBitmap()
            val scale = (0.11f * ow) / bmp.width
            val settings = OverlaySettings.Builder()
                .setBackgroundFrameAnchor(0.94f, 0.92f)
                .setOverlayFrameAnchor(1f, 1f)
                .setScale(scale, scale)
                .setAlphaScale(0.75f)
                .build()
            return BitmapOverlay.createStaticBitmapOverlay(bmp, settings)
        }

        private fun emblemBitmap(): Bitmap {
            val src = BitmapFactory.decodeResource(appRes!!, R.drawable.cg_emblem)
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            }
            Canvas(out).drawBitmap(src, 0f, 0f, paint)
            return out
        }

        /** Preenchido pelo app (recursos) antes de exportar. */
        var appRes: android.content.res.Resources? = null

        private fun styled(text: String, color: Int): SpannableString {
            val s = SpannableString(text)
            s.setSpan(ForegroundColorSpan(color), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(BackgroundColorSpan(0x66000000), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return s
        }

        private fun textOverlay(t: TextItem, oh: Int): TextureOverlay {
            val shown = styled(t.text.ifBlank { " " }, t.color)
            val hidden = SpannableString(" ")
            val scale = (t.sizePct / 100f * oh) / TextOverlay.TEXT_SIZE_PIXELS
            val settings = OverlaySettings.Builder()
                .setBackgroundFrameAnchor(0f, t.yPos)
                .setOverlayFrameAnchor(0f, 0f)
                .setScale(scale, scale)
                .build()
            val startUs = t.startMs * 1000
            val endUs = (t.startMs + t.durMs) * 1000
            return object : TextOverlay() {
                override fun getText(presentationTimeUs: Long): SpannableString =
                    if (presentationTimeUs in startUs until endUs) shown else hidden

                override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings
            }
        }

        private fun stampOverlay(p: Project, oh: Int): TextureOverlay? {
            val starts = p.starts()
            val texts = p.clips.map { c -> stampText(c).let { if (it.isBlank()) null else styled(it, Color.WHITE) } }
            if (texts.all { it == null }) return null
            val blank = SpannableString(" ")
            val scale = (0.032f * oh) / TextOverlay.TEXT_SIZE_PIXELS
            val settings = OverlaySettings.Builder()
                .setBackgroundFrameAnchor(-0.96f, -0.94f)
                .setOverlayFrameAnchor(-1f, -1f)
                .setScale(scale, scale)
                .build()
            return object : TextOverlay() {
                override fun getText(presentationTimeUs: Long): SpannableString {
                    val ms = presentationTimeUs / 1000
                    var idx = starts.indexOfLast { it <= ms }
                    if (idx < 0) idx = 0
                    return texts.getOrNull(idx) ?: blank
                }

                override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings
            }
        }
    }
}
