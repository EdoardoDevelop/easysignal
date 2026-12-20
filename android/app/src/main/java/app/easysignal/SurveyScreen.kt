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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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

private val SNavy = Color(0xFF0B1726)
private val SSurface = Color(0xFF12233A)
private val SLine = Color(0xFF243B58)
private val SInk = Color(0xFFE8EEF5)
private val SMuted = Color(0xFF8FA3B8)

@Composable
fun SurveyScreen(vm: MeasureViewModel) {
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
    val tracker = remember(useAr, camOk) { if (useAr && camOk) ArTracker(activity, vm::onArPose).also { it.onWalls = vm::onArWalls } else null }
    // riconoscimento dei muri solo durante un rilievo con la bozza della pianta scelta
    LaunchedEffect(tracker, info.active, info.wallsOn) { tracker?.wallsEnabled = info.active && info.wallsOn }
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // ---- intestazione: segnale e stato
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                val l = wifi.link
                Text(l?.let { "${it.ssid} · ${bandOf(it.frequencyMhz)}" } ?: "Non connesso", color = SMuted, fontSize = 12.sp)
                Text(l?.let { "${it.rssi} dBm" } ?: "—", color = l?.let { rssiColor(it.rssi) } ?: SMuted, fontSize = 34.sp, fontWeight = FontWeight.Light)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("misure ${info.linkSamples} · AP ${info.apCount}", color = SInk, fontSize = 13.sp)
                Text("passi ${pos.steps}", color = SMuted, fontSize = 12.sp)
            }
        }

        // ---- anteprima camera (AR) + stato tracciamento
        Box(Modifier.fillMaxWidth().height(if (tracker != null) 160.dp else 84.dp).clip(RoundedCornerShape(14.dp)).background(SSurface)) {
            // key: se il tracker viene ricreato (AR spento e riacceso) serve una vista nuova
            if (tracker != null) key(tracker) { AndroidView(factory = { tracker.view }, modifier = Modifier.fillMaxSize()) }
            Row(Modifier.padding(8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val (label, color) = when {
                    pos.arTracking && pos.arReason != null -> "AR ok · pochi punti" to Color(0xFFFACC15)
                    pos.arTracking -> "AR ok" to Color(0xFF34D399)
                    tracker != null && pos.arReason != null && pos.arReason != "perso" -> "AR incerto · uso i passi" to Color(0xFFFACC15)
                    tracker != null -> "AR in aggancio · uso i passi" to Color(0xFFFACC15)
                    !arSupported -> "AR non supportato · uso i passi" to Color(0xFFFACC15)
                    else -> "Solo passi" to Color(0xFFFACC15)
                }
                Pill(label, color)
                Pill("± %.1f m".format(pos.uncertaintyM), SMuted)
                if (info.active && info.wallsOn) Pill("muri ${info.wallCount}", if (info.wallCount > 0) Color(0xFFB8C4D6) else SMuted)
                if (tracker != null) Pill("punti ${pos.features}", if (pos.features < PositionEngine.MIN_FEATURES) Color(0xFFFACC15) else SMuted)
                if (net.latencyOn) Pill("ping " + (net.lastGatewayMs?.let { "%.0f".format(it) } ?: "–") + " / " +
                    (net.lastInternetMs?.let { "%.0f ms".format(it) } ?: "– ms"), latencyColor(net.lastGatewayMs))
            }
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("passo %.2f m%s".format(pos.stepLengthM, if (pos.stepCalibrated) " ✓" else ""), if (pos.stepCalibrated) Color(0xFF34D399) else SMuted)
                if (vm.barometer.available) Pill("piano %+d · %+.1f m".format(pos.floor, pos.heightM), if (pos.floor != 0) Color(0xFF22D3EE) else SMuted)
                val rttCount = wifi.rtt.size
                if (rttCount > 0) Pill("RTT $rttCount AP", Color(0xFF22D3EE))
                if (tracker != null) {
                    val torch by tracker.torchOn.collectAsStateWithLifecycle()
                    var mode by remember(tracker) { mutableStateOf(tracker.torchMode) }
                    Pill("🔦 " + when (mode) { TorchMode.AUTO -> if (torch) "auto · accesa" else "auto"; TorchMode.ON -> "accesa"; TorchMode.OFF -> "spenta" },
                        if (torch) Color(0xFFFACC15) else SInk,
                        onClick = { mode = when (mode) { TorchMode.AUTO -> TorchMode.ON; TorchMode.ON -> TorchMode.OFF; TorchMode.OFF -> TorchMode.AUTO }; tracker.torchMode = mode })
                }
                if (arSupported && camOk) Pill(if (useAr) "Spegni AR" else "Accendi AR", SInk, onClick = { useAr = !useAr })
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
        warn?.let { Banner(it, Color(0xFF3A3316), Color(0xFFFEF08A)) }
        if (correcting && resumed) Banner("Rilievo ripreso. Vai al punto dove avevi finito (cerchio bianco) e premi Annulla, " +
            "oppure tocca sulla mappa il punto in cui ti trovi ora.", Color(0xFF123A2C), Color(0xFFA7F3D0))
        else if (correcting) Banner("Tocca sulla mappa il punto in cui ti trovi ora.", Color(0xFF123A2C), Color(0xFFA7F3D0))
        net.error?.let { Banner(it, Color(0xFF3A1E24), Color(0xFFFECACA)) }
        val speed = remember(pos.pathVersion) { recentSpeed(vm) }
        if (info.active && speed > 0.8f) Banner("Rallenta: ~%.1f m/s. Il segnale si aggiorna ogni ~2,5 s.".format(speed), Color(0xFF3A1E24), Color(0xFFFECACA))

        // ---- nome del rilievo appena salvato
        val just by vm.justSaved.collectAsStateWithLifecycle()
        just?.let { m ->
            var name by remember(m.id) { mutableStateOf(m.name) }
            AlertDialog(
                onDismissRequest = vm::dismissJustSaved,
                title = { Text("Rilievo salvato") },
                text = {
                    Column {
                        Text("%.1f m · %d misure · %d AP".format(m.distanceM, m.linkCount, m.apCount), color = SMuted, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true)
                    }
                },
                confirmButton = { TextButton(onClick = { vm.renameSaved(m.id, name); vm.dismissJustSaved() }) { Text("Salva") } },
                dismissButton = { TextButton(onClick = { vm.renameSaved(m.id, name); vm.dismissJustSaved(); vm.openSaved.value = m.id }) { Text("Salva e apri") } },
            )
        }

        // ---- mappa
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = !showHeat, onClick = { showHeat = false }, label = { Text("Percorso") })
            FilterChip(selected = showHeat, onClick = { showHeat = true }, label = { Text("Mappa di calore") })
            if (showHeat) heat?.let { Text("misurato %d%%".format((it.coverage * 100).toInt()), color = SMuted, fontSize = 12.sp) }
        }
        SurveyMap(vm, pos.pathVersion, info.version, correcting, if (showHeat) heat else null, livePlan, Modifier.weight(1f)) { x, y ->
            vm.correctTo(x, y); correcting = false; resumed = false
        }
        if (showHeat) HeatLegend()

        // ---- comandi durante il rilievo: segnare un AP, prova di velocità
        if (info.active) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            var apMenu by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { apMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("📍 AP qui") }
                DropdownMenu(expanded = apMenu, onDismissRequest = { apMenu = false }) {
                    Text("Quale AP è qui vicino?", color = SMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    val l = wifi.link
                    if (l != null) DropdownMenuItem(text = { Text("● ${l.ssid} (connesso, ${bandOf(l.frequencyMhz)})") },
                        onClick = { vm.markApHere(l.bssid, l.ssid); apMenu = false })
                    for (ap in wifi.aps.filter { it.bssid != l?.bssid }.take(8)) DropdownMenuItem(
                        text = { Text("${ap.ssid} · ${bandOf(ap.frequencyMhz)} · ${ap.rssi} dBm", fontSize = 13.sp) },
                        onClick = { vm.markApHere(ap.bssid, ap.ssid); apMenu = false })
                }
            }
            OutlinedButton(onClick = { vm.speedTester.download() }, enabled = !net.downloading, modifier = Modifier.weight(1f)) {
                Text(when {
                    net.downloading -> net.downloadProgressMbps?.let { "%.0f Mbit/s…".format(it) } ?: "Misuro…"
                    net.lastMbps != null -> "⚡ Velocità qui (%.0f)".format(net.lastMbps)
                    else -> "⚡ Velocità qui"
                }, maxLines = 1)
            }
        }

        if (newSurvey) NewSurveyDialog(vm, arSupported, camOk, stepsOk) { newSurvey = false }

        // ---- comandi
        // tre pulsanti della stessa altezza, testo sempre su una riga
        val btn = Modifier.height(48.dp)
        val pad = PaddingValues(horizontal = 6.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            Button(onClick = { if (info.active) vm.toggleSurvey() else newSurvey = true }, modifier = btn.weight(1.4f), contentPadding = pad) {
                Text(if (info.active) "Ferma" else "Nuovo rilievo", maxLines = 1, softWrap = false)
            }
            OutlinedButton(onClick = { correcting = !correcting; resumed = false }, enabled = info.active, modifier = btn.weight(1f), contentPadding = pad) {
                Text(if (correcting) "Annulla" else "Correggi", maxLines = 1, softWrap = false)
            }
            val saved by vm.saved.collectAsStateWithLifecycle()
            OutlinedButton(onClick = { vm.openSaved.value = saved.firstOrNull()?.id }, modifier = btn.weight(0.8f), contentPadding = pad,
                enabled = saved.isNotEmpty() && !info.active) { Text("Apri", maxLines = 1, softWrap = false) }
        }
    }
}

