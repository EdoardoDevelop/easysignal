package app.easysignal

import android.content.Context
import app.easysignal.position.PathPoint
import app.easysignal.position.PositionEngine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Una misura del segnale dell'AP connesso, con l'istante in cui è stata presa. */
data class LinkSample(val t: Long, val rssi: Int, val bssid: String, val ssid: String, val freq: Int)

/** Un AP visto in una scansione; [t] è l'istante della misura (arrivo − età), non dell'arrivo. */
data class ScanSample(val t: Long, val bssid: String, val ssid: String, val rssi: Int, val freq: Int)

/**
 * Le misure del rilievo, agganciate al percorso **per ora**: la posizione di ogni misura
 * si calcola dal percorso al momento di disegnarla o esportarla. Così una correzione
 * successiva sposta anche le misure già fatte.
 */
class SurveySession(private val engine: PositionEngine) {
    var active = false; private set
    var startedAt = 0L; private set
    val link = ArrayList<LinkSample>()
    val scan = ArrayList<ScanSample>()
    private val lastScanT = HashMap<String, Long>()
    private var lastLink: LinkSample? = null

    fun start(now: Long) {
        link.clear(); scan.clear(); lastScanT.clear(); lastLink = null
        startedAt = now; active = true
        engine.reset(now)
    }

    fun stop() { active = false }

    fun onLink(r: LinkReading) {
        if (!active) return
        val prev = lastLink
        // il telefono aggiorna il valore ogni ~2,5 s: salvo i cambiamenti, più uno ogni 3 s se resta uguale
        if (prev == null || prev.rssi != r.rssi || prev.bssid != r.bssid || r.timeMs - prev.t >= 3_000) {
            LinkSample(r.timeMs, r.rssi, r.bssid, r.ssid, r.frequencyMhz).also { link += it; lastLink = it }
        }
    }

    fun onScan(timeMs: Long, fresh: Boolean, aps: List<ApReading>) {
        if (!active || !fresh) return
        for (ap in aps) {
            val measuredAt = timeMs - ap.ageMs
            val last = lastScanT[ap.bssid]
            if (last != null && kotlin.math.abs(last - measuredAt) < 500) continue // stessa misura riconsegnata
            lastScanT[ap.bssid] = measuredAt
            if (measuredAt < startedAt) continue
            scan += ScanSample(measuredAt, ap.bssid, ap.ssid, ap.rssi, ap.frequencyMhz)
        }
    }

    /** Scrive il rilievo in CSV con le posizioni attuali (dopo eventuali correzioni). */
    fun export(context: Context): File {
        val dir = File(context.filesDir, "sessioni").apply { mkdirs() }
        val f = File(dir, "rilievo_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(startedAt)) + ".csv")
        f.bufferedWriter().use { w ->
            w.write("timestamp_ms,tipo,x_m,y_m,fonte_pos,bssid,ssid,rssi_dbm,freq_mhz\n")
            fun pos(p: PathPoint?) = if (p == null) ",," else "%.2f,%.2f,%s".format(Locale.ROOT, p.x, p.y, p.source.name.lowercase())
            for (p in engine.pathSnapshot()) w.write("${p.t},percorso,${pos(p)},,,,\n")
            for (s in link) w.write("${s.t},connesso,${pos(engine.positionAt(s.t))},${s.bssid},${csv(s.ssid)},${s.rssi},${s.freq}\n")
            for (s in scan) w.write("${s.t},scansione,${pos(engine.positionAt(s.t))},${s.bssid},${csv(s.ssid)},${s.rssi},${s.freq}\n")
        }
        return f
    }

    private fun csv(s: String) = if (s.any { it == ',' || it == '"' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
