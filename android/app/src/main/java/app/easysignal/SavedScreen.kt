package app.easysignal

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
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

private val VNavy = Color(0xFF0B1726)
private val VSurface = Color(0xFF12233A)
private val VInk = Color(0xFFE8EEF5)
private val VMuted = Color(0xFF8FA3B8)
private val VAccent = Color(0xFF34D399)
private val VCyan = Color(0xFF22D3EE)
private val VRed = Color(0xFFEF4444)

/** Scheda "Salvati": elenco dei rilievi oppure il dettaglio di uno. */
@Composable
fun SavedScreen(vm: MeasureViewModel) {
    val openId by vm.openSaved.collectAsStateWithLifecycle()
    val list by vm.saved.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshSaved() }
    val id = openId
    if (id == null) SavedList(list, onOpen = { vm.openSaved.value = it }, vm = vm)
    else SavedDetail(vm, id, onBack = { vm.openSaved.value = null })
}

@Composable
private fun SavedList(list: List<SavedMeta>, onOpen: (String) -> Unit, vm: MeasureViewModel) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Rilievi salvati", color = VInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
        if (list.isEmpty()) item {
            Text("Nessun rilievo ancora. Avvia un rilievo nella scheda Rilievo: quando premi Ferma viene salvato qui.",
                color = VMuted, fontSize = 14.sp)
        }
        items(list, key = { it.id }) { m ->
            var menu by remember { mutableStateOf(false) }
            var rename by remember { mutableStateOf(false) }
            var delete by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(VSurface).clickable { onOpen(m.id) }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(m.name, color = VInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(dateOf(m.startedAt) + " · " + durationOf(m.durationMs) + " · %.1f m".format(m.distanceM), color = VMuted, fontSize = 12.5.sp)
                    Text("${m.apCount} AP · ${m.linkCount} misure" + (m.avgRssi?.let { " · media $it dBm" } ?: ""),
                        color = m.avgRssi?.let { rssiColor(it) } ?: VMuted, fontSize = 12.5.sp)
                }
                Box {
                    TextButton(onClick = { menu = true }) { Text("⋮", color = VMuted, fontSize = 20.sp) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; rename = true })
                        DropdownMenuItem(text = { Text("Elimina", color = VRed) }, onClick = { menu = false; delete = true })
                    }
                }
            }
            if (rename) RenameDialog(m.name, onDone = { vm.renameSaved(m.id, it); rename = false }, onCancel = { rename = false })
            if (delete) DeleteDialog(m.name, onYes = { vm.deleteSaved(m.id); delete = false }, onNo = { delete = false })
        }
        item { Spacer(Modifier.height(16.dp)) }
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
        confirmButton = { TextButton(onClick = onYes) { Text("Elimina", color = VRed) } },
        dismissButton = { TextButton(onClick = onNo) { Text("Annulla") } },
    )
}

@Composable
private fun SavedDetail(vm: MeasureViewModel, id: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by vm.saved.collectAsStateWithLifecycle()
    val meta = list.firstOrNull { it.id == id }
    val survey by produceState<SavedSurvey?>(null, id) { value = withContext(Dispatchers.IO) { vm.store.load(id) } }
    var section by rememberSaveable(id) { mutableIntStateOf(0) }
    val wanted by vm.openSection.collectAsStateWithLifecycle()
    LaunchedEffect(wanted) { wanted?.let { section = it; vm.openSection.value = null } }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var source by remember(id) { mutableStateOf<HeatSource>(HeatSource.Connected) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", color = VInk, fontSize = 20.sp) }
            Text(meta?.name ?: "…", color = VInk, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = { rename = true }) { Text("Rinomina") }
            TextButton(onClick = { delete = true }) { Text("Elimina", color = VRed) }
        }
        val s = survey
        if (s == null) { Text("Caricamento…", color = VMuted); return@Column }
        val shown = meta?.let { s.copy(meta = it) } ?: s
        Text(Exporter.subtitle(shown), color = VMuted, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 8.dp))

        // esportazione
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Esporta", color = VMuted, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
            for (kind in listOf("CSV", "PDF", "JPG")) OutlinedButton(enabled = busy == null, onClick = {
                busy = kind; error = null
                scope.launch {
                    val f: File? = withContext(Dispatchers.Default) {
                        runCatching {
                            when (kind) { "CSV" -> vm.exporter.csv(shown); "PDF" -> vm.exporter.pdf(shown); else -> vm.exporter.jpg(shown, source) }
                        }.onFailure { error = "Esportazione non riuscita: ${it.message}" }.getOrNull()
                    }
                    busy = null
                    f?.let { ctx.startActivity(vm.exporter.shareIntent(it)) }
                }
            }) { Text(if (busy == kind) "…" else kind) }
        }
        error?.let { Text(it, color = VRed, fontSize = 12.sp) }

        TabRow(selectedTabIndex = section, containerColor = VNavy, contentColor = VAccent) {
            Tab(selected = section == 0, onClick = { section = 0 }, text = { Text("Mappa") })
            Tab(selected = section == 1, onClick = { section = 1 }, text = { Text("Reti Wi-Fi") })
            Tab(selected = section == 2, onClick = { section = 2 }, text = { Text("Canali") })
        }
        when (section) {
            0 -> MapSection(shown, source, onSource = { source = it })
            1 -> NetworksSection(shown)
            else -> ChannelsSection(shown)
        }
    }
    if (rename) RenameDialog(meta?.name ?: "", onDone = { vm.renameSaved(id, it); rename = false }, onCancel = { rename = false })
    if (delete) DeleteDialog(meta?.name ?: "", onYes = { delete = false; vm.deleteSaved(id) }, onNo = { delete = false })
}

