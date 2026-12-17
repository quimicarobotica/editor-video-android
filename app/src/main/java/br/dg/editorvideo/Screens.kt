@file:OptIn(ExperimentalMaterial3Api::class, UnstableApi::class)

package br.dg.editorvideo

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

private fun fmtTime(ms: Long): String {
    val t = max(0L, ms)
    val m = t / 60000
    val s = (t % 60000) / 1000
    val d = (t % 1000) / 100
    return "%d:%02d.%d".format(m, s, d)
}

@Composable
private fun sliderColors() = SliderDefaults.colors(
    thumbColor = Terra,
    activeTrackColor = Terra,
    inactiveTrackColor = PanelHi,
)

@Composable
private fun Pill(text: String, selected: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    val bg = when {
        primary -> Terra
        selected -> Teal
        else -> PanelHi
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(
            text,
            color = if (primary) Color(0xFF2A1208) else TextHi,
            fontSize = 13.sp,
            fontWeight = if (primary || selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun LSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    fmt: (Float) -> String,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextLo, fontSize = 12.sp, modifier = Modifier.width(96.dp), maxLines = 2)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
            colors = sliderColors(),
        )
        Text(fmt(value), fontSize = 12.sp, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
    }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp)
        Switch(
            checked = value,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Terra, checkedThumbColor = Color.White),
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = TextLo, fontSize = 13.sp, modifier = Modifier.padding(vertical = 14.dp))
}

// ======================================================================
// Tela principal
// ======================================================================

@Composable
fun EditorScreen(vm: EditorViewModel = viewModel()) {
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.addMedia(uris)
    }
    var showIntro by remember { mutableStateOf(false) }
    var showExit by remember { mutableStateOf(false) }
    // Voltar não fecha o editor sem perguntar: o projeto fica só na memória.
    BackHandler(enabled = !vm.isEmpty) { showExit = true }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(vm.player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        vm.player.addListener(l)
        onDispose { vm.player.removeListener(l) }
    }
    // Ao sair do app (outra tela, ligação, botão Home) a prévia pausa e não toca em segundo plano.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_STOP) {
                vm.player.pause()
                vm.stopAudioPreview()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    // Tela ligada só durante a exportação (o sistema pode suspender o app com a tela apagada).
    val view = LocalView.current
    val exporting = vm.export is ExportUi.Running
    DisposableEffect(exporting) {
        view.keepScreenOn = exporting
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(vm.message) {
        if (vm.message != null) {
            delay(2500)
            vm.message = null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Bg)) {
        // Em telas baixas a prévia encolhe para sobrar espaço aos painéis.
        val previewH = (maxHeight * 0.3f).coerceIn(150.dp, 250.dp)
        Column(Modifier.fillMaxSize()) {
            TopBar(vm)
            PreviewPlayer(vm, Modifier.fillMaxWidth().height(previewH))
            Transport(vm, playing)
            Timeline(vm)
            ActionBar(vm)
            Box(Modifier.weight(1f).fillMaxWidth().background(Bg)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    when (vm.tab) {
                        0 -> MediaPanel(vm) { picker.launch(it) }
                        1 -> ClipPanel(vm)
                        2 -> AudioPanel(vm)
                        3 -> TextPanel(vm)
                        4 -> FilterPanel(vm)
                        else -> BrandPanel(vm) { showIntro = true }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            Tabs(vm)
        }
        vm.message?.let {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 110.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xE6000000))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) { Text(it, fontSize = 13.sp) }
        }
    }

    if (showIntro) IntroDialog(vm) { showIntro = false }
    if (vm.showLibrary) LibraryDialog(vm)
    vm.editingText?.let { id -> TextEditDialog(vm, id) }
    if (showExit) {
        AlertDialog(
            onDismissRequest = { showExit = false },
            title = { Text("Sair do editor?") },
            text = { Text("O projeto em edição não fica salvo ao sair. Exporte antes se quiser guardar o vídeo.") },
            confirmButton = {
                TextButton(onClick = {
                    showExit = false
                    (ctx as? Activity)?.finish()
                }) { Text("Sair") }
            },
            dismissButton = { TextButton(onClick = { showExit = false }) { Text("Continuar editando") } },
        )
    }

    when (val e = vm.export) {
        ExportUi.Idle -> {}
        is ExportUi.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Exportando vídeo…") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { e.progress }, modifier = Modifier.fillMaxWidth(), color = Terra)
                    Spacer(Modifier.height(8.dp))
                    Text("${(e.progress * 100).toInt()}%  ·  mantenha o app aberto", color = TextLo, fontSize = 13.sp)
                }
            },
            confirmButton = { TextButton(onClick = { vm.cancelExport() }) { Text("Cancelar") } },
        )
        is ExportUi.Done -> AlertDialog(
            onDismissRequest = { vm.export = ExportUi.Idle },
            title = { Text("Vídeo exportado ✓") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (android.os.Build.VERSION.SDK_INT >= 29) "Salvo no álbum EditorDG da galeria." else "Salvo na pasta do app.",
                        fontSize = 14.sp,
                    )
                    Text(e.where, color = TextLo, fontSize = 12.sp)
                    e.uri?.let { u ->
                        Pill("▶  Abrir vídeo", primary = true) {
                            if (!Library.open(ctx, u)) Toast.makeText(ctx, "Nenhum app para abrir vídeos", Toast.LENGTH_SHORT).show()
                        }
                        Pill("↗  Compartilhar") {
                            if (!Library.share(ctx, u)) Toast.makeText(ctx, "Nenhum app para compartilhar", Toast.LENGTH_SHORT).show()
                        }
                    }
                    Pill("📁  Meus vídeos (pasta EditorDG)") {
                        vm.export = ExportUi.Idle
                        vm.openLibrary()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.export = ExportUi.Idle }) { Text("Fechar") } },
        )
        is ExportUi.Failed -> AlertDialog(
            onDismissRequest = { vm.export = ExportUi.Idle },
            title = { Text("Não foi possível exportar") },
            text = { Text(e.msg) },
            confirmButton = { TextButton(onClick = { vm.export = ExportUi.Idle }) { Text("OK") } },
        )
    }
}

