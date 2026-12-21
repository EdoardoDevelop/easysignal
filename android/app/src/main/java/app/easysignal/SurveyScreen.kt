package app.easysignal

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.easysignal.position.ArPose
import app.easysignal.position.ArTracker
import app.easysignal.position.PathPoint
import app.easysignal.position.PosSource
import app.easysignal.position.PositionEngine
import app.easysignal.position.TorchMode
import kotlin.math.hypot
import kotlin.math.max

@Composable
fun SurveyScreen(vm: MeasureViewModel, askNew: Boolean = false, onAsked: () -> Unit = {}) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val pos by vm.engine.state.collectAsStateWithLifecycle()
    val info by vm.surveyInfo.collectAsStateWithLifecycle()
    val wifi by vm.monitor.state.collectAsStateWithLifecycle()

    // ---- permessi camera (AR) e attività fisica (contapassi)
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    val activityPerm = if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACTIVITY_RECOGNITION else null
    var camOk by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    var stepsOk by remember { mutableStateOf(activityPerm == null || granted(activityPerm)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        camOk = granted(Manifest.permission.CAMERA)
        stepsOk = activityPerm == null || granted(activityPerm)
    }
    LaunchedEffect(Unit) {
        val need = listOfNotNull(Manifest.permission.CAMERA.takeUnless { camOk }, activityPerm?.takeUnless { stepsOk })
        if (need.isNotEmpty()) launcher.launch(need.toTypedArray())
    }

    val arSupported = remember { ArTracker.isSupported(ctx) }
    var useAr by remember { mutableStateOf(arSupported) }
    LaunchedEffect(arSupported) { vm.engine.setArAvailable(arSupported) }

    // ---- sensori: contapassi sempre, AR se scelto
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tracker = remember(useAr, camOk) { if (useAr && camOk) ArTracker(activity, vm::onArPose).also { it.onRooms = vm::onRoomSamples } else null }
    // scansione degli ambienti solo durante un rilievo che l'ha scelta
    LaunchedEffect(tracker, info.active, info.roomsOn) { tracker?.roomsEnabled = info.active && info.roomsOn }
    DisposableEffect(lifecycle, tracker, stepsOk) {
        fun resume() { if (stepsOk) vm.startSensors(); vm.setArMessage(tracker?.resume()) }
        fun pause() { vm.stopSensors(); tracker?.pause(); vm.onArInterrupted() }
        val obs = LifecycleEventObserver { _, e ->
            when (e) { Lifecycle.Event.ON_RESUME -> resume(); Lifecycle.Event.ON_PAUSE -> pause(); else -> {} }
        }
        lifecycle.addObserver(obs)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        if (tracker == null) vm.onArPose(ArPose(System.currentTimeMillis(), 0f, 0f, 0f, false, "AR spento"))
        onDispose { lifecycle.removeObserver(obs); pause(); tracker?.close() }
    }

    var correcting by remember { mutableStateOf(false) }
    var showHeat by remember { mutableStateOf(false) }
    var newSurvey by remember { mutableStateOf(false) }
    LaunchedEffect(askNew) { if (askNew) { if (!info.active) newSurvey = true; onAsked() } }
    var resumed by remember { mutableStateOf(false) }
    val resumeTick by vm.resumeTick.collectAsStateWithLifecycle()
    LaunchedEffect(resumeTick) { if (resumeTick > 0) { correcting = true; resumed = true } }
    val net by vm.speedTester.state.collectAsStateWithLifecycle()
    val livePlan by vm.livePlan.collectAsStateWithLifecycle()

    // mappa di calore: ricalcolata (nel nucleo Rust, fuori dal thread principale) quando arrivano misure o correzioni
    val heat by produceState<HeatImage?>(null, showHeat, info.linkSamples, vm.correctionCount, info.startedAt) {
        if (!showHeat) { value = null; return@produceState }
        val pts = vm.survey.link.mapNotNull { m -> vm.engine.positionAt(m.t)?.let { Triple(it.x, it.y, m.rssi.toFloat()) } }
        value = withContext(Dispatchers.Default) { NativeCore.heatmap(pts)?.let(::toHeatImage) }
    }

    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ---- intestazione: segnale e stato
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                val l = wifi.link
                val col = l?.let { rssiColor(it.rssi) } ?: Neu.Muted
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).background(col, CircleShape))
                    Text(l?.let { "${it.ssid} · ${bandOf(it.frequencyMhz)}" } ?: "Non connesso", color = Neu.Muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row {
                    Text(l?.let { "${it.rssi}" } ?: "—", color = col, fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.alignByBaseline())
                    if (l != null) Text(" dBm", color = col, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.alignByBaseline())
                }
            }
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 6.dp)) {
                MonoText("misure ${info.linkSamples} · AP ${info.apCount}", Neu.Ink, 13)
                MonoText("passi ${pos.steps}")
            }
        }

        // ---- anteprima camera (AR) + stato tracciamento
        Box(Modifier.fillMaxWidth().height(if (tracker != null) 160.dp else 84.dp).neuRaised(Neu.Btn).clip(Neu.Btn).background(Neu.Recessed)) {
            // key: se il tracker viene ricreato (AR spento e riacceso) serve una vista nuova
            if (tracker != null) key(tracker) { AndroidView(factory = { tracker.view }, modifier = Modifier.fillMaxSize()) }
            Row(Modifier.padding(8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val (label, color) = when {
                    pos.arTracking && pos.arReason != null -> "AR ok · pochi punti" to Neu.Warn
                    pos.arTracking -> "AR ok" to Neu.Ok
                    tracker != null && pos.arReason != null && pos.arReason != "perso" -> "AR incerto · uso i passi" to Neu.Warn
                    tracker != null -> "AR in aggancio · uso i passi" to Neu.Warn
                    !arSupported -> "AR non supportato · uso i passi" to Neu.Warn
                    else -> "Solo passi" to Neu.Warn
                }
                Pill(label, color)
                Pill("± %.1f m".format(pos.uncertaintyM), Neu.Muted)
                if (info.active && info.roomsOn) Pill("ambienti %.0f m²".format(info.roomsM2), if (info.roomsM2 > 0) Neu.Accent else Neu.Muted)
                if (tracker != null) Pill("punti ${pos.features}", if (pos.features < PositionEngine.MIN_FEATURES) Neu.Warn else Neu.Muted)
                if (net.latencyOn) Pill("ping " + (net.lastGatewayMs?.let { "%.0f".format(it) } ?: "–") + " / " +
                    (net.lastInternetMs?.let { "%.0f ms".format(it) } ?: "– ms"), latencyColor(net.lastGatewayMs))
            }
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
              // la riga di sinistra scorre se non ci sta; "Spegni AR" resta sempre visibile a destra
              Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("passo %.2f m%s".format(pos.stepLengthM, if (pos.stepCalibrated) " ✓" else ""), if (pos.stepCalibrated) Neu.Ok else Neu.Muted)
                if (vm.barometer.available) Pill("piano %+d · %+.1f m".format(pos.floor, pos.heightM), if (pos.floor != 0) Neu.Accent else Neu.Muted)
                val rttCount = wifi.rtt.size
                if (rttCount > 0) Pill("RTT $rttCount AP", Neu.Accent)
                if (tracker != null) {
                    val torch by tracker.torchOn.collectAsStateWithLifecycle()
                    var mode by remember(tracker) { mutableStateOf(tracker.torchMode) }
                    Pill("torcia " + when (mode) { TorchMode.AUTO -> if (torch) "auto · accesa" else "auto"; TorchMode.ON -> "accesa"; TorchMode.OFF -> "spenta" },
                        if (torch) Neu.Warn else Neu.Ink, icon = Ico.Torch,
                        onClick = { mode = when (mode) { TorchMode.AUTO -> TorchMode.ON; TorchMode.ON -> TorchMode.OFF; TorchMode.OFF -> TorchMode.AUTO }; tracker.torchMode = mode })
                }
              }
                if (arSupported && camOk) Pill(if (useAr) "Spegni AR" else "Accendi AR", Neu.Ink, onClick = { useAr = !useAr })
            }
        }
        val warn = when {
            info.arMessage != null -> info.arMessage
            !camOk && useAr -> "Serve il permesso fotocamera per l'AR."
            !stepsOk -> "Serve il permesso \"Attività fisica\" per contare i passi."
            tracker != null && !pos.arTracking && info.arFailure.isNotEmpty() && info.arFailure != "NONE" ->
                "AR perso (${arReason(info.arFailure)}): uso i passi. Correggi la posizione quando arrivi in un punto che riconosci."
            else -> null
        }
        warn?.let { Banner(it, Color(0xFFFEF3C7), Neu.Warn) }
        if (correcting && resumed) Banner("Rilievo ripreso. Vai al punto dove avevi finito (cerchio bianco) e premi Annulla, " +
            "oppure tocca sulla mappa il punto in cui ti trovi ora.", Color(0xFFD1FAE5), Color(0xFF065F46))
        else if (correcting) Banner("Tocca sulla mappa il punto in cui ti trovi ora.", Color(0xFFD1FAE5), Color(0xFF065F46))
        net.error?.let { Banner(it, Color(0xFFFEE2E2), Color(0xFF7F1D1D)) }
        val speed = remember(pos.pathVersion) { recentSpeed(vm) }
        if (info.active && speed > 0.8f) Banner("Rallenta: ~%.1f m/s. Il segnale si aggiorna ogni ~2,5 s.".format(speed), Color(0xFFFEE2E2), Color(0xFF7F1D1D))

        // ---- nome del rilievo appena salvato
        val just by vm.justSaved.collectAsStateWithLifecycle()
        just?.let { m ->
            var name by remember(m.id) { mutableStateOf(m.name) }
            AlertDialog(
                onDismissRequest = vm::dismissJustSaved,
                title = { Text("Rilievo salvato") },
                text = {
                    Column {
                        Text("%.1f m · %d misure · %d AP".format(m.distanceM, m.linkCount, m.apCount), color = Neu.Muted, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true)
                    }
                },
                confirmButton = { TextButton(onClick = { vm.renameSaved(m.id, name); vm.dismissJustSaved() }) { Text("Salva") } },
                dismissButton = { TextButton(onClick = { vm.renameSaved(m.id, name); vm.dismissJustSaved(); vm.openSaved.value = m.id }) { Text("Salva e apri") } },
            )
        }

        // ---- mappa
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            NeuTabs(listOf("Percorso", "Mappa di calore"), if (showHeat) 1 else 0, { showHeat = it == 1 }, Modifier.weight(1f))
            if (showHeat) heat?.let { MonoText("misurato %d%%".format((it.coverage * 100).toInt()), Neu.Accent) }
        }
        SurveyMap(vm, pos.pathVersion, info.version, correcting, if (showHeat) heat else null, livePlan, Modifier.weight(1f)) { x, y ->
            vm.correctTo(x, y); correcting = false; resumed = false
        }
        if (showHeat) HeatLegend()

        // ---- comandi durante il rilievo: segnare un AP, prova di velocità
        if (info.active) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            var apMenu by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                NeuButton(onClick = { apMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Ico.Pin, null, Modifier.size(18.dp), tint = Neu.Accent); Text("AP qui", fontSize = 13.sp, maxLines = 1)
                }
                DropdownMenu(expanded = apMenu, onDismissRequest = { apMenu = false }) {
                    Text("Quale AP è qui vicino?", color = Neu.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    val l = wifi.link
                    if (l != null) DropdownMenuItem(text = { Text("● ${l.ssid} (connesso, ${bandOf(l.frequencyMhz)})") },
                        onClick = { vm.markApHere(l.bssid, l.ssid); apMenu = false })
                    for (ap in wifi.aps.filter { it.bssid != l?.bssid }.take(8)) DropdownMenuItem(
                        text = { Text("${ap.ssid} · ${bandOf(ap.frequencyMhz)} · ${ap.rssi} dBm", fontSize = 13.sp) },
                        onClick = { vm.markApHere(ap.bssid, ap.ssid); apMenu = false })
                }
            }
            NeuButton(onClick = { vm.speedTester.download() }, enabled = !net.downloading, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Ico.Bolt, null, Modifier.size(18.dp), tint = Neu.Warn)
                Text(when {
                    net.downloading -> net.downloadProgressMbps?.let { "%.0f Mbit/s…".format(it) } ?: "Misuro…"
                    net.lastMbps != null -> "Velocità qui (%.0f)".format(net.lastMbps)
                    else -> "Velocità qui"
                }, fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
        }

        if (newSurvey) NewSurveyDialog(vm, arSupported, camOk, stepsOk) { newSurvey = false }

        // ---- comandi
        // tre pulsanti della stessa altezza, testo sempre su una riga
        val btn = Modifier.height(48.dp)
        val pad = PaddingValues(horizontal = 6.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            LiquidButton(onClick = { if (info.active) vm.toggleSurvey() else newSurvey = true }, modifier = btn.weight(1.4f), contentPadding = pad) {
                Text(if (info.active) "Ferma" else "Nuovo rilievo", maxLines = 1, softWrap = false)
            }
            NeuButton(onClick = { correcting = !correcting; resumed = false }, enabled = info.active, modifier = btn.weight(1f), contentPadding = pad) {
                Text(if (correcting) "Annulla" else "Correggi", maxLines = 1, softWrap = false)
            }
            val saved by vm.saved.collectAsStateWithLifecycle()
            NeuButton(onClick = { vm.openSaved.value = saved.firstOrNull()?.id }, modifier = btn.weight(0.8f), contentPadding = pad,
                enabled = saved.isNotEmpty() && !info.active) { Text("Apri", maxLines = 1, softWrap = false) }
        }
    }
}

