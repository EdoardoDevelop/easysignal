package app.easysignal

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

/** Colore del segnale per i testi: tinte scure, leggibili sul fondo chiaro (le mappe usano [heatColor]). */
fun rssiColor(rssi: Int): Color = when {
    rssi >= -60 -> Neu.Ok
    rssi >= -70 -> Color(0xFF8A5A06)
    rssi >= -80 -> Color(0xFFC2410C)
    else -> Neu.Bad
}

class MainActivity : ComponentActivity() {
    private val vm: MeasureViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // misura a schermo acceso
        // controllo all'avvio: il nucleo Rust è caricato e risponde
        runCatching { NativeCore.heatmap(listOf(Triple(0f, 0f, -40f), Triple(2f, 0f, -60f))) }
            .onSuccess { g -> android.util.Log.i("EasySignal", "nucleo Rust ok: griglia ${g?.cols}x${g?.rows}") }
            .onFailure { e -> android.util.Log.e("EasySignal", "nucleo Rust non disponibile", e) }
        setContent {
            MaterialTheme(colorScheme = Neu.Scheme) {
                Surface(Modifier.fillMaxSize(), color = Neu.Surface) { AppRoot(vm) }
            }
        }
        debugIntent(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        debugIntent(intent)
    }

    /**
     * Solo nella versione di debug: comandi da adb per provare l'archivio senza toccare lo schermo.
     *   adb shell am start -n app.easysignal/.MainActivity --es apri <id>|ultimo --ei sezione 0|1|2 --es esporta csv|pdf|jpg
     *   … --es rilievo avvia|ap|velocita|ferma   oppure   --es rilievo riprendi --es id <id>
     *   … --ei scheda 0|1|2|3                  (Misura, Rilievo, Salvati, finestra "Nuovo rilievo")
     *   … --es pianta_prova <id>                 (pianta disegnata, per provare allineamento ed esportazione)
     * I file esportati restano in cache/export (nessuna condivisione).
     */
    private fun debugIntent(i: android.content.Intent?) {
        if (i == null || applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        // rilievo: avvia / AP qui / velocità / ferma / riprendi
        when (i.getStringExtra("rilievo")) {
            "avvia" -> vm.startSurvey(i.getStringExtra("nome") ?: "Prova debug", latency = true)
            "ap" -> vm.monitor.state.value.link?.let { vm.markApHere(it.bssid, it.ssid) }
            "velocita" -> vm.speedTester.download()
            "ferma" -> if (vm.survey.active) vm.toggleSurvey()
            "riprendi" -> i.getStringExtra("id")?.let { vm.resumeSurvey(it) }
        }
        // pianta di prova (stanze disegnate) sul rilievo indicato
        i.getStringExtra("pianta_prova")?.let { id ->
            Thread {
                runCatching {
                    val s = vm.store.load(id) ?: error("rilievo $id non trovato")
                    val b = android.graphics.Bitmap.createBitmap(1000, 1400, android.graphics.Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(b); c.drawColor(android.graphics.Color.WHITE)
                    val pen = android.graphics.Paint().apply { color = android.graphics.Color.DKGRAY; strokeWidth = 14f; style = android.graphics.Paint.Style.STROKE }
                    c.drawRect(20f, 20f, 980f, 1380f, pen); c.drawLine(20f, 600f, 600f, 600f, pen); c.drawLine(600f, 20f, 600f, 1000f, pen)
                    c.drawLine(20f, 1000f, 980f, 1000f, pen)
                    vm.setPlan(id, b, PlanImport.initialPlacement(s, b).copy(file = "${id}_pianta.png"))
                    android.util.Log.i("EasySignal", "pianta di prova impostata su $id")
                }.onFailure { android.util.Log.e("EasySignal", "pianta di prova non riuscita", it) }
            }.start()
        }
        if (i.hasExtra("scheda")) vm.wantedTab.value = i.getIntExtra("scheda", 1)
        i.getStringExtra("apri")?.let { if (it == "ultimo") vm.store.list().firstOrNull()?.id else it }?.let { id ->
            vm.openSaved.value = id
            if (i.hasExtra("sezione")) vm.openSection.value = i.getIntExtra("sezione", 0)
            i.getStringExtra("esporta")?.let { kind ->
                Thread {
                    runCatching {
                        val s = vm.store.load(id) ?: error("rilievo $id non trovato")
                        val plan = s.meta.plan?.let { p -> vm.store.loadPlanBitmap(id)?.let { it to p } }
                        val f = when (kind) { "csv" -> vm.exporter.csv(s); "pdf" -> vm.exporter.pdf(s, plan); else -> vm.exporter.jpg(s, HeatSource.Connected, plan) }
                        android.util.Log.i("EasySignal", "esportato ${f.absolutePath} (${f.length()} byte)")
                    }.onFailure { android.util.Log.e("EasySignal", "esportazione $kind non riuscita", it) }
                }.start()
            }
        }
    }
}

@Composable
fun AppRoot(vm: MeasureViewModel) {
    val ctx = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPermission = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val wifiPerms = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES) // serve per RTT
    }.toTypedArray()
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && hasPermission &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED
        ) permLauncher.launch(wifiPerms)
    }

    // avvia la misura quando l'app è in primo piano e il permesso c'è
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, hasPermission) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> { vm.monitor.refreshEnvironment(); if (hasPermission) vm.monitor.start() }
                Lifecycle.Event.ON_STOP -> vm.monitor.stop()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        if (hasPermission && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) vm.monitor.start()
        onDispose { lifecycle.removeObserver(obs) }
    }

    var tab by rememberSaveable { mutableIntStateOf(1) }
    var askNew by remember { mutableStateOf(false) }      // "+" in Salvati: apre "Nuovo rilievo" nella scheda Rilievo
    val openSaved by vm.openSaved.collectAsStateWithLifecycle()
    LaunchedEffect(openSaved) { if (openSaved != null) tab = 2 }
    val resumeTick by vm.resumeTick.collectAsStateWithLifecycle()
    LaunchedEffect(resumeTick) { if (resumeTick > 0) tab = 1 }
    val wantedTab by vm.wantedTab.collectAsStateWithLifecycle()
    LaunchedEffect(wantedTab) { wantedTab?.let { if (it == 3) { tab = 1; askNew = true } else tab = it; vm.wantedTab.value = null } }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 2) SavedScreen(vm, onNew = { askNew = true; tab = 1 })
            else if (!hasPermission) {
                Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Icon(Ico.Wifi, null, Modifier.size(40.dp), tint = Neu.Accent)
                    Text("Serve il permesso posizione per leggere il Wi-Fi.", color = Neu.Ink, fontSize = 16.sp)
                    LiquidButton(onClick = { permLauncher.launch(wifiPerms) }) { Text("Concedi") }
                }
            } else if (tab == 0) MeasureScreen(vm, hasPermission) {
                permLauncher.launch(wifiPerms)
            } else SurveyScreen(vm, askNew) { askNew = false }
        }
        NeuTabs(listOf("Misura", "Rilievo", "Salvati"), tab, { tab = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
            icons = listOf(Ico.Gauge, Ico.Route, Ico.Folder), raised = true)
    }
}

