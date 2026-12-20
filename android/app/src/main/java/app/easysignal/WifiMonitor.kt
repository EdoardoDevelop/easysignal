package app.easysignal

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Segnale dell'AP a cui il telefono è connesso. */
data class LinkReading(
    val timeMs: Long,
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val linkSpeedMbps: Int,
)

/** Un AP visto in una scansione completa. */
data class ApReading(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val ageMs: Long,
)

data class ScanStats(
    val requested: Int = 0,
    val accepted: Int = 0,          // startScan() ha restituito true
    val rejected: Int = 0,          // startScan() ha restituito false (limitazione)
    val fresh: Int = 0,             // risultati nuovi (EXTRA_RESULTS_UPDATED = true)
    val stale: Int = 0,             // risultati vecchi riconsegnati
    val lastFreshAtMs: Long = 0,
    val avgFreshIntervalMs: Long = 0,
)

data class MonitorState(
    val running: Boolean = false,
    val link: LinkReading? = null,
    val linkHistory: List<LinkReading> = emptyList(),   // ultimi 60 s
    val linkReadsPerSec: Float = 0f,
    val aps: List<ApReading> = emptyList(),
    val scan: ScanStats = ScanStats(),
    val scanIntervalMs: Long = 2_000,
    val throttleEnabled: Boolean? = null,               // null = non rilevabile (Android < 11)
    val locationEnabled: Boolean = true,
)

/**
 * Legge il Wi-Fi in due modi:
 *  - segnale dell'AP connesso, ogni [LINK_POLL_MS] (nessun limite di Android);
 *  - scansioni complete, richieste ogni scanIntervalMs (soggette alla limitazione di Android).
 * Ogni lettura viene passata a [onLink] / [onScan] per la registrazione.
 */
class WifiMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onLink: (LinkReading) -> Unit,
    private val onScan: (timeMs: Long, fresh: Boolean, aps: List<ApReading>) -> Unit,
    private val onEvent: (timeMs: Long, text: String) -> Unit,
) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val location = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state

    private var linkJob: Job? = null
    private var scanJob: Job? = null
    private var freshIntervals = ArrayDeque<Long>()
    private var linkReadTimes = ArrayDeque<Long>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val fresh = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            handleScanResults(fresh)
        }
    }

    fun setScanInterval(ms: Long) {
        _state.update { it.copy(scanIntervalMs = ms) }
        if (_state.value.running) restartScanLoop()
        onEvent(System.currentTimeMillis(), "intervallo scansione ${ms / 1000} s")
    }

    fun start() {
        if (_state.value.running) return
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        _state.update { it.copy(running = true) }
        refreshEnvironment()
        linkJob = scope.launch {
            while (isActive) {
                readLink()
                delay(LINK_POLL_MS)
            }
        }
        restartScanLoop()
    }

    fun stop() {
        if (!_state.value.running) return
        linkJob?.cancel(); scanJob?.cancel()
        runCatching { context.unregisterReceiver(receiver) }
        _state.update { it.copy(running = false) }
    }

    fun resetStats() {
        freshIntervals.clear()
        _state.update { it.copy(scan = ScanStats()) }
    }

    fun refreshEnvironment() {
        val throttle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wifi.isScanThrottleEnabled else null
        val loc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) location.isLocationEnabled else true
        _state.update { it.copy(throttleEnabled = throttle, locationEnabled = loc) }
    }

    private fun restartScanLoop() {
        scanJob?.cancel()
        scanJob = scope.launch {
            while (isActive) {
                requestScan()
                delay(_state.value.scanIntervalMs)
            }
        }
    }

    @Suppress("DEPRECATION") // startScan è deprecato ma è l'unico modo per chiedere una scansione
    private fun requestScan() {
        val ok = runCatching { wifi.startScan() }.getOrDefault(false)
        _state.update {
            it.copy(scan = it.scan.copy(
                requested = it.scan.requested + 1,
                accepted = it.scan.accepted + if (ok) 1 else 0,
                rejected = it.scan.rejected + if (ok) 0 else 1,
            ))
        }
        if (!ok) onEvent(System.currentTimeMillis(), "scansione rifiutata (limitazione)")
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResults(fresh: Boolean) {
        val now = System.currentTimeMillis()
        val bootNowUs = SystemClock.elapsedRealtime() * 1000
        val results: List<ScanResult> = runCatching { wifi.scanResults }.getOrDefault(emptyList())
        val aps = results.map { r ->
            ApReading(
                ssid = r.ssidCompat(),
                bssid = r.BSSID ?: "",
                rssi = r.level,
                frequencyMhz = r.frequency,
                ageMs = ((bootNowUs - r.timestamp) / 1000).coerceAtLeast(0),
            )
        }.sortedByDescending { it.rssi }

        _state.update { s ->
            var stats = s.scan
            if (fresh) {
                if (stats.lastFreshAtMs > 0) {
                    freshIntervals.addLast(now - stats.lastFreshAtMs)
                    while (freshIntervals.size > 20) freshIntervals.removeFirst()
                }
                stats = stats.copy(
                    fresh = stats.fresh + 1,
                    lastFreshAtMs = now,
                    avgFreshIntervalMs = if (freshIntervals.isEmpty()) 0 else freshIntervals.average().toLong(),
                )
            } else {
                stats = stats.copy(stale = stats.stale + 1)
            }
            s.copy(aps = aps, scan = stats)
        }
        onScan(now, fresh, aps)
    }

    @Suppress("DEPRECATION") // connectionInfo funziona ancora ed è la lettura più veloce del segnale
    private fun readLink() {
        val info = runCatching { wifi.connectionInfo }.getOrNull()
        val now = System.currentTimeMillis()
        linkReadTimes.addLast(now)
        while (linkReadTimes.isNotEmpty() && now - linkReadTimes.first() > 5_000) linkReadTimes.removeFirst()
        val reading = info?.takeIf { it.networkId != -1 && it.rssi > -127 }?.let {
            LinkReading(
                timeMs = now,
                ssid = it.ssid?.trim('"')?.takeUnless { s -> s == "<unknown ssid>" } ?: "(nascosto)",
                bssid = it.bssid ?: "",
                rssi = it.rssi,
                frequencyMhz = it.frequency,
                linkSpeedMbps = it.linkSpeed,
            )
        }
        _state.update { s ->
            val history = (s.linkHistory + listOfNotNull(reading)).filter { now - it.timeMs <= 60_000 }
            s.copy(link = reading, linkHistory = history, linkReadsPerSec = linkReadTimes.size / 5f)
        }
        if (reading != null) onLink(reading)
    }

    companion object {
        const val LINK_POLL_MS = 250L
    }
}

@Suppress("DEPRECATION")
private fun ScanResult.ssidCompat(): String {
    val s = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        wifiSsid?.toString()?.trim('"')
    } else SSID
    return if (s.isNullOrBlank()) "(nascosto)" else s
}

fun channelOf(freqMhz: Int): Int = when (freqMhz) {
    2484 -> 14
    in 2412..2472 -> (freqMhz - 2407) / 5
    in 5150..5895 -> (freqMhz - 5000) / 5
    in 5925..7125 -> (freqMhz - 5950) / 5
    else -> 0
}

fun bandOf(freqMhz: Int): String = when {
    freqMhz < 3000 -> "2,4 GHz"
    freqMhz < 5925 -> "5 GHz"
    else -> "6 GHz"
}