private val planImages = java.util.WeakHashMap<Bitmap, ImageBitmap>()

fun latencyColor(ms: Float?): Color = when {
    ms == null -> Neu.Bad
    ms < 10 -> Neu.Ok
    ms < 30 -> Neu.Warn
    else -> Color(0xFFC2410C)
}

private fun recentSpeed(vm: MeasureViewModel): Float {
    val path = vm.engine.pathSnapshot()
    if (path.size < 2) return 0f
    val last = path.last()
    val from = path.lastOrNull { last.t - it.t >= 3_000 } ?: return 0f
    return hypot(last.x - from.x, last.y - from.y) / ((last.t - from.t) / 1000f)
}

private fun arReason(r: String) = when (r) {
    "INSUFFICIENT_LIGHT" -> "poca luce"
    "INSUFFICIENT_FEATURES" -> "superfici troppo uniformi"
    "EXCESSIVE_MOTION" -> "movimento troppo veloce"
    "CAMERA_UNAVAILABLE" -> "camera occupata"
    "BAD_STATE" -> "errore interno"
    "AR spento" -> "spento"
    else -> r.lowercase()
}

@Composable
private fun SurveyMap(
    vm: MeasureViewModel, pathVersion: Int, dataVersion: Int, correcting: Boolean, heat: HeatImage?,
    plan: Pair<Bitmap, PlanInfo>?, modifier: Modifier, onTap: (Float, Float) -> Unit,
) {
    // trasformazione mondo (metri) → schermo, ricalcolata a ogni disegno
    var view by remember { mutableStateOf(MapView(0f, 0f, 1f)) }
    val pathCacheRef = remember { arrayOfNulls<PathCache>(1) }   // non è uno stato: scriverlo mentre si disegna non deve ridisegnare
    Canvas(
        modifier.fillMaxWidth().neuInset(Neu.Btn).clip(Neu.Btn)
            .pointerInput(correcting) {
                if (correcting) detectTapGestures { o -> val v = view; onTap((o.x - v.ox) / v.k, (o.y - v.oy) / v.k) }
            },
    ) {
        @Suppress("UNUSED_EXPRESSION") pathVersion; dataVersion // ridisegna quando cambiano
        val path = vm.engine.pathSnapshot()
        val pos = vm.engine.state.value
        // limiti in un solo passaggio, senza liste intermedie (i rilievi lunghi hanno decine di migliaia di punti)
        var x0 = pos.x; var x1 = pos.x; var y0 = pos.y; var y1 = pos.y
        for (q in path) { if (q.x < x0) x0 = q.x; if (q.x > x1) x1 = q.x; if (q.y < y0) y0 = q.y; if (q.y > y1) y1 = q.y }
        val minX = x0 - 1.5f; val maxX = x1 + 1.5f
        val minY = y0 - 1.5f; val maxY = y1 + 1.5f
        val spanX = max(maxX - minX, 8f); val spanY = max(maxY - minY, 8f)
        val k = minOf(size.width / spanX, size.height / spanY)
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        val v = MapView(size.width / 2 - cx * k, size.height / 2 - cy * k, k).also { view = it }
        fun s(x: Float, y: Float) = Offset(x * v.k + v.ox, y * v.k + v.oy)

        // griglia di 1 m
        val gx0 = kotlin.math.floor((-v.ox) / k).toInt(); val gx1 = kotlin.math.ceil((size.width - v.ox) / k).toInt()
        val gy0 = kotlin.math.floor((-v.oy) / k).toInt(); val gy1 = kotlin.math.ceil((size.height - v.oy) / k).toInt()
        for (gx in gx0..gx1) drawLine(Neu.Outline.copy(alpha = .7f), s(gx.toFloat(), gy0.toFloat()), s(gx.toFloat(), gy1.toFloat()), 1f)
        for (gy in gy0..gy1) drawLine(Neu.Outline.copy(alpha = .7f), s(gx0.toFloat(), gy.toFloat()), s(gx1.toFloat(), gy.toFloat()), 1f)

        // pianta (se il rilievo ripreso ne ha una), sotto a tutto
        plan?.let { (bmp, p) ->
            val o = s(p.x, p.y)
            val img = planImages.getOrPut(bmp) { bmp.asImageBitmap() }
            withTransform({
                translate(o.x, o.y)
                rotate(Math.toDegrees(p.r.toDouble()).toFloat(), pivot = Offset.Zero)
                scale(p.s * k, p.s * k, pivot = Offset.Zero)
            }) { drawImage(img, alpha = p.alpha) }
        }
        // mappa di calore sotto al percorso (celle non misurate trasparenti)
        heat?.let { h ->
            val o = s(h.x0, h.y0)
            drawImage(h.image, srcOffset = IntOffset.Zero, srcSize = IntSize(h.cols, h.rows),
                dstOffset = IntOffset(o.x.toInt(), o.y.toInt()),
                dstSize = IntSize((h.cols * h.cell * k).toInt(), (h.rows * h.cell * k).toInt()),
                alpha = 0.85f, filterQuality = FilterQuality.Low)
        }
        // percorso (viola dove la posizione veniva dai soli passi)
        // Percorso e misure già fatti stanno in un'immagine ridisegnata solo quando cambia la vista, arriva una
        // correzione o si attiva il calore; a ogni fotogramma si disegna solo la coda nuova. Così la mappa resta
        // fluida anche dopo un rilievo di 30 minuti (decine di migliaia di punti).
        val rewrite = pos.pathVersion - path.size          // cambia a ogni correzione o riscrittura del percorso
        val heatOn = heat != null
        var cache = pathCacheRef[0]
        if (cache == null || cache.k != v.k || cache.ox != v.ox || cache.oy != v.oy || cache.w != size.width.toInt() ||
            cache.h != size.height.toInt() || cache.rewrite != rewrite || cache.heatOn != heatOn || vm.survey.rooms.samples.size - cache.roomsUpto > 300 ||
            path.size < cache.pathUpto || path.size - cache.pathUpto > 400 || vm.survey.link.size - cache.linkUpto > 40
        ) {
            cache = buildPathCache(vm, path, v, size.width.toInt(), size.height.toInt(), rewrite, heatOn)
            pathCacheRef[0] = cache
        }
        drawImage(cache.image)
        // coda: dall'ultimo punto nell'immagine a oggi
        for (i in maxOf(1, cache.pathUpto) until path.size) {
            val pa = path[i - 1]; val pb = path[i]
            if (pb.t - pa.t > SurveyStore.GAP_MS) continue
            drawLine(if (pb.source == PosSource.STEPS) PATH_STEPS else PATH_AR, s(pa.x, pa.y), s(pb.x, pb.y), 5f)
        }
        val link = vm.survey.link
        for (i in cache.linkUpto until link.size) {
            val m = link[i]
            val p = vm.engine.positionAt(m.t) ?: continue
            if (heatOn) drawCircle(PATH_AR, radius = 3.5f, center = s(p.x, p.y))
            else drawCircle(Color(heatColor(m.rssi.toFloat())), radius = 9f, center = s(p.x, p.y))
        }
        // AP segnati
        for (m in vm.survey.marks) {
            val p = if (m.x != null && m.y != null) Offset(m.x, m.y) else vm.engine.positionAt(m.t)?.let { Offset(it.x, it.y) } ?: continue
            val o = s(p.x, p.y)
            drawCircle(Neu.Accent.copy(alpha = .25f), radius = 24f, center = o)
            drawCircle(Neu.Accent, radius = 14f, center = o)
            drawCircle(Color.White, radius = 14f, center = o, style = Stroke(4f))
        }
        // partenza
        path.firstOrNull()?.let { val o = s(it.x, it.y); drawRect(Neu.Ink, Offset(o.x - 9, o.y - 9), Size(18f, 18f), style = Stroke(4f)) }
        // posizione attuale e incertezza
        val c = s(pos.x, pos.y)
        drawCircle(Neu.Primary.copy(alpha = .22f), radius = max(pos.uncertaintyM * k, 26f), center = c)
        drawCircle(Neu.Primary, radius = max(pos.uncertaintyM * k, 26f), center = c, style = Stroke(2f))
        drawCircle(Color.White, radius = 14f, center = c)
        drawCircle(Neu.Ink, radius = 14f, center = c, style = Stroke(5f))
        // scala
        drawLine(Neu.Ink, Offset(36f, size.height - 34f), Offset(36f + k, size.height - 34f), 4f)
        drawContext.canvas.nativeCanvas.drawText("1 m", 36f, size.height - 46f, scalePaint)
    }
}