@Composable
fun MeasureScreen(vm: MeasureViewModel, hasPermission: Boolean, requestPermission: () -> Unit) {
    val ctx = LocalContext.current
    val state by vm.monitor.state.collectAsStateWithLifecycle()
    val rec by vm.rec.collectAsStateWithLifecycle()
    var allAps by rememberSaveable { mutableStateOf(false) }

    // orologio per "x s fa" e durata registrazione
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }

    // margini nel contenuto e non attorno alla lista: altrimenti le ombre vengono tagliate
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Misura", color = Neu.Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                state.link?.let { l ->
                    Row(Modifier.widthIn(max = 230.dp).neuRaised(CircleShape, 3.dp).padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(8.dp).background(rssiColor(l.rssi), CircleShape))
                        Text("${l.ssid} · ${bandOf(l.frequencyMhz)}", color = Neu.Ink, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        item { SignalDial(state.link) }
        if (state.link != null) item {
            NeuCard(gap = 10.dp) {
                val recent = state.linkHistory.map { it.rssi }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ultimi 60 secondi", color = Neu.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (recent.isNotEmpty()) MonoText("min ${recent.min()} · max ${recent.max()}")
                }
                Box(Modifier.fillMaxWidth().neuInset(RoundedCornerShape(10.dp), 2.dp).padding(8.dp)) { Sparkline(state.linkHistory) }
                Row {
                    MonoText("−60 s", modifier = Modifier.weight(1f))
                    MonoText("%.1f letture/s".format(state.linkReadsPerSec), modifier = Modifier.weight(1f))
                    MonoText("ora", Neu.Accent)
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Reti vicine (${state.aps.size})")
                NeuCard(gap = 0.dp) {
                    if (state.aps.isEmpty()) Text("Nessun risultato ancora.", color = Neu.Muted, fontSize = 13.sp)
                    val shown = if (allAps) state.aps else state.aps.take(5)
                    shown.forEachIndexed { i, ap ->
                        if (i > 0) HorizontalDivider(color = Neu.Outline.copy(alpha = .5f))
                        ApRow(ap, connected = ap.bssid == state.link?.bssid, rtt = state.rtt[ap.bssid])
                    }
                    if (state.aps.size > 5) TextButton(onClick = { allAps = !allAps }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(if (allAps) "Mostra meno" else "Mostra tutte")
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Stato del telefono")
                NeuCard {
                    Check(hasPermission, "Permesso posizione", "Android lo richiede per leggere le reti Wi-Fi.",
                        action = "Concedi", onAction = requestPermission)
                    Check(state.locationEnabled, "Localizzazione attiva", "Senza, le scansioni restano vuote.", action = "Apri") {
                        ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }
                    val t = state.throttleEnabled
                    Check(
                        ok = t == false,
                        title = when (t) { null -> "Limitazione scansioni: non rilevabile"; true -> "Limitazione scansioni attiva"; false -> "Limitazione scansioni disattivata" },
                        subtitle = if (t == true) "Max 4 scansioni ogni 2 minuti. Opzioni sviluppatore → \"Limitazione scansione Wi-Fi\" → spento."
                                   else "Android lascia fare tutte le scansioni richieste.",
                        warn = t != false,
                        action = if (t == false) null else "Apri",
                    ) { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                    val responders = state.aps.count { it.rttResponder }
                    Check(
                        ok = state.rttSupported && responders > 0,
                        title = "Wi-Fi RTT (distanza dagli AP)",
                        subtitle = when {
                            !state.rttSupported -> "Il telefono non lo supporta o è disattivato."
                            responders == 0 -> "Il telefono lo supporta, ma nessun AP visibile risponde alle misure RTT."
                            else -> "$responders AP compatibili · distanze misurate: ${state.rtt.size}"
                        },
                        warn = true,
                    ) {}
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Scansioni complete")
                NeuCard {
                    Text("Richiedi una scansione ogni", color = Neu.Muted, fontSize = 13.sp)
                    val steps = listOf(2_000L, 5_000L, 10_000L, 30_000L)
                    NeuTabs(steps.map { "${it / 1000} s" }, steps.indexOf(state.scanIntervalMs), { vm.monitor.setScanInterval(steps[it]) })
                    Spacer(Modifier.height(4.dp))
                    val s = state.scan
                    Stat("Richieste", "${s.requested}")
                    Stat("Accettate / rifiutate", "${s.accepted} / ${s.rejected}", if (s.rejected > 0) Neu.Warn else Neu.Ink)
                    Stat("Risultati nuovi / vecchi", "${s.fresh} / ${s.stale}")
                    Stat("Intervallo medio tra risultati nuovi", if (s.avgFreshIntervalMs > 0) "%.1f s".format(s.avgFreshIntervalMs / 1000f) else "—")
                    Stat("Ultimo risultato nuovo", if (s.lastFreshAtMs > 0) "${(now - s.lastFreshAtMs) / 1000} s fa" else "—")
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Registrazione")
                NeuCard {
                    Text("Salva ogni lettura in un file CSV, da esportare e analizzare.", color = Neu.Muted, fontSize = 13.sp)
                    if (rec.hasFile) {
                        Stat("File", rec.fileName ?: "")
                        Stat("Durata", if (rec.recording) "${(now - rec.startedAtMs) / 1000} s" else "ferma")
                        Stat("Letture AP connesso", "${rec.linkRows}")
                        Stat("Scansioni salvate", "${rec.scanRows}")
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NeuButton(onClick = vm::toggleRecording, enabled = hasPermission, modifier = Modifier.weight(1f)) {
                            Text(if (rec.recording) "Ferma" else "Avvia", maxLines = 1)
                        }
                        if (rec.hasFile) NeuButton(onClick = {
                            vm.shareIntent()?.let { ctx.startActivity(Intent.createChooser(it, "Esporta CSV")) }
                        }, modifier = Modifier.weight(1f)) { Icon(Ico.Download, null, Modifier.size(18.dp), tint = Neu.Accent); Text("CSV", maxLines = 1) }
                    }
                }
            }
        }
    }
}

/** Quadrante del segnale: arco da −90 a −30 dBm con i colori della scala. */
@Composable
private fun SignalDial(link: LinkReading?) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(236.dp).neuRaised(CircleShape, 8.dp).padding(16.dp)) {
            Box(Modifier.fillMaxSize().neuInset(CircleShape, 4.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(16.dp)) {
                    val w = 11.dp.toPx(); val from = 140f; val span = 260f
                    val tl = Offset(w / 2, w / 2); val sz = Size(size.width - w, size.height - w)
                    drawArc(Neu.Outline, from, span, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
                    val q = link?.let { ((it.rssi + 90) / 60f).coerceIn(0.01f, 1f) } ?: return@Canvas
                    // a piccoli tratti, ognuno col suo colore della scala
                    val n = (span * q / 4f).toInt().coerceAtLeast(1)
                    for (i in 0..n) {
                        val a = span * q * i / n
                        val c = Color(heatColor(-90f + 60f * a / span))
                        if (i == 0 || i == n) drawArc(c, from + a, 0.1f, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
                        else drawArc(c, from + a - 2.4f, 4.8f, false, tl, sz, style = Stroke(w))
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (link == null) {
                        Icon(Ico.Wifi, null, Modifier.size(34.dp), tint = Neu.Muted)
                        Text("Non connesso", color = Neu.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("Collegati a una rete", color = Neu.Muted, fontSize = 12.sp)
                    } else {
                        Text("${link.rssi}", color = rssiColor(link.rssi), fontSize = 44.sp, fontWeight = FontWeight.Bold)
                        Text("dBm", color = Neu.Muted, fontSize = 13.sp)
                        Spacer(Modifier.height(4.dp))
                        MonoText("${link.linkSpeedMbps} Mbps", Neu.Accent)
                        MonoText("canale ${channelOf(link.frequencyMhz)}")
                    }
                }
            }
        }
    }
}

@Composable
private fun Check(ok: Boolean, title: String, subtitle: String, warn: Boolean = false, action: String? = null, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (ok) Ico.Check else Ico.Alert, if (ok) "A posto" else "Da controllare", Modifier.size(22.dp), tint = if (ok) Neu.Ok else if (warn) Neu.Warn else Neu.Bad)
        Column(Modifier.weight(1f)) {
            Text(title, color = Neu.Ink, fontSize = 14.5.sp)
            Text(subtitle, color = Neu.Muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        if (!ok && action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color = Neu.Ink) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = Neu.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        MonoText(value, color, 13)
    }
}

@Composable
private fun Sparkline(history: List<LinkReading>) {
    Canvas(Modifier.fillMaxWidth().height(68.dp)) {
        val nowMs = System.currentTimeMillis()
        listOf(-50, -70).forEach { lvl ->
            val y = size.height * (1 - (lvl + 90) / 60f)
            drawLine(Neu.Outline, Offset(0f, y), Offset(size.width, y), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
        }
        if (history.size < 2) return@Canvas
        val path = Path()
        var lastX = 0f; var lastY = 0f; var firstX = 0f
        history.forEachIndexed { i, r ->
            val x = (size.width * (1 - (nowMs - r.timeMs) / 60_000f)).coerceAtLeast(0f)
            val y = size.height * (1 - ((r.rssi.coerceIn(-90, -30) + 90) / 60f))
            if (i == 0) { path.moveTo(x, y); firstX = x } else path.lineTo(x, y)
            lastX = x; lastY = y
        }
        val area = Path().apply { addPath(path); lineTo(lastX, size.height); lineTo(firstX, size.height); close() }
        drawPath(area, Brush.verticalGradient(listOf(Neu.Primary.copy(alpha = .35f), Neu.Primary.copy(alpha = 0f))))
        drawPath(path, Neu.Primary, style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(Neu.Accent, 9f, Offset(lastX, lastY))
    }
}

@Composable
private fun ApRow(ap: ApReading, connected: Boolean, rtt: RttReading? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Ico.Wifi, null, Modifier.size(20.dp), tint = rssiColor(ap.rssi))
        Column(Modifier.weight(1f)) {
            Text(ap.ssid + if (connected) " · connesso" else "", color = Neu.Ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            MonoText("${bandOf(ap.frequencyMhz)} · canale ${channelOf(ap.frequencyMhz)} · ${ap.ageMs / 1000} s fa", size = 11)
            MonoText(ap.bssid, size = 11)
        }
        if (rtt != null) MonoText("%.1f m".format(rtt.distanceM), Neu.Accent, 13)
        else if (ap.rttResponder) MonoText("RTT", Neu.Accent, 11)
        MonoText("${ap.rssi} dBm", rssiColor(ap.rssi), 14)
    }
}