// ---------------------------------------------------------------- Mappa

@Composable
private fun ColumnScope.MapSection(s: SavedSurvey, source: HeatSource, onSource: (HeatSource) -> Unit) {
    val aps = remember(s) { WifiAnalysis.aps(s) }
    var showHeat by rememberSaveable { mutableStateOf(true) }
    var pick by remember { mutableStateOf(false) }
    val image by produceState<Pair<Bitmap, Float>?>(null, s, source, showHeat) {
        value = withContext(Dispatchers.Default) {
            val pts = heatPoints(s, source)
            val heat = if (showHeat) NativeCore.heatmap(pts) else null
            val cov = heat?.let { g -> g.values.count { !it.isNaN() }.toFloat() / g.values.size.coerceAtLeast(1) } ?: 0f
            ReportRenderer.map(s, heat, 1440, legend = false) to cov
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = !showHeat, onClick = { showHeat = false }, label = { Text("Percorso") })
        FilterChip(selected = showHeat, onClick = { showHeat = true }, label = { Text("Calore") })
        Box(Modifier.weight(1f)) {
            OutlinedButton(onClick = { pick = true }, modifier = Modifier.fillMaxWidth()) {
                Text(Exporter.sourceLabel(s, source), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
            }
            DropdownMenu(expanded = pick, onDismissRequest = { pick = false }) {
                DropdownMenuItem(text = { Text("Rete connessa (misura continua)") }, onClick = { onSource(HeatSource.Connected); pick = false })
                for (a in aps) DropdownMenuItem(
                    text = { Text("${a.ssid} · ${a.band} ch ${a.channel} · max ${a.rssiMax}", fontSize = 13.sp) },
                    onClick = { onSource(HeatSource.Ap(a.bssid, "${a.ssid} (${a.bssid.takeLast(5)}, ch ${a.channel})")); pick = false },
                )
            }
        }
    }
    // mappa zoomabile
    var zoom by remember(s) { mutableFloatStateOf(1f) }
    var pan by remember(s) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Box(
        Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(VNavy).clipToBounds()
            .pointerInput(s) {
                detectTransformGestures { _, p, z, _ -> zoom = (zoom * z).coerceIn(1f, 6f); pan = if (zoom == 1f) androidx.compose.ui.geometry.Offset.Zero else pan + p }
            },
        contentAlignment = Alignment.Center,
    ) {
        val img = image
        if (img == null) Text("Disegno la mappa…", color = VMuted)
        else Image(
            img.first.asImageBitmap(), contentDescription = "Mappa del rilievo", contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
        )
    }
    if (showHeat) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("−90", color = VMuted, fontSize = 11.sp)
            Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(HEAT_COLORS.map { Color(it) })))
            Text("−30 dBm", color = VMuted, fontSize = 11.sp)
            image?.let { Text("misurato ${(it.second * 100).toInt()}%", color = VMuted, fontSize = 11.sp) }
        }
    }
    val values = heatPoints(s, source).map { it.third.toInt() }
    QualityBar(WifiAnalysis.quality(values))
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun QualityBar(q: Quality) {
    if (q.total == 0) { Text("Nessuna misura per questa sorgente.", color = VMuted, fontSize = 12.sp); return }
    val cols = listOf(Color(0xFF22D3EE), Color(0xFF34D399), Color(0xFFFACC15), Color(0xFFEF4444))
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
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = kind == 0, onClick = { kind = 0 }, label = { Text("Rete connessa (${links.size})") })
        FilterChip(selected = kind == 1, onClick = { kind = 1 }, label = { Text("Scansione ambiente (${aps.size})") })
        if (s.rtt.isNotEmpty()) FilterChip(selected = kind == 2, onClick = { kind = 2 }, label = { Text("RTT") })
    }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (kind) {
            0 -> {
                item {
                    Note("Misura continua della rete a cui era connesso il telefono: il segnale si aggiorna ogni ~2,5 s, " +
                        "per questo è la base della mappa di calore. Passaggi tra AP (roaming): ${WifiAnalysis.roamingCount(s)}.")
                }
                if (links.isEmpty()) item { Text("Il telefono non era connesso durante il rilievo.", color = VMuted) }
                items(links, key = { it.bssid }) { l ->
                    Box(Modifier.fillMaxWidth().background(VSurface, RoundedCornerShape(14.dp)).padding(12.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(l.ssid, color = VInk, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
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
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (b in listOf("Tutte", "2,4 GHz", "5 GHz", "6 GHz")) {
                            val n = if (b == "Tutte") aps.size else aps.count { it.band == b }
                            if (b == "Tutte" || n > 0) FilterChip(selected = band == b, onClick = { band = b }, label = { Text("$b ($n)") })
                        }
                        FilterChip(selected = bySsid, onClick = { bySsid = !bySsid }, label = { Text("Per rete") })
                    }
                }
                val shown = aps.filter { band == "Tutte" || it.band == band }
                if (bySsid) {
                    val groups = shown.groupBy { it.ssid }.entries.sortedByDescending { e -> e.value.maxOf { it.rssiMax } }
                    for ((ssid, list) in groups) {
                        item(key = "h_$ssid") {
                            Text("$ssid · ${list.size} AP", color = VCyan, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                modifier = Modifier.padding(top = 6.dp))
                        }
                        items(list, key = { it.bssid }) { ApCard(it) }
                    }
                } else items(shown, key = { it.bssid }) { ApCard(it) }
            }
            else -> {
                item { Note("Distanze misurate con Wi-Fi RTT dagli AP compatibili.") }
                items(s.rtt.groupBy { it.bssid }.entries.toList(), key = { it.key }) { (b, l) ->
                    Box(Modifier.fillMaxWidth().background(VSurface, RoundedCornerShape(14.dp)).padding(12.dp)) {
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
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(VSurface).clickable { open = !open }.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text((if (a.connected) "● " else "") + a.ssid, color = if (a.connected) VAccent else VInk,
                    fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${a.band} · ch ${a.channel} · ${a.widthMhz} MHz" + (if (a.standard.isNotEmpty()) " · ${a.standard}" else ""),
                    color = VMuted, fontSize = 12.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${a.rssiMax}", color = rssiColor(a.rssiMax), fontSize = 18.sp, fontFamily = FontFamily.Monospace)
                Text("max dBm", color = VMuted, fontSize = 10.sp)
            }
        }
        if (open) {
            Mono(a.bssid)
            Field("Sicurezza", a.security.ifEmpty { "–" }, if ("WEP" in a.security || a.security == "Aperta") VRed else VInk)
            Field("Frequenza", "${a.freq} MHz" + if (a.centerMhz != a.freq) " (centro ${a.centerMhz} MHz)" else "")
            Field("Segnale min / media / max", "${a.rssiMin} / ${a.rssiAvg} / ${a.rssiMax} dBm")
            Field("Rilevazioni", "${a.count}")
            if (a.connected) Field("Stato", "il telefono era connesso a questo AP", VAccent)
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
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (aps.isEmpty()) item { Text("Nessuna scansione nel rilievo.", color = VMuted) }
        items(charts, key = { it.first }) { (band, bmp) ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Image(bmp.asImageBitmap(), contentDescription = "Canali $band", contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)))
                advice[band]?.let { Note(it.text) }
                val byCh = aps.filter { it.band == band }.groupBy { it.channel }.toSortedMap()
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((ch, l) in byCh) Box(Modifier.background(VSurface, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("ch $ch", color = VInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("${l.size} AP", color = VMuted, fontSize = 11.sp)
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

@Composable private fun Note(t: String) =
    Text(t, color = VMuted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().background(Color(0xFF0F1E33), RoundedCornerShape(10.dp)).padding(10.dp))

@Composable private fun Mono(t: String) = Text(t, color = VMuted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)

@Composable private fun Field(label: String, value: String, color: Color = VInk) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = VMuted, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 12.5.sp)
    }
}

private fun dateOf(t: Long) = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.ITALIAN).format(Date(t))
private fun durationOf(ms: Long) = "${ms / 60000} min ${ms / 1000 % 60} s"

