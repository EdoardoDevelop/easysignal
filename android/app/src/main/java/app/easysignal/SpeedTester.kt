package app.easysignal

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

data class SpeedState(
    val latencyOn: Boolean = false,
    val gateway: String? = null,
    val lastGatewayMs: Float? = null,
    val lastInternetMs: Float? = null,
    val downloading: Boolean = false,
    val downloadProgressMbps: Float? = null,
    val lastMbps: Float? = null,
    val error: String? = null,
)

/**
 * Latenza (ping) verso il router e verso internet ogni [LATENCY_EVERY_MS], e prova di download a richiesta.
 * Tutto il traffico passa dalla rete Wi-Fi, anche se sono attivi i dati mobili.
 *
 * Il download misura tutta la catena (Wi-Fi + linea internet + server): per misurare solo il Wi-Fi
 * conviene un file su un PC o NAS della rete locale, impostabile come URL.
 */
class SpeedTester(
    context: Context,
    private val scope: CoroutineScope,
    private val onLatency: (LatencySample) -> Unit,
    private val onSpeed: (SpeedSample) -> Unit,
) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val prefs = context.getSharedPreferences("velocita", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(SpeedState())
    val state: StateFlow<SpeedState> = _state
    private var latencyJob: Job? = null

    var downloadUrl: String
        get() = prefs.getString("url", DEFAULT_URL) ?: DEFAULT_URL
        set(v) { prefs.edit().putString("url", v.trim().ifEmpty { DEFAULT_URL }).apply() }

    var internetHost: String
        get() = prefs.getString("host", DEFAULT_HOST) ?: DEFAULT_HOST
        set(v) { prefs.edit().putString("host", v.trim().ifEmpty { DEFAULT_HOST }).apply() }

    private fun wifiNetwork(): Network? =
        @Suppress("DEPRECATION") cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }

    private fun gatewayOf(n: Network?): String? = n?.let { cm.getLinkProperties(it) }?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress

    fun startLatency() {
        if (latencyJob?.isActive == true) return
        _state.update { it.copy(latencyOn = true, error = null) }
        latencyJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val t0 = System.currentTimeMillis()
                val net = wifiNetwork()
                val gw = gatewayOf(net)
                val gwMs = gw?.let { ping(it, net) }
                val netMs = ping(internetHost, net)
                val t = (t0 + System.currentTimeMillis()) / 2
                _state.update { it.copy(gateway = gw, lastGatewayMs = gwMs, lastInternetMs = netMs) }
                onLatency(LatencySample(t, gwMs, netMs))
                delay((LATENCY_EVERY_MS - (System.currentTimeMillis() - t0)).coerceAtLeast(200))
            }
        }
    }

    fun stopLatency() {
        latencyJob?.cancel(); latencyJob = null
        _state.update { it.copy(latencyOn = false) }
    }

    /** Prova di download di al massimo [maxMs]: registra i Mbit/s nel punto in cui ti trovi. */
    fun download(maxMs: Long = 5_000) {
        if (_state.value.downloading) return
        _state.update { it.copy(downloading = true, downloadProgressMbps = null, error = null) }
        scope.launch(Dispatchers.IO) {
            val net = wifiNetwork()
            var conn: HttpURLConnection? = null
            try {
                val url = URL(downloadUrl)
                conn = ((net?.openConnection(url) ?: url.openConnection()) as HttpURLConnection).apply {
                    connectTimeout = 3_000; readTimeout = 3_000; useCaches = false
                    setRequestProperty("Cache-Control", "no-cache")
                }
                val start = System.currentTimeMillis()
                val buf = ByteArray(64 * 1024)
                var bytes = 0L
                var lastUi = start
                conn.inputStream.use { input ->
                    while (System.currentTimeMillis() - start < maxMs) {
                        val n = input.read(buf)
                        if (n < 0) break
                        bytes += n
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 300) {
                            lastUi = now
                            _state.update { it.copy(downloadProgressMbps = mbps(bytes, now - start)) }
                        }
                    }
                }
                val dur = (System.currentTimeMillis() - start).coerceAtLeast(1)
                val v = mbps(bytes, dur)
                if (bytes < 100_000) error("ricevuti solo $bytes byte")
                onSpeed(SpeedSample(start + dur / 2, v, bytes, dur))
                _state.update { it.copy(downloading = false, lastMbps = v, downloadProgressMbps = null) }
            } catch (e: Exception) {
                _state.update { it.copy(downloading = false, downloadProgressMbps = null, error = "Prova di velocità non riuscita: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun mbps(bytes: Long, ms: Long) = bytes * 8f / 1_000f / ms.coerceAtLeast(1)

    /**
     * Tempo di risposta in ms. Prima il ping di sistema (ICMP, non serve root su Android);
     * se non c'è, il tempo di apertura di una connessione TCP (porta 53, poi 80).
     */
    private suspend fun ping(host: String, net: Network?): Float? = withContext(Dispatchers.IO) {
        runCatching {
            val p = ProcessBuilder("ping", "-c", "1", "-W", "1", host).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            Regex("time[=<]([0-9.]+)").find(out)?.groupValues?.get(1)?.toFloat()
        }.getOrNull() ?: tcpTime(host, 53, net) ?: tcpTime(host, 80, net)
    }

    private fun tcpTime(host: String, port: Int, net: Network?): Float? = runCatching {
        val s = net?.socketFactory?.createSocket() ?: Socket()
        s.use {
            val t0 = System.nanoTime()
            it.connect(InetSocketAddress(host, port), 1_000)
            (System.nanoTime() - t0) / 1e6f
        }
    }.getOrNull()

    companion object {
        const val LATENCY_EVERY_MS = 2_000L
        const val DEFAULT_URL = "https://speed.cloudflare.com/__down?bytes=50000000"
        const val DEFAULT_HOST = "1.1.1.1"
    }
}