private val planImages = java.util.WeakHashMap<Bitmap, ImageBitmap>()

fun latencyColor(ms: Float?): Color = when {
    ms == null -> Color(0xFFEF4444)
    ms < 10 -> Color(0xFF34D399)
    ms < 30 -> Color(0xFFFACC15)
    else -> Color(0xFFFB923C)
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
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF0E1D31))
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
        for (gx in gx0..gx1) drawLine(SLine.copy(alpha = .5f), s(gx.toFloat(), gy0.toFloat()), s(gx.toFloat(), gy1.toFloat()), 1f)
        for (gy in gy0..gy1) drawLine(SLine.copy(alpha = .5f), s(gx0.toFloat(), gy.toFloat()), s(gx1.toFloat(), gy.toFloat()), 1f)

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
        // percorso (tratteggio giallo dove la posizione veniva dai soli passi)
        // Percorso e misure già fatti stanno in un'immagine ridisegnata solo quando cambia la vista, arriva una
        // correzione o si attiva il calore; a ogni fotogramma si disegna solo la coda nuova. Così la mappa resta
        // fluida anche dopo un rilievo di 30 minuti (decine di migliaia di punti).
        val rewrite = pos.pathVersion - path.size          // cambia a ogni correzione o riscrittura del percorso
        val heatOn = heat != null
        var cache = pathCacheRef[0]
        if (cache == null || cache.k != v.k || cache.ox != v.ox || cache.oy != v.oy || cache.w != size.width.toInt() ||
            cache.h != size.height.toInt() || cache.rewrite != rewrite || cache.heatOn != heatOn ||
            path.size < cache.pathUpto || path.size - cache.pathUpto > 400 || vm.survey.link.size - cache.linkUpto > 40
        ) {
            cache = buildPathCache(vm, path, v, size.width.toInt(), size.height.toInt(), rewrite, heatOn)
            pathCacheRef[0] = cache
        }
        // bozza della pianta: muri riconosciuti dall'AR, sotto al percorso
        for (w in vm.survey.walls.values) drawLine(Color(0xFFB8C4D6), s(w.x1, w.y1), s(w.x2, w.y2), 7f, cap = StrokeCap.Round)
        drawImage(cache.image)
        // coda: dall'ultimo punto nell'immagine a oggi
        for (i in maxOf(1, cache.pathUpto) until path.size) {
            val pa = path[i - 1]; val pb = path[i]
            if (pb.t - pa.t > SurveyStore.GAP_MS) continue
            drawLine(if (pb.source == PosSource.STEPS) Color(0x99FACC15) else Color(0x55FFFFFF), s(pa.x, pa.y), s(pb.x, pb.y), 3f)
        }
        val link = vm.survey.link
        for (i in cache.linkUpto until link.size) {
            val m = link[i]
            val p = vm.engine.positionAt(m.t) ?: continue
            if (heatOn) drawCircle(Color.White.copy(alpha = .6f), radius = 3.5f, center = s(p.x, p.y))
            else drawCircle(Color(heatColor(m.rssi.toFloat())), radius = 9f, center = s(p.x, p.y))
        }
        // AP segnati
        for (m in vm.survey.marks) {
            val p = if (m.x != null && m.y != null) Offset(m.x, m.y) else vm.engine.positionAt(m.t)?.let { Offset(it.x, it.y) } ?: continue
            val o = s(p.x, p.y)
            drawCircle(Color(0xFF22D3EE), radius = 13f, center = o)
            drawCircle(SNavy, radius = 13f, center = o, style = Stroke(4f))
            drawCircle(SNavy, radius = 4f, center = o)
        }
        // partenza
        path.firstOrNull()?.let { val o = s(it.x, it.y); drawRect(Color.White, Offset(o.x - 9, o.y - 9), Size(18f, 18f), style = Stroke(4f)) }
        // posizione attuale e incertezza
        val c = s(pos.x, pos.y)
        drawCircle(Color.White.copy(alpha = .12f), radius = max(pos.uncertaintyM * k, 14f), center = c)
        drawCircle(Color.White, radius = 12f, center = c)
        drawCircle(SNavy, radius = 12f, center = c, style = Stroke(5f))
        // scala
        drawLine(SMuted, Offset(16f, size.height - 18f), Offset(16f + k, size.height - 18f), 4f)
    }
}