private val scalePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Neu.Ink.toArgb(); textSize = 32f }

/** Percorso: ardesia con l'AR, viola dove la posizione viene dai soli passi. */
private val PATH_AR = Neu.Ink.copy(alpha = .6f)
private val PATH_STEPS = Neu.Steps.copy(alpha = .85f)

private class PathCache(
    val image: ImageBitmap, val k: Float, val ox: Float, val oy: Float, val w: Int, val h: Int,
    val rewrite: Int, val heatOn: Boolean, val pathUpto: Int, val linkUpto: Int, val roomsUpto: Int,
)

/** Disegna percorso e misure in un'immagine grande quanto la mappa (si salta ciò che dista meno di 2 px). */
private fun buildPathCache(vm: MeasureViewModel, path: List<PathPoint>, v: MapView, w: Int, h: Int, rewrite: Int, heatOn: Boolean): PathCache {
    val bmp = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    // scansione degli ambienti, sotto al percorso
    val roomsUpto = vm.survey.rooms.samples.size
    vm.survey.roomCells()?.let { ReportRenderer.drawRooms(c, it.cleaned(path), v.k, { x -> x * v.k + v.ox }, { y -> y * v.k + v.oy }, 1f, fillFloor = !heatOn) }
    val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 5f
        strokeJoin = android.graphics.Paint.Join.ROUND; strokeCap = android.graphics.Paint.Cap.ROUND
    }
    val arPath = android.graphics.Path(); val stepPath = android.graphics.Path()
    fun sx(x: Float) = x * v.k + v.ox
    fun sy(y: Float) = y * v.k + v.oy
    val minStep = 2f / v.k
    var last: PathPoint? = null
    for (b in path) {
        val a = last
        val target = if (b.source == PosSource.STEPS) stepPath else arPath
        when {
            a == null || b.t - a.t > SurveyStore.GAP_MS -> { target.moveTo(sx(b.x), sy(b.y)); last = b }
            b.source != a.source -> { target.moveTo(sx(a.x), sy(a.y)); target.lineTo(sx(b.x), sy(b.y)); last = b }
            kotlin.math.abs(b.x - a.x) + kotlin.math.abs(b.y - a.y) >= minStep -> { target.lineTo(sx(b.x), sy(b.y)); last = b }
        }
    }
    path.lastOrNull()?.let { b -> val a = last; if (a != null && b !== a && b.t - a.t <= SurveyStore.GAP_MS) (if (b.source == PosSource.STEPS) stepPath else arPath).lineTo(sx(b.x), sy(b.y)) }
    pen.color = PATH_AR.toArgb(); c.drawPath(arPath, pen)
    pen.color = PATH_STEPS.toArgb(); c.drawPath(stepPath, pen)
    val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val link = vm.survey.link
    for (m in link) {
        val p = vm.engine.positionAt(m.t) ?: continue
        if (heatOn) { dot.color = PATH_AR.toArgb(); c.drawCircle(sx(p.x), sy(p.y), 3.5f, dot) }
        else { dot.color = heatColor(m.rssi.toFloat()); c.drawCircle(sx(p.x), sy(p.y), 9f, dot) }
    }
    return PathCache(bmp.asImageBitmap(), v.k, v.ox, v.oy, w, h, rewrite, heatOn, path.size, link.size, roomsUpto)
}

