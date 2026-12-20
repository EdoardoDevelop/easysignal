package app.easysignal

import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registra le letture in un CSV (una riga per lettura), in files/sessioni/.
 * Colonne: timestamp_ms, tipo, bssid, ssid, rssi_dbm, freq_mhz, nota
 *   tipo = connesso | scansione_nuova | scansione_vecchia | evento
 */
class Recorder(private val context: Context) {
    private var writer: BufferedWriter? = null
    var file: File? = null
        private set
    var linkRows = 0
        private set
    var scanRows = 0
        private set
    var startedAtMs = 0L
        private set

    val isRecording get() = writer != null

    fun start(): File {
        stop()
        val dir = File(context.filesDir, "sessioni").apply { mkdirs() }
        val name = "sessione_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".csv"
        val f = File(dir, name)
        writer = f.bufferedWriter().also { it.write("timestamp_ms,tipo,bssid,ssid,rssi_dbm,freq_mhz,nota\n") }
        file = f
        linkRows = 0; scanRows = 0
        startedAtMs = System.currentTimeMillis()
        return f
    }

    fun stop() {
        writer?.run { flush(); close() }
        writer = null
    }

    fun link(r: LinkReading) {
        val w = writer ?: return
        w.write(row(r.timeMs, "connesso", r.bssid, r.ssid, r.rssi, r.frequencyMhz, "link ${r.linkSpeedMbps} Mbps"))
        linkRows++
    }

    fun scan(timeMs: Long, fresh: Boolean, aps: List<ApReading>) {
        val w = writer ?: return
        val tipo = if (fresh) "scansione_nuova" else "scansione_vecchia"
        if (aps.isEmpty()) w.write(row(timeMs, tipo, "", "", null, null, "nessun AP"))
        for (ap in aps) w.write(row(timeMs, tipo, ap.bssid, ap.ssid, ap.rssi, ap.frequencyMhz, "eta ${ap.ageMs} ms"))
        scanRows++
        w.flush() // salvataggio continuo: un crash non fa perdere il rilievo
    }

    fun event(timeMs: Long, text: String) {
        writer?.write(row(timeMs, "evento", "", "", null, null, text))
    }

    private fun row(t: Long, tipo: String, bssid: String, ssid: String, rssi: Int?, freq: Int?, nota: String) =
        listOf(t.toString(), tipo, bssid, csv(ssid), rssi?.toString() ?: "", freq?.toString() ?: "", csv(nota))
            .joinToString(",") + "\n"

    private fun csv(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