private class PathCache(
    val image: ImageBitmap, val k: Float, val ox: Float, val oy: Float, val w: Int, val h: Int,
    val rewrite: Int, val heatOn: Boolean, val pathUpto: Int, val linkUpto: Int,
)

/** Disegna percorso e misure in un'immagine grande quanto la mappa (si salta ciò che dista meno di 2 px). */
private fun buildPathCache(vm: MeasureViewModel, path: List<PathPoint>, v: MapView, w: Int, h: Int, rewrite: Int, heatOn: Boolean): PathCache {
    val bmp = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f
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
    pen.color = 0x55FFFFFF; c.drawPath(arPath, pen)
    pen.color = 0x99FACC15.toInt(); c.drawPath(stepPath, pen)
    val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val link = vm.survey.link
    for (m in link) {
        val p = vm.engine.positionAt(m.t) ?: continue
        if (heatOn) { dot.color = 0x99FFFFFF.toInt(); c.drawCircle(sx(p.x), sy(p.y), 3.5f, dot) }
        else { dot.color = heatColor(m.rssi.toFloat()); c.drawCircle(sx(p.x), sy(p.y), 9f, dot) }
    }
    return PathCache(bmp.asImageBitmap(), v.k, v.ox, v.oy, w, h, rewrite, heatOn, path.size, link.size)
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
    0xFFEF4444.toInt(), 0xFFFB923C.toInt(), 0xFFFACC15.toInt(),
    0xFFA3E635.toInt(), 0xFF34D399.toInt(), 0xFF22D3EE.toInt(),
)