@Composable
private fun TopBar(vm: EditorViewModel) {
    Row(
        Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = TextHi, fontWeight = FontWeight.Bold)) { append("dg.engenhar") }
                withStyle(SpanStyle(color = Terra, fontWeight = FontWeight.Bold)) { append(".ia") }
                withStyle(SpanStyle(color = TextLo)) { append("  editor") }
            },
            fontSize = 17.sp,
            modifier = Modifier.weight(1f),
        )
        Pill("📁") { vm.openLibrary() }
        Spacer(Modifier.width(8.dp))
        Pill("Exportar", primary = true) { vm.startExport() }
    }
}

@Composable
private fun Transport(vm: EditorViewModel, playing: Boolean) {
    val total = max(vm.project.videoTotalMs, 1L)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pill(if (playing) "⏸" else "▶", primary = true) {
            val pl = vm.player
            if (pl.isPlaying) {
                pl.pause()
            } else if (vm.project.clips.isNotEmpty()) {
                if (pl.playbackState == Player.STATE_ENDED) vm.seekTo(0)
                pl.play()
            }
        }
        Slider(
            value = min(vm.positionMs, total).toFloat(),
            onValueChange = { vm.seekTo(it.toLong()) },
            valueRange = 0f..total.toFloat(),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            colors = sliderColors(),
        )
        Text("${fmtTime(vm.positionMs)} / ${fmtTime(vm.project.videoTotalMs)}", fontSize = 11.sp, color = TextLo)
    }
}

