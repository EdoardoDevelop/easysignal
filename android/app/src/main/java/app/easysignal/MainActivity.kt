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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

private val Navy = Color(0xFF0B1726)
private val Surface1 = Color(0xFF12233A)
private val Line = Color(0xFF243B58)
private val Ink = Color(0xFFE8EEF5)
private val Muted = Color(0xFF8FA3B8)
private val Strong = Color(0xFF34D399)
private val Mid = Color(0xFFFACC15)
private val Weak = Color(0xFFFB923C)
private val NoSignal = Color(0xFFEF4444)

fun rssiColor(rssi: Int): Color = when {
    rssi >= -60 -> Strong
    rssi >= -70 -> Mid
    rssi >= -80 -> Weak
    else -> NoSignal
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
            MaterialTheme(colorScheme = darkColorScheme(primary = Strong, background = Navy, surface = Surface1)) {
                Surface(Modifier.fillMaxSize(), color = Navy) { AppRoot(vm) }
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
     *   adb shell am start -n app.easysignal/.MainActivity --es apri <id> --ei sezione 0|1|2 --es esporta csv|pdf|jpg
     *   … --es rilievo avvia|ap|velocita|ferma   oppure   --es rilievo riprendi --es id <id>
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
        i.getStringExtra("apri")?.let { id ->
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
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        TabRow(selectedTabIndex = tab, containerColor = Navy, contentColor = Strong) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Misura") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Rilievo") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Salvati") })
        }
        val openSaved by vm.openSaved.collectAsStateWithLifecycle()
        LaunchedEffect(openSaved) { if (openSaved != null) tab = 2 }
        val resumeTick by vm.resumeTick.collectAsStateWithLifecycle()
        LaunchedEffect(resumeTick) { if (resumeTick > 0) tab = 1 }
        Spacer(Modifier.height(8.dp))
        if (tab == 2) SavedScreen(vm)
        else if (!hasPermission) {
            Column(Modifier.padding(16.dp)) {
                Text("Serve il permesso posizione per leggere il Wi-Fi.", color = Ink)
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    permLauncher.launch(wifiPerms)
                }) { Text("Concedi") }
            }
        } else if (tab == 0) MeasureScreen(vm, hasPermission) {
            permLauncher.launch(wifiPerms)
        } else SurveyScreen(vm)
    }
}