@Composable
private fun HeatLegend() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("−90", color = SMuted, fontSize = 11.sp)
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(
            androidx.compose.ui.graphics.Brush.horizontalGradient(HEAT_COLORS.map { Color(it) })))
        Text("−30 dBm", color = SMuted, fontSize = 11.sp)
        Text("vuoto = non misurato", color = SMuted, fontSize = 11.sp)
    }
}

private data class MapView(val ox: Float, val oy: Float, val k: Float)

@Composable
private fun Pill(text: String, color: Color, onClick: (() -> Unit)? = null) {
    val m = Modifier.background(Color(0xE60B1726), RoundedCornerShape(99.dp)).padding(horizontal = 10.dp, vertical = 5.dp)
    if (onClick != null) {
        Box(Modifier.clip(RoundedCornerShape(99.dp)).then(Modifier.pointerInput(Unit) { detectTapGestures { onClick() } }).then(m)) {
            Text(text, color = color, fontSize = 12.sp)
        }
    } else Box(m) { Text(text, color = color, fontSize = 12.sp) }
}

@Composable
private fun Banner(text: String, bg: Color, fg: Color) {
    Text(text, color = fg, fontSize = 12.5.sp, modifier = Modifier.fillMaxWidth().background(bg, RoundedCornerShape(12.dp)).padding(10.dp))
}
