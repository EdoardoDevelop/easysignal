package app.easysignal

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Scheda "Salvati": elenco dei rilievi oppure il dettaglio di uno. */
@Composable
fun SavedScreen(vm: MeasureViewModel, onNew: () -> Unit) {
    val openId by vm.openSaved.collectAsStateWithLifecycle()
    val list by vm.saved.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshSaved() }
    val id = openId
    if (id == null) SavedList(list, onOpen = { vm.openSaved.value = it }, onNew = onNew, vm = vm)
    else SavedDetail(vm, id, onBack = { vm.openSaved.value = null })
}

@Composable
private fun SavedList(list: List<SavedMeta>, onOpen: (String) -> Unit, onNew: () -> Unit, vm: MeasureViewModel) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Salvati", color = Neu.Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("Archivio rilievi e mappe di calore", color = Neu.Muted, fontSize = 13.sp)
                }
                NeuIconButton(Ico.Plus, "Nuovo rilievo", onNew, tint = Neu.Accent)
            }
        }
        if (list.isEmpty()) item {
            Text("Nessun rilievo ancora. Avvia un rilievo nella scheda Rilievo: quando premi Ferma viene salvato qui.",
                color = Neu.Muted, fontSize = 14.sp)
        }
        items(list, key = { it.id }) { m ->
            var menu by remember { mutableStateOf(false) }
            var rename by remember { mutableStateOf(false) }
            var delete by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().neuRaised().clip(Neu.Card).clickable { onOpen(m.id) }.padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Thumbnail(vm, m)
                Column(Modifier.weight(1f)) {
                    Text(m.name, color = Neu.Ink, fontSize = 15.sp, lineHeight = 19.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(dateOf(m.startedAt) + " · " + durationOf(m.durationMs), color = Neu.Muted, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    MonoText("%.0f m · ${m.linkCount} mis. · ${m.apCount} AP".format(m.distanceM), size = 11)
                }
                m.avgRssi?.let { RingGauge(it) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Ico.More, "Altre azioni", tint = Neu.Muted) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; rename = true })
                        DropdownMenuItem(text = { Text("Elimina", color = Neu.Bad) }, onClick = { menu = false; delete = true })
                    }
                }
            }
            if (rename) RenameDialog(m.name, onDone = { vm.renameSaved(m.id, it); rename = false }, onCancel = { rename = false })
            if (delete) DeleteDialog(m.name, onYes = { vm.deleteSaved(m.id); delete = false }, onNo = { delete = false })
        }
    }
}

/** Miniatura: i punti misurati con i colori del segnale. Letta una volta sola per rilievo. */
private val thumbs = java.util.concurrent.ConcurrentHashMap<String, List<Triple<Float, Float, Int>>>()

@Composable
private fun Thumbnail(vm: MeasureViewModel, m: SavedMeta) {
    val key = "${m.id}/${m.linkCount}/${m.distanceM}"      // cambia se il rilievo viene ripreso
    val pts by produceState(thumbs[key] ?: emptyList(), key) {
        if (!thumbs.containsKey(key)) value = withContext(Dispatchers.IO) {
            val s = runCatching { vm.store.load(m.id) }.getOrNull()
            val l = s?.link.orEmpty()
            val step = (l.size / 150).coerceAtLeast(1)
            l.filterIndexed { i, _ -> i % step == 0 }.map { Triple(it.x, it.y, heatColor(it.rssi.toFloat())) }.also { thumbs[key] = it }
        }
    }
    Canvas(Modifier.size(56.dp).neuInset(RoundedCornerShape(12.dp), 2.dp).padding(9.dp)) {
        if (pts.isEmpty()) return@Canvas
        val x0 = pts.minOf { it.first }; val x1 = pts.maxOf { it.first }
        val y0 = pts.minOf { it.second }; val y1 = pts.maxOf { it.second }
        val k = size.width / maxOf(x1 - x0, y1 - y0, 1f)
        for ((x, y, c) in pts) drawCircle(Color(c), 3.dp.toPx(), Offset(size.width / 2 + (x - (x0 + x1) / 2) * k, size.height / 2 + (y - (y0 + y1) / 2) * k))
    }
}