@Composable
fun MeasureScreen(vm: MeasureViewModel, hasPermission: Boolean, requestPermission: () -> Unit) {
    val ctx = LocalContext.current
    val state by vm.monitor.state.collectAsStateWithLifecycle()
    val rec by vm.rec.collectAsStateWithLifecycle()

    // orologio per "x s fa" e durata registrazione
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("EasySignal", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text("Prototipo di misura", color = Muted, fontSize = 13.sp)
        }

        item {
            Card {
                Check(hasPermission, "Permesso posizione", "Android lo richiede per leggere le reti Wi-Fi.",
                    action = "Concedi", onAction = requestPermission)
                Check(state.locationEnabled, "Localizzazione attiva", "Senza, le scansioni restano vuote.", action = "Apri") {
                    ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                val t = state.throttleEnabled
                Check(
                    ok = t == false,
                    title = when (t) { null -> "Limitazione scansioni: non rilevabile"; true -> "Limitazione scansioni ATTIVA"; false -> "Limitazione scansioni disattivata" },
                    subtitle = if (t == true) "Max 4 scansioni ogni 2 minuti. Opzioni sviluppatore → \"Limitazione scansione Wi-Fi\" → spento."
                               else "Android lascia fare tutte le scansioni richieste.",
                    warn = t != false,
                    action = if (t == false) null else "Apri",
                ) { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            }
        }

        item {
            Card {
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

        item { LinkCard(state) }

        item {
            Card {
                Text("Scansioni complete", color = Ink, fontWeight = FontWeight.SemiBold)
                Text("Richiedi una scansione ogni:", color = Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2_000L, 5_000L, 10_000L, 30_000L).forEach { ms ->
                        FilterChip(selected = state.scanIntervalMs == ms, onClick = { vm.monitor.setScanInterval(ms) },
                            label = { Text("${ms / 1000} s", maxLines = 1) })
                    }
                }
                val s = state.scan
                Stat("Richieste", "${s.requested}")
                Stat("Accettate / rifiutate", "${s.accepted} / ${s.rejected}", if (s.rejected > 0) Weak else Ink)
                Stat("Risultati nuovi / vecchi", "${s.fresh} / ${s.stale}")
                Stat("Intervallo medio tra risultati nuovi", if (s.avgFreshIntervalMs > 0) "%.1f s".format(s.avgFreshIntervalMs / 1000f) else "—")
                Stat("Ultimo risultato nuovo", if (s.lastFreshAtMs > 0) "${(now - s.lastFreshAtMs) / 1000} s fa" else "—")
                Stat("AP visti", "${state.aps.size}")
            }
        }

        item {
            Card {
                Text("Registrazione", color = Ink, fontWeight = FontWeight.SemiBold)
                Text("Salva ogni lettura in un file CSV, da esportare e analizzare.", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                if (rec.hasFile) {
                    Stat("File", rec.fileName ?: "")
                    Stat("Durata", if (rec.recording) "${(now - rec.startedAtMs) / 1000} s" else "ferma")
                    Stat("Letture AP connesso", "${rec.linkRows}")
                    Stat("Scansioni salvate", "${rec.scanRows}")
                    Spacer(Modifier.height(8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::toggleRecording, enabled = hasPermission) {
                        Text(if (rec.recording) "Ferma" else "Avvia registrazione")
                    }
                    if (rec.hasFile) OutlinedButton(onClick = {
                        vm.shareIntent()?.let { ctx.startActivity(Intent.createChooser(it, "Esporta CSV")) }
                    }) { Text("Esporta CSV") }
                }
            }
        }

        item { Text("Access point (ultima scansione)", color = Ink, fontWeight = FontWeight.SemiBold) }
        items(state.aps, key = { it.bssid + it.frequencyMhz }) { ap -> ApRow(ap, connected = ap.bssid == state.link?.bssid, rtt = state.rtt[ap.bssid]) }
        if (state.aps.isEmpty()) item { Text("Nessun risultato ancora.", color = Muted, fontSize = 13.sp) }
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(16.dp)).padding(14.dp),
        content = content,
    )
}

@Composable
private fun Check(ok: Boolean, title: String, subtitle: String, warn: Boolean = false, action: String? = null, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✔" else if (warn) "▲" else "✕", color = if (ok) Strong else if (warn) Mid else NoSignal, modifier = Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 14.sp)
            Text(subtitle, color = Muted, fontSize = 12.sp)
        }
        if (!ok && action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color = Ink) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun LinkCard(state: MonitorState) {
    val link = state.link
    Card {
        if (link == null) {
            Text("Non connesso a una rete Wi-Fi", color = Ink)
            Text("Il segnale in tempo reale serve una connessione; le scansioni funzionano comunque.", color = Muted, fontSize = 12.sp)
            return@Card
        }
        Text("${link.ssid} · ${bandOf(link.frequencyMhz)} · canale ${channelOf(link.frequencyMhz)}", color = Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${link.rssi}", color = rssiColor(link.rssi), fontSize = 48.sp, fontWeight = FontWeight.Light)
            Text(" dBm", color = Muted, fontSize = 16.sp, modifier = Modifier.padding(bottom = 10.dp))
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("${link.linkSpeedMbps} Mbps", color = Ink, fontSize = 13.sp)
                Text("%.1f letture/s".format(state.linkReadsPerSec), color = Muted, fontSize = 12.sp)
            }
        }
        Text(link.bssid, color = Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(10.dp))
        Sparkline(state.linkHistory)
        Text("ultimi 60 s · da −90 a −30 dBm", color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun Sparkline(history: List<LinkReading>) {
    Canvas(Modifier.fillMaxWidth().height(70.dp)) {
        val nowMs = System.currentTimeMillis()
        listOf(-60, -70, -80).forEach { lvl ->
            val y = size.height * (1 - (lvl + 90) / 60f)
            drawLine(Line, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        if (history.size < 2) return@Canvas
        val path = Path()
        history.forEachIndexed { i, r ->
            val x = size.width * (1 - (nowMs - r.timeMs) / 60_000f)
            val y = size.height * (1 - ((r.rssi.coerceIn(-90, -30) + 90) / 60f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, rssiColor(history.last().rssi), style = Stroke(width = 4f))
    }
}

@Composable
private fun ApRow(ap: ApReading, connected: Boolean, rtt: RttReading? = null) {
    Row(
        Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(ap.ssid + if (connected) "  · connesso" else "", color = Ink, fontSize = 14.sp)
            Text("${ap.bssid} · ${bandOf(ap.frequencyMhz)} · ch ${channelOf(ap.frequencyMhz)} · ${ap.ageMs / 1000} s fa",
                color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        if (rtt != null) Text("%.1f m  ".format(rtt.distanceM), color = Color(0xFF22D3EE), fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        else if (ap.rttResponder) Text("RTT  ", color = Color(0xFF22D3EE), fontSize = 11.sp)
        Text("${ap.rssi}", color = rssiColor(ap.rssi), fontSize = 18.sp, fontFamily = FontFamily.Monospace)
    }
}