@Composable
private fun Tabs(vm: EditorViewModel) {
    val names = listOf("Mídia", "Clipe", "Áudio", "Texto", "Filtros", "Marca")
    Row(Modifier.fillMaxWidth().background(PanelBg)) {
        names.forEachIndexed { i, n ->
            Box(
                Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clickable { vm.tab = i },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    n,
                    fontSize = 12.sp,
                    color = if (vm.tab == i) Terra else TextLo,
                    fontWeight = if (vm.tab == i) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun ActionBar(vm: EditorViewModel) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Pill("↶ Desfazer", selected = false) { vm.undo() }
        Pill("↷ Refazer") { vm.redo() }
        Pill("✂ Dividir") { vm.split() }
        Pill("⧉ Duplicar") { vm.duplicateSel() }
        Pill("⇠ Mover") { vm.moveSel(-1) }
        Pill("Mover ⇢") { vm.moveSel(1) }
        Pill("🗑 Excluir") { vm.deleteSel() }
    }
}

// ======================================================================
// Pré-visualização
// ======================================================================

@Composable
fun PreviewPlayer(vm: EditorViewModel, modifier: Modifier = Modifier) {
    val player = vm.player
    val p = vm.project
    var curIdx by remember { mutableIntStateOf(0) }
    val clipsNow by rememberUpdatedState(p.clips)
    val density = LocalDensity.current

    val structKey = p.clips.map { "${it.uri}|${it.inMs}|${it.outMs}|${it.kind}" }
    LaunchedEffect(structKey) {
        if (p.clips.isEmpty()) {
            player.clearMediaItems()
        } else {
            val idx = player.currentMediaItemIndex.coerceIn(0, p.clips.size - 1)
            val pos = max(0L, player.currentPosition)
            player.setMediaItems(p.clips.map { vm.previewItem(it) }, idx, pos)
            player.prepare()
        }
    }

    val cur = p.clips.getOrNull(curIdx)
    val paramKey = cur?.let { listOf(it.speed, it.volume, it.muted, it.fx, curIdx) }
    var appliedFx by remember { mutableStateOf<Fx?>(null) }
    var appliedIdx by remember { mutableIntStateOf(-1) }
    LaunchedEffect(paramKey) {
        // Com a prévia pausada, espera o dedo parar no controle deslizante (evita refazer o efeito a cada pixel).
        if (!player.isPlaying) delay(150)
        if (cur != null) {
            player.setPlaybackSpeed(if (cur.kind == Kind.VIDEO) cur.speed else 1f)
            player.volume = if (cur.muted) 0f else min(1f, cur.volume)
            try {
                val fx = cur.fx
                val list = mutableListOf<androidx.media3.common.Effect>()
                if (!fx.isNeutral) list += ImageAdjustEffect(fx)
                player.setVideoEffects(list)
                // No Media3 1.5, trocar o filtro no meio de um clipe nem sempre vale na hora.
                // Recarregar a lista (mesma posição) reinicia o fluxo de vídeo já com o filtro novo.
                if (cur.kind == Kind.VIDEO && appliedFx != null && appliedFx != fx && appliedIdx == curIdx &&
                    player.playbackState != Player.STATE_IDLE
                ) {
                    val cs = clipsNow
                    val idx = player.currentMediaItemIndex.coerceIn(0, cs.size - 1)
                    val pos = max(0L, player.currentPosition)
                    player.setMediaItems(cs.map { vm.previewItem(it) }, idx, pos)
                    player.prepare()
                }
                appliedFx = fx
                appliedIdx = curIdx
            } catch (e: Exception) {
                vm.toast("Prévia sem filtro: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    LaunchedEffect(player) {
        while (true) {
            delay(60)
            val cs = clipsNow
            if (cs.isNotEmpty()) {
                val i = player.currentMediaItemIndex.coerceIn(0, cs.size - 1)
                if (i != curIdx) curIdx = i
                var start = 0L
                for (k in 0 until i) start += cs[k].durMs
                val sp = if (cs[i].kind == Kind.VIDEO) cs[i].speed else 1f
                val within = (max(0L, player.currentPosition) / sp).toLong()
                vm.positionMs = start + min(within, cs[i].durMs)
            }
        }
    }

    val (ow, oh) = outputSize(p)
    val ar = ow.toFloat() / oh.toFloat()
    BoxWithConstraints(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val w = minOf(maxWidth, maxHeight * ar)
        val h = w / ar
        Box(Modifier.size(w, h)) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        this.player = player
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (p.clips.isEmpty()) {
                Text(
                    "Importe vídeos ou fotos na aba Mídia",
                    color = TextLo,
                    fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (p.watermark && p.clips.isNotEmpty()) {
                androidx.compose.foundation.Image(
                    painter = painterResource(R.drawable.cg_emblem),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.tint(Color.White),
                    alpha = 0.75f,
                    modifier = Modifier.align(Alignment.TopEnd).padding(w * 0.03f).width(w * 0.11f),
                )
            }
            if (p.stamp && cur != null) {
                val s = Exporter.stampText(cur)
                if (s.isNotBlank()) {
                    Text(
                        s,
                        color = Color.White,
                        fontSize = with(density) { (h.toPx() * 0.032f).toSp() },
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(w * 0.03f)
                            .background(Color(0x66000000)),
                    )
                }
            }
            for (t in p.texts) {
                if (vm.positionMs >= t.startMs && vm.positionMs < t.startMs + t.durMs) {
                    Text(
                        t.text,
                        color = Color(t.color),
                        fontSize = with(density) { (h.toPx() * t.sizePct / 100f).toSp() },
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(BiasAlignment(0f, -t.yPos))
                            .background(Color(0x66000000)),
                    )
                }
            }
        }
    }
}

// ======================================================================
// Linha do tempo
// ======================================================================

@Composable
private fun Block(
    w: Dp,
    label: String,
    color: Color,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .width(w)
            .fillMaxHeight()
            .padding(end = 2.dp)
            .clip(shape)
            .background(color)
            .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text(label, color = Color.White, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Clip)
    }
}

@Composable
private fun Timeline(vm: EditorViewModel) {
    val p = vm.project
    val pps = vm.pps
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val contentW = (max(p.totalMs, 5000L) / 1000f * pps).dp + 140.dp
    val starts = p.starts()
    val sel = vm.sel
    val lanes = audioLanes(p.audios)
    val laneCount = max(1, (lanes.values.maxOrNull() ?: -1) + 1)

    LaunchedEffect(vm.positionMs) {
        if (vm.player.isPlaying) {
            val x = with(density) { (vm.positionMs / 1000f * pps).dp.toPx() }.toInt()
            val vw = if (scroll.viewportSize > 0) scroll.viewportSize else 700
            if (x < scroll.value || x > scroll.value + vw - 40) scroll.scrollTo(max(0, x - vw / 4))
        }
    }

    Column(Modifier.fillMaxWidth().background(PanelBg).padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Linha do tempo", color = TextLo, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Pill("−") { vm.pps = max(12f, vm.pps / 1.3f) }
            Pill("+") { vm.pps = min(160f, vm.pps * 1.3f) }
        }
        // Até 3 faixas de áudio visíveis; além disso a linha do tempo rola na vertical.
        val fullH = (88 + 28 * laneCount).dp
        val shownH = (88 + 28 * min(laneCount, 3)).dp
        Box(Modifier.fillMaxWidth().height(shownH).verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().height(fullH).horizontalScroll(scroll)) {
            Box(
                Modifier.width(contentW).fillMaxHeight().pointerInput(pps) {
                    // Toque numa área vazia move o cursor para aquele ponto.
                    detectTapGestures { off ->
                        val sec = (off.x.toDp().value - 8f) / pps
                        vm.seekTo((sec * 1000f).toLong().coerceAtLeast(0L))
                    }
                },
            ) {
                // vídeo e fotos
                Row(Modifier.padding(start = 8.dp, top = 4.dp).height(46.dp)) {
                    p.clips.forEachIndexed { i, c ->
                        val w = max(26f, c.durMs / 1000f * pps).dp
                        val label = (if (c.kind == Kind.IMAGE) "🖼 " else "🎞 ") + (if (c.muted) "🔇 " else "") + c.name
                        Block(w, label, Color(0xFF2F6FA8), sel == Sel.C(c.id)) {
                            vm.selectAndSeek(Sel.C(c.id), starts[i])
                        }
                    }
                }
                // áudio
                Box(Modifier.padding(start = 8.dp, top = 54.dp).height((28 * laneCount).dp).fillMaxWidth()) {
                    p.audios.forEach { a ->
                        val w = max(26f, a.durMs / 1000f * pps).dp
                        Block(
                            w, "🎵 " + a.name, AudioCol, sel == Sel.A(a.id),
                            Modifier.offset(x = (a.startMs / 1000f * pps).dp, y = (28 * (lanes[a.id] ?: 0)).dp).height(26.dp),
                        ) { vm.selectAndSeek(Sel.A(a.id), a.startMs) }
                    }
                }
                // texto
                Box(Modifier.padding(start = 8.dp, top = (56 + 28 * laneCount).dp).height(26.dp).fillMaxWidth()) {
                    p.texts.forEach { t ->
                        val w = max(26f, t.durMs / 1000f * pps).dp
                        Block(
                            w, "T " + t.text.replace("\n", " "), Color(0xFFB8672F), sel == Sel.T(t.id),
                            Modifier.offset(x = (t.startMs / 1000f * pps).dp),
                        ) { vm.selectAndSeek(Sel.T(t.id), t.startMs) }
                    }
                }
                // cursor
                Box(
                    Modifier
                        .offset(x = 8.dp + (vm.positionMs / 1000f * pps).dp)
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(Terra),
                )
            }
        }
        }
    }
}

// ======================================================================
// Painéis
// ======================================================================

@Composable
private fun MediaPanel(vm: EditorViewModel, pick: (Array<String>) -> Unit) {
    Spacer(Modifier.height(10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("＋ Vídeo / Foto", primary = true) { pick(arrayOf("video/*", "image/*")) }
        Pill("＋ Música / Áudio") { pick(arrayOf("audio/*")) }
    }
    Hint(
        "Importe os arquivos e monte a sequência na linha do tempo. Toque num bloco para editar; " +
            "use ✂ Dividir com o cursor no ponto de corte.",
    )
    Text("Projeto", color = TextLo, fontSize = 12.sp)
    Text(
        "${vm.project.clips.size} clipes · ${vm.project.audios.size} faixas de áudio · ${vm.project.texts.size} textos",
        fontSize = 14.sp,
    )
}

@Composable
private fun ClipPanel(vm: EditorViewModel) {
    val s = vm.sel as? Sel.C
    val c = s?.let { vm.clip(it.id) }
    if (c == null) return Hint("Toque num clipe de vídeo ou foto (faixa azul) na linha do tempo.")
    Spacer(Modifier.height(6.dp))
    Text(c.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (c.kind == Kind.VIDEO) {
        LSlider("Início", c.inMs.toFloat(), 0f..c.srcDurMs.toFloat(), { fmtTime(it.toLong()) }) { v ->
            vm.updClip(c.id) { it.copy(inMs = min(v.toLong(), it.outMs - 200)) }
        }
        LSlider("Fim", c.outMs.toFloat(), 0f..c.srcDurMs.toFloat(), { fmtTime(it.toLong()) }) { v ->
            vm.updClip(c.id) { it.copy(outMs = max(v.toLong(), it.inMs + 200)) }
        }
        LSlider("Velocidade", c.speed, 0.25f..4f, { "%.2f×".format(it) }) { v ->
            vm.updClip(c.id) { it.copy(speed = v) }
        }
        LSlider("Volume", c.volume, 0f..2f, { "${(it * 100).toInt()}%" }) { v ->
            vm.updClip(c.id) { it.copy(volume = v) }
        }
        SwitchRow("Silenciar clipe", c.muted) { v -> vm.updClip(c.id) { it.copy(muted = v) } }
        Pill("🎵 Separar áudio do vídeo") { vm.extractAudio(c.id) }
    } else {
        LSlider("Duração", (c.outMs - c.inMs).toFloat(), 500f..20000f, { "%.1fs".format(it / 1000f) }) { v ->
            vm.updClip(c.id) { it.copy(outMs = it.inMs + v.toLong()) }
        }
    }
}

@Composable
private fun AudioPanel(vm: EditorViewModel) {
    val c = (vm.sel as? Sel.C)?.let { vm.clip(it.id) }
    if (c != null && c.kind == Kind.VIDEO) {
        Spacer(Modifier.height(8.dp))
        Pill("🎵 Separar áudio do clipe selecionado") { vm.extractAudio(c.id) }
    }
    val p = vm.project
    Spacer(Modifier.height(6.dp))
    SwitchRow("Abaixar a música quando houver voz", p.duckMusic) { vm.setDuck(it) }
    if (p.duckMusic) {
        LSlider("Queda", p.duckDb, -24f..-4f, { "%.0f dB".format(it) }) { v -> vm.setDuckDb(v) }
        Hint("A voz vem do áudio original dos clipes e das faixas marcadas como Voz. Vale só na exportação.")
    }
    val a = (vm.sel as? Sel.A)?.let { vm.audio(it.id) }
    if (a == null) return Hint("Toque numa faixa de áudio (roxa). Importe músicas em Mídia ou separe o áudio de um vídeo.")
    val afx = a.afx
    fun up(f: (AFx) -> AFx) = vm.updAudio(a.id) { it.copy(afx = f(it.afx)) }

    Spacer(Modifier.height(6.dp))
    Text(a.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("♪ Música", selected = a.role == Role.MUSIC) { vm.updAudio(a.id) { it.copy(role = Role.MUSIC) } }
        Pill("🎙 Voz", selected = a.role == Role.VOICE) { vm.updAudio(a.id) { it.copy(role = Role.VOICE) } }
    }
    Spacer(Modifier.height(6.dp))
    val presets = listOf(
        "Original" to AFx(),
        "Voz clara" to AFx(highpassHz = 110f, mid = 3f, treble = 2f, comp = 0.45f, gate = 0.2f),
        "Vento e motor" to AFx(highpassHz = 200f, gate = 0.5f, comp = 0.3f),
        "Nivelar volume" to AFx(comp = 0.75f),
        "Música suave" to AFx(lowpassHz = 12000f, bass = 1.5f, comp = 0.2f, fadeIn = 1f, fadeOut = 1.5f),
        "Rádio" to AFx(highpassHz = 350f, lowpassHz = 3400f, comp = 0.5f),
        "Graves fortes" to AFx(bass = 6f, treble = 1f, comp = 0.3f),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { (n, pr) -> Pill(n, selected = afx == pr) { up { pr } } }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(
            when (vm.audioPreview) {
                0 -> "▶ Ouvir com ajustes"
                1 -> "Gerando… (toque p/ cancelar)"
                else -> "⏹ Parar"
            },
            primary = true,
        ) { vm.toggleAudioPreview(a.id) }
        Pill("Restaurar") { up { AFx() } }
    }

    FxGroup("Volume e corte", startOpen = true) {
        LSlider("Volume", a.volume, 0f..2f, { "${(it * 100).toInt()}%" }) { v -> vm.updAudio(a.id) { it.copy(volume = v) } }
        LSlider("Início", a.startMs.toFloat(), 0f..max(vm.project.videoTotalMs, 1000L).toFloat(), { fmtTime(it.toLong()) }) { v ->
            vm.updAudio(a.id) { it.copy(startMs = v.toLong()) }
        }
        LSlider("Corte início", a.inMs.toFloat(), 0f..a.srcDurMs.toFloat(), { fmtTime(it.toLong()) }) { v ->
            vm.updAudio(a.id) { it.copy(inMs = min(v.toLong(), it.outMs - 200)) }
        }
        LSlider("Corte fim", a.outMs.toFloat(), 0f..a.srcDurMs.toFloat(), { fmtTime(it.toLong()) }) { v ->
            vm.updAudio(a.id) { it.copy(outMs = max(v.toLong(), it.inMs + 200)) }
        }
    }
    FxGroup("Voz e ruído") {
        LSlider("Cortar graves", afx.highpassHz, 0f..400f, { if (it < 40f) "desl." else "${it.toInt()} Hz" }) { v -> up { it.copy(highpassHz = v) } }
        LSlider("Cortar agudos", afx.lowpassHz, 2000f..20000f, { if (it >= 19000f) "desl." else "${(it / 1000f).toInt()} kHz" }) { v -> up { it.copy(lowpassHz = v) } }
        LSlider("Reduzir ruído", afx.gate, 0f..1f, { "${(it * 100).toInt()}%" }) { v -> up { it.copy(gate = v) } }
    }
    FxGroup("Equalizador") {
        LSlider("Graves", afx.bass, -12f..12f, { "%+.0f dB".format(it) }) { v -> up { it.copy(bass = v) } }
        LSlider("Médios", afx.mid, -12f..12f, { "%+.0f dB".format(it) }) { v -> up { it.copy(mid = v) } }
        LSlider("Agudos", afx.treble, -12f..12f, { "%+.0f dB".format(it) }) { v -> up { it.copy(treble = v) } }
    }
    FxGroup("Dinâmica") {
        LSlider("Nivelar volume", afx.comp, 0f..1f, { "${(it * 100).toInt()}%" }) { v -> up { it.copy(comp = v) } }
    }
    FxGroup("Fades") {
        LSlider("Entrada", afx.fadeIn, 0f..5f, { "%.1f s".format(it) }) { v -> up { it.copy(fadeIn = v) } }
        LSlider("Saída", afx.fadeOut, 0f..5f, { "%.1f s".format(it) }) { v -> up { it.copy(fadeOut = v) } }
    }
    Hint("Faixas que se sobrepõem tocam juntas na exportação. A prévia do vídeo não toca as faixas: use \"Ouvir com ajustes\". \"Reduzir ruído\" abaixa o som nas pausas (bom para chiado e motor constante); não remove ruído durante a fala.")
}

@Composable
private fun TextPanel(vm: EditorViewModel) {
    Spacer(Modifier.height(8.dp))
    Pill("＋ Adicionar texto no cursor", primary = true) { vm.addText() }
    val t = (vm.sel as? Sel.T)?.let { vm.text(it.id) }
    if (t == null) return Hint("Toque numa faixa de texto (laranja) para editar.")
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(PanelHi)
            .clickable { vm.editingText = t.id }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(t.text.ifBlank { "(vazio)" }, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("✎ Editar", color = Terra, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
    Spacer(Modifier.height(8.dp))
    val cores = listOf(0xFFFFFFFF, 0xFFFFD93B, 0xFFD9774F, 0xFF3FB8B8, 0xFFFF5A5A, 0xFF111111)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        cores.forEach { cor ->
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(Color(cor))
                    .then(if (t.color == cor.toInt()) Modifier.border(3.dp, Terra, RoundedCornerShape(17.dp)) else Modifier)
                    .clickable { vm.updText(t.id) { it.copy(color = cor.toInt()) } },
            )
        }
    }
    LSlider("Tamanho", t.sizePct, 3f..20f, { "%.1f".format(it) }) { v -> vm.updText(t.id) { it.copy(sizePct = v) } }
    LSlider("Posição", t.yPos, -0.95f..0.95f, { "%.2f".format(it) }) { v -> vm.updText(t.id) { it.copy(yPos = v) } }
    LSlider("Início", t.startMs.toFloat(), 0f..max(vm.project.videoTotalMs, 1000L).toFloat(), { fmtTime(it.toLong()) }) { v ->
        vm.updText(t.id) { it.copy(startMs = v.toLong()) }
    }
    LSlider("Duração", t.durMs.toFloat(), 500f..15000f, { "%.1fs".format(it / 1000f) }) { v ->
        vm.updText(t.id) { it.copy(durMs = v.toLong()) }
    }
}

@Composable
private fun FxGroup(title: String, startOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(startOpen) }
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = Terra, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(if (open) "▾" else "▸", color = TextLo, fontSize = 14.sp)
    }
    if (open) Column(content = content)
}

private fun pct(v: Float): String = (if (v > 0f) "+" else "") + (v * 100).toInt()

@Composable
private fun FilterPanel(vm: EditorViewModel) {
    val c = (vm.sel as? Sel.C)?.let { vm.clip(it.id) }
    if (c == null) return Hint("Toque num clipe de vídeo ou foto para ajustar a imagem.")
    val fx = c.fx
    fun up(f: (Fx) -> Fx) = vm.updClip(c.id) { it.copy(fx = f(it.fx)) }

    Spacer(Modifier.height(8.dp))
    val presets = listOf(
        "Original" to Fx(),
        "P&B" to Fx(saturation = -100f, contrast = 0.15f),
        "Vívido" to Fx(saturation = 25f, vibrance = 0.3f, contrast = 0.12f, sharpness = 0.3f),
        "Cinema" to Fx(contrast = 0.18f, saturation = -12f, highlights = -0.15f, shadows = -0.1f, vignette = 0.3f, temperature = 0.05f),
        "Dramático" to Fx(contrast = 0.3f, highlights = -0.3f, shadows = -0.2f, vignette = 0.45f, sharpness = 0.3f, saturation = -10f),
        "Quente" to Fx(temperature = 0.5f, tint = 0.1f, saturation = 15f, vignette = 0.2f),
        "Frio" to Fx(temperature = -0.5f, contrast = 0.1f),
        "Sol forte" to Fx(glare = 0.6f, highlights = -0.3f, shadows = 0.2f, contrast = 0.1f),
        "Inspeção nítida" to Fx(sharpness = 0.7f, contrast = 0.15f, shadows = 0.3f, saturation = 10f),
        "Pouca luz" to Fx(exposure = 0.7f, shadows = 0.5f, gamma = 0.2f, sharpness = 0.2f),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { (n, p) -> Pill(n, selected = fx == p) { up { p } } }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Restaurar") { up { Fx() } }
        Pill("Aplicar a todos os clipes") { vm.applyFxToAll(fx) }
    }

    FxGroup("Luz", startOpen = true) {
        LSlider("Exposição", fx.exposure, -2f..2f, { "%+.1f EV".format(it) }) { v -> up { it.copy(exposure = v) } }
        LSlider("Brilho", fx.brightness, -1f..1f, ::pct) { v -> up { it.copy(brightness = v) } }
        LSlider("Contraste", fx.contrast, -1f..1f, ::pct) { v -> up { it.copy(contrast = v) } }
        LSlider("Realces", fx.highlights, -1f..1f, ::pct) { v -> up { it.copy(highlights = v) } }
        LSlider("Sombras", fx.shadows, -1f..1f, ::pct) { v -> up { it.copy(shadows = v) } }
        LSlider("Reflexo", fx.glare, 0f..1f, ::pct) { v -> up { it.copy(glare = v) } }
    }
    FxGroup("Cor") {
        LSlider("Temperatura", fx.temperature, -1f..1f, ::pct) { v -> up { it.copy(temperature = v) } }
        LSlider("Tinta", fx.tint, -1f..1f, ::pct) { v -> up { it.copy(tint = v) } }
        LSlider("Saturação", fx.saturation, -100f..100f, { "${it.toInt()}" }) { v -> up { it.copy(saturation = v) } }
        LSlider("Vibração", fx.vibrance, -1f..1f, ::pct) { v -> up { it.copy(vibrance = v) } }
        LSlider("Matiz", fx.hue, 0f..360f, { "${it.toInt()}°" }) { v -> up { it.copy(hue = v) } }
    }
    FxGroup("Detalhe") {
        LSlider("Nitidez", fx.sharpness, 0f..1f, ::pct) { v -> up { it.copy(sharpness = v) } }
        LSlider("Vinheta", fx.vignette, 0f..1f, ::pct) { v -> up { it.copy(vignette = v) } }
    }
    FxGroup("Curvas (níveis)") {
        LSlider("Ponto preto", fx.blackPoint, 0f..0.3f, { "${(it * 100).toInt()}%" }) { v -> up { it.copy(blackPoint = v) } }
        LSlider("Meios-tons", fx.gamma, -1f..1f, ::pct) { v -> up { it.copy(gamma = v) } }
        LSlider("Ponto branco", fx.whitePoint, 0.7f..1f, { "${(it * 100).toInt()}%" }) { v -> up { it.copy(whitePoint = v) } }
    }
    if (c.kind == Kind.IMAGE) Hint("Em fotos, a prévia mostra a imagem sem o ajuste; o ajuste aparece no vídeo exportado.")
    Hint("Reflexo é uma redução aproximada (atenua o brilho estourado); não remove reflexos de vidro ou água. A nitidez não recupera foco perdido.")
}

@Composable
private fun BrandPanel(vm: EditorViewModel, onIntro: () -> Unit) {
    Spacer(Modifier.height(6.dp))
    SwitchRow("Marca d'água Coelho Guedes (emblema)", vm.project.watermark) { vm.setWatermark(it) }
    SwitchRow("Carimbo de data, hora e GPS", vm.project.stamp) { vm.setStamp(it) }
    Hint("O carimbo usa a data e a localização gravadas no próprio vídeo, quando existirem.")
    Text("Formato do vídeo", color = TextLo, fontSize = 12.sp)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Aspect.entries.forEach { a -> Pill(a.label, selected = vm.project.aspect == a) { vm.setAspect(a) } }
    }
    Spacer(Modifier.height(14.dp))
    Text("Modelo de fiscalização", color = TextLo, fontSize = 12.sp)
    Spacer(Modifier.height(6.dp))
    Pill("＋ Abertura de fiscalização CG", primary = true, onClick = onIntro)
}

@Composable
private fun IntroDialog(vm: EditorViewModel, onClose: () -> Unit) {
    var titulo by remember { mutableStateOf("") }
    var emb by remember { mutableStateOf("") }
    var local by remember { mutableStateOf("") }
    var insp by remember { mutableStateOf(vm.savedInspector()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Abertura de fiscalização") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(titulo, { titulo = it }, label = { Text("Título") }, singleLine = true)
                OutlinedTextField(emb, { emb = it }, label = { Text("Embarcação") }, singleLine = true)
                OutlinedTextField(local, { local = it }, label = { Text("Local") }, singleLine = true)
                OutlinedTextField(insp, { insp = it }, label = { Text("Inspetor / registro") })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.addIntro(titulo, emb, local, insp)
                onClose()
            }) { Text("Inserir no início") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

@Composable
private fun TextEditDialog(vm: EditorViewModel, id: Long) {
    val t = vm.text(id)
    if (t == null) {
        LaunchedEffect(id) { vm.editingText = null }
        return
    }
    AlertDialog(
        onDismissRequest = { vm.editingText = null },
        title = { Text("Texto na tela") },
        text = {
            OutlinedTextField(
                value = t.text,
                onValueChange = { v -> vm.updText(id) { it.copy(text = v) } },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 5,
            )
        },
        confirmButton = { TextButton(onClick = { vm.editingText = null }) { Text("OK") } },
    )
}

private fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000L -> "%.1f GB".format(b / 1e9)
    b >= 1_000_000L -> "%.0f MB".format(b / 1e6)
    else -> "%.0f kB".format(b / 1e3)
}

@Composable
private fun LibraryDialog(vm: EditorViewModel) {
    val ctx = LocalContext.current
    val close = { vm.showLibrary = false }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.86f).clip(RoundedCornerShape(16.dp)).background(PanelBg).padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Meus vídeos", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (android.os.Build.VERSION.SDK_INT >= 29) "Álbum EditorDG · Filmes/EditorDG" else "Pasta do app (Android 8/9)",
                        color = TextLo, fontSize = 12.sp,
                    )
                }
                Pill("Fechar", onClick = close)
            }
            Spacer(Modifier.height(10.dp))
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                Pill("📂 Abrir a pasta no gerenciador de arquivos") {
                    if (!Library.openFolder(ctx)) {
                        Toast.makeText(ctx, "Este aparelho não abre a pasta direto. No app Arquivos: Filmes › EditorDG", Toast.LENGTH_LONG).show()
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            val list = vm.library
            when {
                list == null -> Text("Carregando…", color = TextLo, modifier = Modifier.padding(16.dp))
                list.isEmpty() -> Text(
                    "Nenhum vídeo exportado ainda. Depois de exportar, eles aparecem aqui e no álbum EditorDG da galeria.",
                    color = TextLo, fontSize = 13.sp, modifier = Modifier.padding(vertical = 16.dp),
                )
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.uri.toString() }) { v -> LibraryRow(v) }
                }
            }
        }
    }
}

@Composable
private fun LibraryRow(v: Exported) {
    val ctx = LocalContext.current
    val thumb by produceState<ImageBitmap?>(null, v.uri) {
        value = withContext(Dispatchers.IO) { Library.thumbnail(ctx, v)?.asImageBitmap() }
    }
    val date = remember(v.dateMs) {
        java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale("pt", "BR")).format(java.util.Date(v.dateMs))
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(PanelHi)
            .clickable { if (!Library.open(ctx, v.uri)) Toast.makeText(ctx, "Nenhum app para abrir vídeos", Toast.LENGTH_SHORT).show() }
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
            thumb?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Text("▶", color = Color.White, fontSize = 16.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(v.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$date · ${fmtTime(v.durMs).substringBeforeLast('.')} · ${fmtBytes(v.bytes)}", color = TextLo, fontSize = 11.sp)
        }
        Text(
            "↗",
            fontSize = 20.sp,
            color = Terra,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable {
                if (!Library.share(ctx, v.uri)) Toast.makeText(ctx, "Nenhum app para compartilhar", Toast.LENGTH_SHORT).show()
            }.padding(10.dp),
        )
    }
}