/** Segnale medio: anello riempito da −90 a −30 dBm. */
@Composable
private fun RingGauge(rssi: Int) {
    val col = rssiColor(rssi)
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(3.dp)) {
            val st = Stroke(4.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Neu.Outline, 0f, 360f, false, style = st)
            drawArc(col, -90f, 360f * ((rssi + 90) / 60f).coerceIn(0.02f, 1f), false, style = st)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$rssi", color = col, fontSize = 13.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
            Text("dBm", color = Neu.Muted, fontSize = 9.sp, lineHeight = 10.sp)
        }
    }
}

@Composable
private fun RenameDialog(current: String, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Rinomina rilievo") },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onDone(name) }, enabled = name.isNotBlank()) { Text("Salva") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Annulla") } },
    )
}

@Composable
private fun DeleteDialog(name: String, onYes: () -> Unit, onNo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNo,
        title = { Text("Eliminare il rilievo?") },
        text = { Text("\"$name\" verrà cancellato dal telefono. Non si può annullare.") },
        confirmButton = { TextButton(onClick = onYes) { Text("Elimina", color = Neu.Bad) } },
        dismissButton = { TextButton(onClick = onNo) { Text("Annulla") } },
    )
}

@Composable
private fun SavedDetail(vm: MeasureViewModel, id: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by vm.saved.collectAsStateWithLifecycle()
    val tick by vm.storeTick.collectAsStateWithLifecycle()
    val info by vm.surveyInfo.collectAsStateWithLifecycle()
    val meta = list.firstOrNull { it.id == id }
    val survey by produceState<SavedSurvey?>(null, id, tick) { value = withContext(Dispatchers.IO) { vm.store.load(id) } }
    val plan by produceState<Pair<Bitmap, PlanInfo>?>(null, id, tick) {
        value = withContext(Dispatchers.IO) { vm.store.load(id)?.meta?.plan?.let { p -> vm.store.loadPlanBitmap(id)?.let { it to p } } }
    }
    var section by rememberSaveable(id) { mutableIntStateOf(0) }
    val wanted by vm.openSection.collectAsStateWithLifecycle()
    LaunchedEffect(wanted) { wanted?.let { section = it; vm.openSection.value = null } }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var source by remember(id) { mutableStateOf<HeatSource>(HeatSource.Connected) }
    var showRooms by rememberSaveable(id) { mutableStateOf(true) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NeuIconButton(Ico.Back, "Indietro", onBack)
            Text(meta?.name ?: "…", color = Neu.Ink, fontSize = 16.sp, lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            LiquidButton(onClick = { vm.resumeSurvey(id) }, enabled = !info.active) { Text("Riprendi", maxLines = 1) }
            Box {
                NeuIconButton(Ico.More, "Altre azioni", { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; rename = true })
                    if (survey?.rooms?.isEmpty == false)
                        DropdownMenuItem(text = { Text("Elimina scansione degli ambienti") }, onClick = { menu = false; vm.removeRooms(id) })
                    DropdownMenuItem(text = { Text("Elimina", color = Neu.Bad) }, onClick = { menu = false; delete = true })
                }
            }
        }
        val s = survey
        if (s == null) { Text("Caricamento…", color = Neu.Muted); return@Column }
        // la scansione degli ambienti si può nascondere: sparisce anche da PDF e JPG
        val shown = (meta?.let { s.copy(meta = it.copy(plan = s.meta.plan)) } ?: s).let { if (showRooms) it else it.copy(rooms = RoomCells()) }
        Text(Exporter.subtitle(shown), color = Neu.Muted, fontSize = 12.5.sp, lineHeight = 17.sp, letterSpacing = 0.sp)

        // esportazione
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            for (kind in listOf("CSV", "PDF", "JPG")) NeuButton(enabled = busy == null, modifier = Modifier.weight(1f), onClick = {
                busy = kind; error = null
                scope.launch {
                    val f: File? = withContext(Dispatchers.Default) {
                        runCatching {
                            when (kind) { "CSV" -> vm.exporter.csv(shown); "PDF" -> vm.exporter.pdf(shown, plan); else -> vm.exporter.jpg(shown, source, plan) }
                        }.onFailure { error = "Esportazione non riuscita: ${it.message}" }.getOrNull()
                    }
                    busy = null
                    f?.let { ctx.startActivity(vm.exporter.shareIntent(it)) }
                }
            }) {
                Icon(when (kind) { "CSV" -> Ico.Download; "PDF" -> Ico.Doc; else -> Ico.Picture }, "Esporta", Modifier.size(18.dp), tint = Neu.Accent)
                Text(if (busy == kind) "…" else kind)
            }
        }
        error?.let { Text(it, color = Neu.Bad, fontSize = 12.sp) }

        NeuTabs(listOf("Mappa", "Reti Wi-Fi", "Canali"), section, { section = it })
        when (section) {
            0 -> MapSection(vm, shown, plan, source, onSource = { source = it },
                hasRooms = !s.rooms.isEmpty, roomsVisible = showRooms, onRooms = { showRooms = !showRooms })
            1 -> NetworksSection(shown)
            else -> ChannelsSection(shown)
        }
    }
    if (rename) RenameDialog(meta?.name ?: "", onDone = { vm.renameSaved(id, it); rename = false }, onCancel = { rename = false })
    if (delete) DeleteDialog(meta?.name ?: "", onYes = { delete = false; vm.deleteSaved(id) }, onNo = { delete = false })
}