/** Mappa di calore pronta da disegnare: 1 pixel = 1 cella. */
class HeatImage(val image: ImageBitmap, val x0: Float, val y0: Float, val cell: Float, val cols: Int, val rows: Int, val coverage: Float)

private fun toHeatImage(g: HeatGrid): HeatImage? {
    if (g.cols <= 0 || g.rows <= 0) return null
    val px = IntArray(g.cols * g.rows)
    var measured = 0
    for (i in px.indices) {
        val v = g.values[i]
        if (v.isNaN()) px[i] = 0 else { px[i] = heatColor(v); measured++ }
    }
    val bmp = Bitmap.createBitmap(px, g.cols, g.rows, Bitmap.Config.ARGB_8888)
    return HeatImage(bmp.asImageBitmap(), g.x0, g.y0, g.cell, g.cols, g.rows, measured.toFloat() / px.size)
}

/** Scala continua da −90 a −30 dBm: rosso, arancio, giallo, verde chiaro, verde, azzurro (eccellente). */
fun heatColor(dbm: Float): Int {
    val stops = HEAT_STOPS
    val cols = HEAT_COLORS
    if (dbm <= stops.first()) return cols.first()
    if (dbm >= stops.last()) return cols.last()
    val i = (0 until stops.size - 1).first { dbm < stops[it + 1] }
    val f = (dbm - stops[i]) / (stops[i + 1] - stops[i])
    fun ch(c: Int, sh: Int) = (c shr sh) and 0xFF
    fun mix(sh: Int) = (ch(cols[i], sh) + (ch(cols[i + 1], sh) - ch(cols[i], sh)) * f).toInt()
    return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
}

val HEAT_STOPS = floatArrayOf(-90f, -80f, -70f, -60f, -45f, -30f)
val HEAT_COLORS = intArrayOf(
    0xFFDC2626.toInt(), 0xFFEA580C.toInt(), 0xFFE0A800.toInt(),
    0xFF65A30D.toInt(), 0xFF059669.toInt(), 0xFF0284C7.toInt(),
)

@Composable
private fun HeatLegend() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MonoText("−90", Neu.Bad)
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(
            androidx.compose.ui.graphics.Brush.horizontalGradient(HEAT_COLORS.map { Color(it) })))
        MonoText("−30 dBm", Neu.Accent)
    }
}

private data class MapView(val ox: Float, val oy: Float, val k: Float)

/** Pillola di vetro sopra l'anteprima della fotocamera. */
@Composable
private fun Pill(text: String, color: Color, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.clip(CircleShape).background(Color(0xE6E8EEF2)).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = if (onClick != null) 9.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        icon?.let { Icon(it, null, Modifier.size(15.dp), tint = color) }
        Text(text, color = color, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Banner(text: String, bg: Color, fg: Color) {
    Text(text, color = fg, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.fillMaxWidth().background(bg, RoundedCornerShape(12.dp)).padding(10.dp))
}
