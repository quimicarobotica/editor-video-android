@file:OptIn(UnstableApi::class)

package br.dg.editorvideo

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.text.TextUtils
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.jpeg.JpegExtractor
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication<Application>()
    private val ids = AtomicLong(1)
    private fun id() = ids.getAndIncrement()

    var project by mutableStateOf(Project())
        private set
    var sel by mutableStateOf<Sel?>(null)
    var positionMs by mutableLongStateOf(0L)
    var message by mutableStateOf<String?>(null)
    var export by mutableStateOf<ExportUi>(ExportUi.Idle)
    var pps by mutableStateOf(40f) // dp por segundo na linha do tempo
    var tab by mutableStateOf(0)

    val player: ExoPlayer by lazy {
        // FLAG_READ_IMAGE: sem ele a prévia não abre fotos JPEG comuns.
        val extractors = DefaultExtractorsFactory().setJpegExtractorFlags(JpegExtractor.FLAG_READ_IMAGE)
        // Foco de áudio: a prévia pausa em ligações e não toca por cima de música/vídeo de outros apps.
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx, extractors))
            .setAudioAttributes(attrs, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true) // pausa ao desconectar fone/Bluetooth
            .build()
            .also { p ->
                // Precisa ser chamado antes do primeiro prepare() para os filtros funcionarem na prévia.
                try {
                    p.setVideoEffects(emptyList())
                } catch (e: Exception) {
                    // sem filtros na prévia; a exportação não depende disso
                    toast("Prévia sem filtros: ${e.message ?: e.javaClass.simpleName}")
                }
                p.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        toast("Prévia: não consegui reproduzir um clipe (${error.errorCodeName})")
                    }
                })
            }
    }
    private var exporter: Exporter? = null
    private val prefs get() = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)

    init {
        // Arquivos temporários de sessões anteriores (exportações interrompidas, aberturas antigas).
        // O projeto começa vazio a cada processo, então nada aqui está em uso.
        viewModelScope.launch(Dispatchers.IO) {
            ctx.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.startsWith("export_") || f.name.startsWith("intro_") || f.name.startsWith("aprev_"))) f.delete()
            }
        }
    }

    override fun onCleared() {
        stopAudioPreview()
        player.release()
        exporter?.cancel()
    }

    // ---------- Desfazer / refazer ----------
    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var lastEditAt = 0L
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** Toda alteração do projeto passa aqui. Ajustes seguidos (arrastar um controle) viram um só passo. */
    private fun edit(f: (Project) -> Project) {
        val old = project
        val new = f(old)
        if (new == old) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastEditAt > 700 || undoStack.isEmpty()) {
            undoStack.addLast(old)
            if (undoStack.size > 60) undoStack.removeFirst()
        }
        lastEditAt = now
        redoStack.clear()
        project = new
        syncHistory()
    }

    private fun syncHistory() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return toast("Nada para desfazer")
        redoStack.addLast(project)
        restore(prev)
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return toast("Nada para refazer")
        undoStack.addLast(project)
        restore(next)
    }

    private fun restore(p: Project) {
        project = p
        lastEditAt = 0L
        val s = sel
        val exists = when (s) {
            is Sel.C -> clip(s.id) != null
            is Sel.A -> audio(s.id) != null
            is Sel.T -> text(s.id) != null
            null -> true
        }
        if (!exists) sel = null
        positionMs = min(positionMs, project.totalMs)
        syncHistory()
    }

    val isEmpty: Boolean get() = project.clips.isEmpty() && project.audios.isEmpty() && project.texts.isEmpty()

    // ---------- Meus vídeos ----------
    var showLibrary by mutableStateOf(false)
    var library by mutableStateOf<List<Exported>?>(null)
        private set

    fun openLibrary() {
        showLibrary = true
        library = null
        viewModelScope.launch {
            library = withContext(Dispatchers.IO) { Library.list(ctx) }
        }
    }

    /** Texto aberto na caixa de edição (o teclado não cobre a tela de edição). */
    var editingText by mutableStateOf<Long?>(null)

    fun toast(m: String) {
        message = m
    }

    // ---------- Importação ----------

    fun addMedia(uris: List<Uri>) {
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) { uris.mapNotNull { readMedia(it) } }
            if (items.isEmpty()) {
                toast("Não consegui ler os arquivos")
                return@launch
            }
            var last: Sel? = sel
            edit { p0 ->
            var p = p0
            for (it in items) {
                when (it) {
                    is Clip -> {
                        p = p.copy(clips = p.clips + it)
                        last = Sel.C(it.id)
                    }
                    is AudioClip -> {
                        p = p.copy(audios = p.audios + it.copy(startMs = 0L))
                        last = Sel.A(it.id)
                    }
                }
            }
            p
            }
            sel = last
            val bad = uris.size - items.size
            if (bad > 0) toast("$bad de ${uris.size} arquivos não puderam ser lidos")
        }
    }

    private fun readMedia(uri: Uri): Any? {
        val cr = ctx.contentResolver
        val mime = cr.getType(uri) ?: ""
        var name: String? = null
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0)
            }
        } catch (e: Exception) {
            name = null
        }
        val fileName: String = name ?: "mídia"
        return try {
            when {
                mime.startsWith("image/") -> {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                    var iw = o.outWidth
                    var ih = o.outHeight
                    // Foto em pé (EXIF): troca largura e altura, como o Media3 faz ao decodificar.
                    try {
                        cr.openInputStream(uri)?.use { ins ->
                            val ori = android.media.ExifInterface(ins)
                                .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
                            if (ori in 5..8) {
                                val t = iw; iw = ih; ih = t
                            }
                        }
                    } catch (e: Exception) {
                        // sem EXIF
                    }
                    Clip(
                        id(), uri, fileName, Kind.IMAGE, 60_000L, 0L, 4_000L,
                        width = iw, height = ih,
                    )
                }
                mime.startsWith("video/") || mime.startsWith("audio/") -> {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(ctx, uri)
                        val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0L
                        if (dur <= 0L) return null
                        if (mime.startsWith("audio/")) {
                            AudioClip(id(), uri, fileName, dur, 0L, dur, 0L, 0.5f)
                        } else {
                            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                                ?.toIntOrNull() ?: 0
                            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                                ?.toIntOrNull() ?: 0
                            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                ?.toIntOrNull() ?: 0
                            if (rot == 90 || rot == 270) {
                                val t = w; w = h; h = t
                            }
                            val date = parseDate(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
                            val loc = parseLocation(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
                            Clip(
                                id(), uri, fileName, Kind.VIDEO, dur, 0L, dur,
                                takenAtMs = date, lat = loc?.first, lon = loc?.second,
                                width = w, height = h,
                            )
                        }
                    } finally {
                        r.release()
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun parseDate(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return try {
            val f = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            f.parse(s.take(15))?.time
        } catch (e: Exception) {
            null
        }
    }

    private fun parseLocation(s: String?): Pair<Double, Double>? {
        if (s.isNullOrBlank()) return null
        val m = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(s) ?: return null
        val a = m.groupValues[1].toDoubleOrNull() ?: return null
        val b = m.groupValues[2].toDoubleOrNull() ?: return null
        return a to b
    }

    // ---------- Edição ----------

    fun clip(id: Long): Clip? = project.clips.firstOrNull { it.id == id }
    fun audio(id: Long): AudioClip? = project.audios.firstOrNull { it.id == id }
    fun text(id: Long): TextItem? = project.texts.firstOrNull { it.id == id }

    fun updClip(id: Long, f: (Clip) -> Clip) =
        edit { p -> p.copy(clips = p.clips.map { if (it.id == id) f(it) else it }) }

    fun applyFxToAll(fx: Fx) {
        edit { p -> p.copy(clips = p.clips.map { it.copy(fx = fx) }) }
        toast("Ajustes aplicados a todos os clipes")
    }

    fun updAudio(id: Long, f: (AudioClip) -> AudioClip) =
        edit { p -> p.copy(audios = p.audios.map { if (it.id == id) f(it) else it }) }

    fun updText(id: Long, f: (TextItem) -> TextItem) =
        edit { p -> p.copy(texts = p.texts.map { if (it.id == id) f(it) else it }) }

    fun setAspect(a: Aspect) = edit { it.copy(aspect = a) }
    fun setWatermark(v: Boolean) = edit { it.copy(watermark = v) }
    fun setStamp(v: Boolean) = edit { it.copy(stamp = v) }
    fun setDuck(on: Boolean) = edit { it.copy(duckMusic = on) }
    fun setDuckDb(db: Float) = edit { it.copy(duckDb = db) }

    fun split() {
        val s = sel
        val pos = positionMs
        if (s is Sel.A) {
            val a = audio(s.id) ?: return
            val lt = pos - a.startMs
            if (lt < 200 || lt > a.durMs - 200) return toast("Posicione o cursor dentro do áudio")
            val b = a.copy(id = id(), startMs = pos, inMs = a.inMs + lt)
            edit { p ->
                p.copy(audios = p.audios.flatMap { if (it.id == a.id) listOf(a.copy(outMs = a.inMs + lt), b) else listOf(it) })
            }
            sel = Sel.A(b.id)
            return
        }
        val starts = project.starts()
        val idx = project.clips.indices.firstOrNull {
            pos > starts[it] + 200 && pos < starts[it] + project.clips[it].durMs - 200
        } ?: return toast("Posicione o cursor dentro de um clipe")
        val c = project.clips[idx]
        val srcAt = c.inMs + ((pos - starts[idx]) * c.speed).toLong()
        val c2 = c.copy(id = id(), inMs = srcAt)
        val c1 = c.copy(outMs = srcAt)
        edit { p -> p.copy(clips = p.clips.take(idx) + c1 + c2 + p.clips.drop(idx + 1)) }
        sel = Sel.C(c2.id)
    }

    fun deleteSel() {
        when (val s = sel) {
            is Sel.C -> edit { p -> p.copy(clips = p.clips.filter { it.id != s.id }) }
            is Sel.A -> edit { p -> p.copy(audios = p.audios.filter { it.id != s.id }) }
            is Sel.T -> edit { p -> p.copy(texts = p.texts.filter { it.id != s.id }) }
            null -> return toast("Selecione um item na linha do tempo")
        }
        sel = null
        positionMs = min(positionMs, project.totalMs)
    }

    fun duplicateSel() {
        when (val s = sel) {
            is Sel.C -> {
                val i = project.clips.indexOfFirst { it.id == s.id }
                if (i < 0) return
                val c = project.clips[i].copy(id = id())
                edit { p -> p.copy(clips = p.clips.take(i + 1) + c + p.clips.drop(i + 1)) }
                sel = Sel.C(c.id)
            }
            is Sel.A -> {
                val a = audio(s.id) ?: return
                val b = a.copy(id = id(), startMs = a.startMs + a.durMs)
                edit { p -> p.copy(audios = p.audios + b) }
                sel = Sel.A(b.id)
            }
            is Sel.T -> {
                val t = text(s.id) ?: return
                val b = t.copy(id = id(), startMs = t.startMs + t.durMs)
                edit { p -> p.copy(texts = p.texts + b) }
                sel = Sel.T(b.id)
            }
            null -> toast("Selecione um item na linha do tempo")
        }
    }

    fun moveSel(dir: Int) {
        val s = sel as? Sel.C ?: return toast("Mover vale para clipes de vídeo")
        val i = project.clips.indexOfFirst { it.id == s.id }
        val j = i + dir
        if (i < 0 || j < 0 || j >= project.clips.size) return
        val l = project.clips.toMutableList()
        val c = l.removeAt(i)
        l.add(j, c)
        edit { it.copy(clips = l) }
    }

    /** Separa o áudio do clipe em uma faixa própria (só com velocidade 1×). */
    fun extractAudio(clipId: Long) {
        val c = clip(clipId) ?: return
        if (c.kind != Kind.VIDEO) return toast("Só vale para clipes de vídeo")
        if (c.speed != 1f) return toast("Use velocidade 1× antes de separar o áudio")
        if (c.muted) return toast("O áudio deste clipe já foi separado")
        val start = project.starts()[project.clips.indexOfFirst { it.id == clipId }]
        val a = AudioClip(id(), c.uri, "Áudio de ${c.name}", c.srcDurMs, c.inMs, c.outMs, start, c.volume, role = Role.VOICE)
        edit { p -> p.copy(audios = p.audios + a, clips = p.clips.map { if (it.id == clipId) it.copy(muted = true) else it }) }
        sel = Sel.A(a.id)
        tab = 2
        toast("Áudio separado em faixa própria")
    }

    fun addText() {
        val t = TextItem(id(), "Seu texto", startMs = positionMs)
        edit { p -> p.copy(texts = p.texts + t) }
        sel = Sel.T(t.id)
        tab = 3
        editingText = t.id
    }

    // ---------- Reprodução ----------

    fun previewItem(c: Clip): MediaItem {
        val b = MediaItem.Builder().setUri(c.uri)
        if (c.kind == Kind.IMAGE) {
            b.setImageDurationMs(c.outMs - c.inMs)
        } else {
            b.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(c.inMs)
                    .setEndPositionMs(c.outMs)
                    .build(),
            )
        }
        return b.build()
    }

    fun seekTo(ms: Long) {
        val cs = project.clips
        if (cs.isEmpty()) return
        val starts = project.starts()
        val t = ms.coerceIn(0L, project.videoTotalMs)
        var idx = starts.indexOfLast { it <= t }
        if (idx < 0) idx = 0
        val c = cs[idx]
        val sp = if (c.kind == Kind.VIDEO) c.speed else 1f
        val off = ((t - starts[idx]) * sp).toLong().coerceIn(0L, max(0L, c.outMs - c.inMs - 1))
        player.seekTo(idx, off)
        positionMs = t
    }

    fun selectAndSeek(s: Sel, ms: Long) {
        sel = s
        tab = when (s) {
            is Sel.C -> 1
            is Sel.A -> 2
            is Sel.T -> 3
        }
        seekTo(ms)
    }

    // ---------- Prévia de áudio (com os ajustes) ----------

    /** 0 = parado, 1 = gerando o trecho, 2 = tocando. */
    var audioPreview by mutableStateOf(0)
        private set
    private var aTransformer: Transformer? = null
    private var aPlayer: MediaPlayer? = null
    private var aFocus: AudioFocusRequest? = null
    private var aFile: File? = null

    fun toggleAudioPreview(id: Long) {
        if (audioPreview != 0) {
            stopAudioPreview()
            return
        }
        val a = audio(id) ?: return
        player.pause()
        audioPreview = 1
        toast("Gerando prévia do áudio (até 20 s)…")
        aTransformer = Exporter.renderAudioPreview(
            ctx, a, 20_000L,
            done = { f -> playAudioFile(f) },
            fail = { m ->
                audioPreview = 0
                toast(m)
            },
        )
        if (aTransformer == null) audioPreview = 0
    }

    private fun playAudioFile(f: File) {
        if (audioPreview != 1) {
            f.delete()
            return
        }
        aFile = f
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        stopAudioPreview()
                    }
                }
                .build()
            am.requestAudioFocus(req)
            aFocus = req
            val mp = MediaPlayer()
            aPlayer = mp
            mp.setAudioAttributes(attrs)
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { stopAudioPreview() }
            mp.setOnErrorListener { _, _, _ ->
                stopAudioPreview()
                true
            }
            mp.prepare()
            mp.start()
            audioPreview = 2
        } catch (e: Exception) {
            stopAudioPreview()
            toast("Não consegui tocar a prévia do áudio")
        }
    }

    fun stopAudioPreview() {
        try { aTransformer?.cancel() } catch (_: Exception) {}
        aTransformer = null
        aPlayer?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        aPlayer = null
        aFocus?.let {
            try { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) } catch (_: Exception) {}
        }
        aFocus = null
        aFile?.delete()
        aFile = null
        audioPreview = 0
    }

    // ---------- Modelo de fiscalização ----------

    fun savedInspector(): String = prefs.getString("inspetor", "") ?: ""

    fun addIntro(titulo: String, embarcacao: String, local: String, inspetor: String) {
        prefs.edit().putString("inspetor", inspetor).apply()
        viewModelScope.launch {
            val (w, h) = outputSize(project)
            val uri = withContext(Dispatchers.IO) { renderIntro(w, h, titulo, embarcacao, local, inspetor) }
            val c = Clip(id(), uri, "Abertura de fiscalização", Kind.IMAGE, 60_000L, 0L, 4_500L, width = w, height = h)
            edit { p -> p.copy(clips = listOf(c) + p.clips) }
            sel = Sel.C(c.id)
            tab = 1
            seekTo(0)
        }
    }

    private fun renderIntro(w: Int, h: Int, titulo: String, emb: String, local: String, inspetor: String): Uri {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(0xFF1A1F23.toInt())
        val u = min(w, h) / 100f
        val bar = Paint().apply { color = 0xFF1B7F7F.toInt() }
        val land = w >= h
        // faixa teal
        if (land) cv.drawRect(0f, 0f, 2.2f * u, h.toFloat(), bar) else cv.drawRect(0f, 0f, w.toFloat(), 2.2f * u, bar)
        val emblem = BitmapFactory.decodeResource(ctx.resources, R.drawable.cg_emblem)
        val es = 17f * u
        val ex = if (land) 8f * u else (w - es) / 2f
        val ey = if (land) (h - es) / 2f - 14f * u else 9f * u
        cv.drawBitmap(emblem, null, android.graphics.RectF(ex, ey, ex + es, ey + es), Paint(Paint.FILTER_BITMAP_FLAG))
        val tx = if (land) ex + es + 6f * u else 6f * u
        val tw = (if (land) w - tx - 6f * u else w - 12f * u)
        var y = if (land) ey + 2f * u else ey + es + 7f * u

        fun line(s: String, size: Float, color: Int, bold: Boolean, gap: Float) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = size
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            y += size
            cv.drawText(TextUtils.ellipsize(s, android.text.TextPaint(p), tw, TextUtils.TruncateAt.END).toString(), tx, y, p)
            y += gap
        }
        line("RELATÓRIO DE FISCALIZAÇÃO", 3.4f * u, 0xFF3FB8B8.toInt(), true, 2.2f * u)
        line(titulo.ifBlank { "Fiscalização" }, 6.8f * u, Color.WHITE, true, 3f * u)
        if (emb.isNotBlank()) line("Embarcação: $emb", 4.2f * u, 0xFFE8EBF0.toInt(), false, 1.6f * u)
        if (local.isNotBlank()) line("Local: $local", 4.2f * u, 0xFFE8EBF0.toInt(), false, 1.6f * u)
        line("Data: " + SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).format(Date()), 4.2f * u, 0xFFE8EBF0.toInt(), false, 1.6f * u)
        if (inspetor.isNotBlank()) line(inspetor, 3.6f * u, 0xFF8B949E.toInt(), false, 0f)

        val f = File(ctx.cacheDir, "intro_${System.currentTimeMillis()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }

    // ---------- Exportação ----------

    fun startExport() {
        if (project.clips.isEmpty()) return toast("Adicione um vídeo ou uma foto")
        // Libera os decodificadores da prévia: o hardware de vídeo é limitado e compartilhado
        // com outros apps (câmera, players). A prévia volta ao fim da exportação.
        stopAudioPreview()
        player.pause()
        player.stop()
        Exporter.appRes = ctx.resources
        export = ExportUi.Running(0f)
        exporter = Exporter(ctx).also {
            it.onNote = { m -> toast(m) }
            it.start(
                project,
                progress = { pr -> if (export is ExportUi.Running) export = ExportUi.Running(pr) },
                done = { where, uri ->
                    export = ExportUi.Done(where, uri)
                    restorePreview()
                },
                fail = { msg ->
                    export = ExportUi.Failed(msg)
                    restorePreview()
                },
            )
        }
    }

    fun cancelExport() {
        exporter?.cancel()
        exporter = null
        export = ExportUi.Idle
        restorePreview()
    }

    private fun restorePreview() {
        if (project.clips.isNotEmpty() && player.playbackState == Player.STATE_IDLE) player.prepare()
    }
}