// ---------------------------------------------------------------- Mappa

private enum class MapMode { VIEW, MARK, PLAN }

@Composable
private fun ColumnScope.MapSection(
    vm: MeasureViewModel, s: SavedSurvey, savedPlan: Pair<Bitmap, PlanInfo>?, source: HeatSource, onSource: (HeatSource) -> Unit,
    hasRooms: Boolean = false, roomsVisible: Boolean = true, onRooms: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val aps = remember(s) { WifiAnalysis.aps(s) }
    var showHeat by rememberSaveable { mutableStateOf(true) }
    var showAps by rememberSaveable { mutableStateOf(true) }
    var pick by remember { mutableStateOf(false) }
    var mode by remember(s.meta.id) { mutableStateOf(MapMode.VIEW) }
    // pianta in allineamento: immagine e posizione modificate dal vivo, salvate con "Fine"
    var editPlan by remember(s.meta.id) { mutableStateOf<Pair<Bitmap, PlanInfo>?>(null) }
    var pendingMark by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var planError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val bmp = withContext(Dispatchers.IO) { runCatching { PlanImport.load(ctx, uri) }.getOrNull() }
            if (bmp == null) { planError = "Non riesco ad aprire il file: usa un'immagine (JPG, PNG) o un PDF."; return@launch }
            planError = null
            editPlan = bmp to PlanImport.initialPlacement(s, bmp)
            mode = MapMode.PLAN
        }
    }

    val plan = if (mode == MapMode.PLAN) null else savedPlan     // in allineamento la pianta si disegna sopra, a parte
    val pins = if (showAps) WifiAnalysis.pins(s, source) else emptyList()
    val image by produceState<MapRender?>(null, s, source, showHeat, plan, showAps, mode) {
        value = withContext(Dispatchers.Default) {
            val heat = if (showHeat) NativeCore.heatmap(heatPoints(s, source)) else null
            val dots = sourceValues(s, source).map { (x, y, v) -> Triple(x, y, source.scale.toPseudo(v)) }
            ReportRenderer.map(s, heat, 1440, legend = false, scale = source.scale, plan = plan, pins = pins, dots = dots)
        }
    }
    val sources = remember(s) {
        buildList {
            add(HeatSource.Connected to "Rete connessa: segnale")
            if (s.link.any { it.speedMbps > 0 }) add(HeatSource.LinkRate to "Rete connessa: velocità di collegamento")
            if (s.latency.any { it.gatewayMs != null }) add(HeatSource.LatencyGateway to "Latenza verso il router")
            if (s.latency.any { it.internetMs != null }) add(HeatSource.LatencyInternet to "Latenza verso internet")
            if (s.speed.isNotEmpty()) add(HeatSource.Download to "Velocità di download (${s.speed.size} prove)")
        }
    }

    if (mode == MapMode.VIEW) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            NeuChip(selected = showHeat, onClick = { showHeat = !showHeat }, label = { Text("Calore") })
            NeuChip(selected = showAps, onClick = { showAps = !showAps }, label = { Text("AP") })
            if (hasRooms) NeuChip(selected = roomsVisible, onClick = onRooms, label = { Text("Ambienti") })
            Box(Modifier.weight(1f)) {
                NeuButton(onClick = { pick = true }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text(Exporter.sourceLabel(s, source), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Icon(Ico.Down, null, Modifier.size(16.dp))
                }
                DropdownMenu(expanded = pick, onDismissRequest = { pick = false }) {
                    for ((src, label) in sources) DropdownMenuItem(text = { Text(label) }, onClick = { onSource(src); pick = false })
                    HorizontalDivider()
                    for (a in aps) DropdownMenuItem(
                        text = { Text("${a.ssid} · ${a.band} ch ${a.channel} · max ${a.rssiMax}", fontSize = 13.sp) },
                        onClick = { onSource(HeatSource.Ap(a.bssid, "${a.ssid} (${a.bssid.takeLast(5)}, ch ${a.channel})")); pick = false },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NeuButton(onClick = { mode = MapMode.MARK }, modifier = Modifier.weight(1f)) {
                Icon(Ico.Pin, null, Modifier.size(18.dp), tint = Neu.Accent); Text("Segna AP", fontSize = 13.sp, maxLines = 1)
            }
            NeuButton(modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = {
                if (savedPlan != null) { editPlan = savedPlan; mode = MapMode.PLAN }
                else picker.launch(arrayOf("image/*", "application/pdf"))
            }) {
                Icon(Ico.Layers, null, Modifier.size(18.dp), tint = Neu.Accent)
                Text(if (savedPlan != null) "Allinea pianta" else "Aggiungi pianta", fontSize = 13.sp, maxLines = 1)
            }
        }
    } else if (mode == MapMode.MARK) {
        Note("Tocca sulla mappa il punto dove si trova l'AP, poi scegli quale. Gli AP segnati restano nel rilievo e finiscono in PDF e JPG.")
    } else {
        Note("Sposta la pianta con un dito, ingrandisci e ruota con due dita finché muri e percorso coincidono.")
    }
    planError?.let { Text(it, color = Neu.Bad, fontSize = 12.sp) }

    // ---- mappa
    var zoom by remember(s.meta.id) { mutableFloatStateOf(1f) }
    var pan by remember(s.meta.id) { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val r = image
    // trasformazioni: schermo ↔ contenuto (zoom/spostamento) ↔ pixel della mappa ↔ metri
    fun fit(): Pair<Float, Offset>? {
        val b = r?.bitmap ?: return null
        if (box.width == 0) return null
        val f = minOf(box.width.toFloat() / b.width, box.height.toFloat() / b.height)
        return f to Offset((box.width - b.width * f) / 2, (box.height - b.height * f) / 2)
    }
    fun screenToMeters(sp: Offset): Offset? {
        val (f, d) = fit() ?: return null
        val c = Offset(box.width / 2f, box.height / 2f)
        val q = c + (sp - c - pan) / zoom
        val m = r!!.toMeters((q.x - d.x) / f, (q.y - d.y) / f)
        return Offset(m.x, m.y)
    }
    Box(
        Modifier.weight(1f).fillMaxWidth().neuInset(Neu.Btn).clip(Neu.Btn).background(Color(ReportRenderer.BG)).clipToBounds()
            .onSizeChanged { box = it }
            .pointerInput(s, mode) {
                when (mode) {
                    MapMode.VIEW -> detectTransformGestures { _, p, z, _ ->
                        zoom = (zoom * z).coerceIn(1f, 6f); pan = if (zoom == 1f) Offset.Zero else pan + p
                    }
                    MapMode.MARK -> detectTapGestures { o -> screenToMeters(o)?.let { pendingMark = it.x to it.y } }
                    MapMode.PLAN -> detectTransformGestures { centroid, p, z, rotDeg ->
                        val ep = editPlan ?: return@detectTransformGestures
                        val (f, _) = fit() ?: return@detectTransformGestures
                        val cm = screenToMeters(centroid) ?: return@detectTransformGestures
                        val pm = p / (zoom * f * r!!.k)
                        val dr = Math.toRadians(rotDeg.toDouble()).toFloat()
                        val cs = kotlin.math.cos(dr); val sn = kotlin.math.sin(dr)
                        val dx = (ep.second.x - cm.x) * z; val dy = (ep.second.y - cm.y) * z
                        editPlan = ep.first to ep.second.copy(
                            x = cm.x + dx * cs - dy * sn + pm.x, y = cm.y + dx * sn + dy * cs + pm.y,
                            s = ep.second.s * z, r = ep.second.r + dr,
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (r == null) Text("Disegno la mappa…", color = Neu.Muted)
        else Box(Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }) {
            Image(r.bitmap.asImageBitmap(), contentDescription = "Mappa del rilievo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            val ep = editPlan
            if (mode == MapMode.PLAN && ep != null) {
                val img = remember(ep.first) { ep.first.asImageBitmap() }
                Canvas(Modifier.fillMaxSize()) {
                    val (f, d) = fit() ?: return@Canvas
                    val o = r.toPx(ep.second.x, ep.second.y)
                    withTransform({
                        translate(d.x + o.x * f, d.y + o.y * f)
                        rotate(Math.toDegrees(ep.second.r.toDouble()).toFloat(), pivot = Offset.Zero)
                        scale(ep.second.s * r.k * f, ep.second.s * r.k * f, pivot = Offset.Zero)
                    }) { drawImage(img, alpha = ep.second.alpha) }
                }
            }
        }
    }

    // ---- comandi delle modalità
    when (mode) {
        MapMode.MARK -> {
            if (s.marks.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (mk in s.marks) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(mk.ssid.ifBlank { mk.bssid }, color = Neu.Accent, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.setMarks(s.meta.id, s.marks - mk) }) { Text("Rimuovi", color = Neu.Bad, fontSize = 12.sp) }
                }
            }
            LiquidButton(onClick = { mode = MapMode.VIEW }, modifier = Modifier.fillMaxWidth()) { Text("Fine") }
        }
        MapMode.PLAN -> {
            val ep = editPlan
            if (ep != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Trasparenza", color = Neu.Muted, fontSize = 12.sp)
                Slider(ep.second.alpha, { editPlan = ep.first to ep.second.copy(alpha = it) }, valueRange = 0.15f..1f, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NeuButton(onClick = { editPlan = null; mode = MapMode.VIEW }) { Text("Annulla") }
                if (savedPlan != null) NeuButton(onClick = { vm.setPlan(s.meta.id, null, null); editPlan = null; mode = MapMode.VIEW }) {
                    Text("Rimuovi", color = Neu.Bad)
                }
                LiquidButton(onClick = {
                    editPlan?.let { (b, p) -> vm.setPlan(s.meta.id, if (b === savedPlan?.first) null else b, p.copy(file = "${s.meta.id}_pianta.png")) }
                    editPlan = null; mode = MapMode.VIEW
                }, modifier = Modifier.weight(1f)) { Text("Fine") }
            }
        }
        MapMode.VIEW -> {
            if (showHeat) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val labels = source.scale.labels()
                    Text(labels.first(), color = Neu.Muted, fontSize = 11.sp)
                    Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(
                        androidx.compose.ui.graphics.Brush.horizontalGradient(HEAT_COLORS.map { Color(it) })))
                    Text("${labels.last()} ${source.scale.unit}", color = Neu.Muted, fontSize = 11.sp)
                }
            }
            val values = sourceValues(s, source).map { it.third }
            if (source.scale == HeatScale.SIGNAL) QualityBar(WifiAnalysis.quality(values.map { it.toInt() }))
            else WifiAnalysis.stat(values)?.let {
                Text("min %.0f · mediana %.0f · max %.0f %s · %d misure".format(it.min, it.median, it.max, source.scale.unit, it.n), color = Neu.Muted, fontSize = 12.sp)
            } ?: Text("Nessuna misura per questa sorgente.", color = Neu.Muted, fontSize = 12.sp)
        }
    }
    Spacer(Modifier.height(4.dp))

    pendingMark?.let { (x, y) ->
        AlertDialog(
            onDismissRequest = { pendingMark = null },
            title = { Text("Quale AP è qui?") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(aps, key = { it.bssid }) { a ->
                        Text("${if (a.connected) "● " else ""}${a.ssid} · ${a.band} ch ${a.channel} · max ${a.rssiMax}",
                            color = Neu.Ink, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth().clickable {
                                vm.setMarks(s.meta.id, s.marks + PosMark(System.currentTimeMillis(), x, y, a.bssid, a.ssid)); pendingMark = null
                            }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onClick = { pendingMark = null }) { Text("Annulla") } },
        )
    }
}

@Composable
private fun QualityBar(q: Quality) {
    if (q.total == 0) { Text("Nessuna misura per questa sorgente.", color = Neu.Muted, fontSize = 12.sp); return }
    val cols = listOf(Neu.Accent, Neu.Ok, Color(0xFF8A5A06), Neu.Bad)
    val vals = listOf(q.excellent, q.good, q.fair, q.poor)
    Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))) {
        vals.forEachIndexed { i, v -> if (v > 0f) Box(Modifier.weight(v).fillMaxHeight().background(cols[i])) }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WifiAnalysis.QUALITY_LABELS.forEachIndexed { i, l ->
            Text("$l: ${(vals[i] * 100).toInt()}%", color = cols[i], fontSize = 11.sp)
        }
    }
}

// ---------------------------------------------------------------- Reti

@Composable
private fun ColumnScope.NetworksSection(s: SavedSurvey) {
    val aps = remember(s) { WifiAnalysis.aps(s) }
    val links = remember(s) { WifiAnalysis.links(s) }
    var kind by rememberSaveable { mutableIntStateOf(1) }
    var band by rememberSaveable { mutableStateOf("Tutte") }
    var bySsid by rememberSaveable { mutableStateOf(true) }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        NeuChip(selected = kind == 0, onClick = { kind = 0 }, label = { Text("Rete connessa (${links.size})") })
        NeuChip(selected = kind == 1, onClick = { kind = 1 }, label = { Text("Scansione ambiente (${aps.size})") })
        if (s.rtt.isNotEmpty()) NeuChip(selected = kind == 2, onClick = { kind = 2 }, label = { Text("RTT") })
    }
    LazyColumn(Modifier.weight(1f).wideList(), contentPadding = LIST_PAD, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (kind) {
            0 -> {
                item {
                    Note("Misura continua della rete a cui era connesso il telefono: il segnale si aggiorna ogni ~2,5 s, " +
                        "per questo è la base della mappa di calore. Passaggi tra AP (roaming): ${WifiAnalysis.roamingCount(s)}.")
                }
                if (links.isEmpty()) item { Text("Il telefono non era connesso durante il rilievo.", color = Neu.Muted) }
                items(links, key = { it.bssid }) { l ->
                    Box(Modifier.fillMaxWidth().neuRaised(d = 4.dp).padding(14.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(l.ssid, color = Neu.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Mono(l.bssid)
                            Field("Banda / canale", "${l.band} · canale ${l.channel} · ${l.freq} MHz")
                            Field("Segnale min / media / max", "${l.rssiMin} / ${l.rssiAvg} / ${l.rssiMax} dBm", rssiColor(l.rssiAvg))
                            if (l.speedAvg > 0) Field("Velocità collegamento", "${l.speedMin} – ${l.speedMax} Mbps (media ${l.speedAvg})")
                            Field("Misure", "${l.count} in ${durationOf(l.durationMs)}")
                            QualityBar(WifiAnalysis.quality(s.link.filter { it.bssid == l.bssid }.map { it.rssi }))
                        }
                    }
                }
            }
            1 -> {
                item {
                    Note("Scansione completa dei dintorni: tutte le reti visibili, una lettura ogni ~6 s. " +
                        "Larghezza, standard e sicurezza come li annuncia l'AP.")
                }
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (b in listOf("Tutte", "2,4 GHz", "5 GHz", "6 GHz")) {
                            val n = if (b == "Tutte") aps.size else aps.count { it.band == b }
                            if (b == "Tutte" || n > 0) NeuChip(selected = band == b, onClick = { band = b }, label = { Text("$b ($n)") })
                        }
                        NeuChip(selected = bySsid, onClick = { bySsid = !bySsid }, label = { Text("Per rete") })
                    }
                }
                val shown = aps.filter { band == "Tutte" || it.band == band }
                if (bySsid) {
                    val groups = shown.groupBy { it.ssid }.entries.sortedByDescending { e -> e.value.maxOf { it.rssiMax } }
                    for ((ssid, list) in groups) {
                        item(key = "h_$ssid") {
                            Text("$ssid · ${list.size} AP", color = Neu.Accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                modifier = Modifier.padding(top = 6.dp))
                        }
                        items(list, key = { it.bssid }) { ApCard(it) }
                    }
                } else items(shown, key = { it.bssid }) { ApCard(it) }
            }
            else -> {
                item { Note("Distanze misurate con Wi-Fi RTT dagli AP compatibili.") }
                items(s.rtt.groupBy { it.bssid }.entries.toList(), key = { it.key }) { (b, l) ->
                    Box(Modifier.fillMaxWidth().neuRaised(d = 4.dp).padding(14.dp)) {
                        Column {
                            Mono(b)
                            Field("Distanza", "%.1f – %.1f m".format(l.minOf { it.distanceM }, l.maxOf { it.distanceM }))
                            Field("Misure", "${l.size}")
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun ApCard(a: ApSummary) {
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().neuRaised(d = 4.dp).clip(Neu.Card).clickable { open = !open }.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text((if (a.connected) "● " else "") + a.ssid, color = if (a.connected) Neu.Ok else Neu.Ink,
                    fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${a.band} · ch ${a.channel} · ${a.widthMhz} MHz" + (if (a.standard.isNotEmpty()) " · ${a.standard}" else ""),
                    color = Neu.Muted, fontSize = 12.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${a.rssiMax}", color = rssiColor(a.rssiMax), fontSize = 18.sp, fontFamily = FontFamily.Monospace)
                Text("max dBm", color = Neu.Muted, fontSize = 11.sp)
            }
        }
        // barra del segnale da −90 a −30 dBm
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(8.dp).neuInset(RoundedCornerShape(4.dp), 1.dp)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(((a.rssiMax + 90) / 60f).coerceIn(0.02f, 1f)).background(rssiColor(a.rssiMax), RoundedCornerShape(4.dp)))
        }
        if (open) {
            Mono(a.bssid)
            Field("Sicurezza", a.security.ifEmpty { "–" }, if ("WEP" in a.security || a.security == "Aperta") Neu.Bad else Neu.Ink)
            Field("Frequenza", "${a.freq} MHz" + if (a.centerMhz != a.freq) " (centro ${a.centerMhz} MHz)" else "")
            Field("Segnale min / media / max", "${a.rssiMin} / ${a.rssiAvg} / ${a.rssiMax} dBm")
            Field("Rilevazioni", "${a.count}")
            if (a.connected) Field("Stato", "il telefono era connesso a questo AP", Neu.Ok)
        }
    }
}

// ---------------------------------------------------------------- Canali

@Composable
private fun ColumnScope.ChannelsSection(s: SavedSurvey) {
    val aps = remember(s) { WifiAnalysis.aps(s) }
    val bands = remember(aps) { ReportRenderer.bandsOf(aps) }
    val charts by produceState<List<Pair<String, Bitmap>>>(emptyList(), aps) {
        value = withContext(Dispatchers.Default) { bands.map { it to ReportRenderer.channels(aps, it, 1440) } }
    }
    val advice = remember(aps) { WifiAnalysis.advice(aps).associateBy { it.band } }
    LazyColumn(Modifier.weight(1f).wideList(), contentPadding = LIST_PAD, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (aps.isEmpty()) item { Text("Nessuna scansione nel rilievo.", color = Neu.Muted) }
        items(charts, key = { it.first }) { (band, bmp) ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Image(bmp.asImageBitmap(), contentDescription = "Canali $band", contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)))
                advice[band]?.let { Note(it.text) }
                val byCh = aps.filter { it.band == band }.groupBy { it.channel }.toSortedMap()
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for ((ch, l) in byCh) Box(Modifier.neuInset(RoundedCornerShape(10.dp), 2.dp).padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("ch $ch", color = Neu.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("${l.size} AP", color = Neu.Muted, fontSize = 11.sp)
                            Text("${l.maxOf { it.rssiMax }} dBm", color = rssiColor(l.maxOf { it.rssiMax }), fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

// ---------------------------------------------------------------- piccoli pezzi

private val LIST_PAD = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp)

/** Allarga la lista fino ai bordi dello schermo: il margine lo mette [LIST_PAD], così le ombre non si tagliano. */
private fun Modifier.wideList() = layout { m, c ->
    val e = 16.dp.roundToPx()
    val p = m.measure(c.copy(minWidth = c.maxWidth + 2 * e, maxWidth = c.maxWidth + 2 * e))
    layout(c.maxWidth, p.height) { p.place(-e, 0) }
}

@Composable private fun Note(t: String) =
    Text(t, color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.fillMaxWidth().neuInset(RoundedCornerShape(12.dp), 2.dp).padding(12.dp))

@Composable private fun Mono(t: String) = Text(t, color = Neu.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)

@Composable private fun Field(label: String, value: String, color: Color = Neu.Ink) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Neu.Muted, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 12.5.sp)
    }
}

private fun dateOf(t: Long) = SimpleDateFormat("d MMM yy, HH:mm", Locale.ITALIAN).format(Date(t))
private fun durationOf(ms: Long) = "${ms / 60000} min ${ms / 1000 % 60} s"

