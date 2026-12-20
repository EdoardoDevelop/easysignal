package app.easysignal

import android.content.Context
import app.easysignal.position.PathPoint
import app.easysignal.position.PositionEngine
import java.io.File
import java.util.Locale

/** Una misura del segnale dell'AP connesso, con l'istante in cui è stata presa. */
data class LinkSample(val t: Long, val rssi: Int, val bssid: String, val ssid: String, val freq: Int, val speedMbps: Int = 0)

/** Un AP visto in una scansione; [t] è l'istante della misura (arrivo − età), non dell'arrivo. */
data class ScanSample(
    val t: Long, val bssid: String, val ssid: String, val rssi: Int, val freq: Int,
    val widthMhz: Int = 20, val standard: String = "", val security: String = "", val centerMhz: Int = 0,
)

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
    val rtt = ArrayList<RttReading>()
    private val lastScanT = HashMap<String, Long>()
    private var lastLink: LinkSample? = null

    fun start(now: Long) {
        link.clear(); scan.clear(); rtt.clear(); lastScanT.clear(); lastLink = null
        startedAt = now; active = true
        engine.reset(now)
    }

    fun stop() { active = false }

    fun onLink(r: LinkReading) {
        if (!active) return
        val prev = lastLink
        // il telefono aggiorna il valore ogni ~2,5 s: salvo i cambiamenti, più uno ogni 3 s se resta uguale
        if (prev == null || prev.rssi != r.rssi || prev.bssid != r.bssid || r.timeMs - prev.t >= 3_000) {
            LinkSample(r.timeMs, r.rssi, r.bssid, r.ssid, r.frequencyMhz, r.linkSpeedMbps).also { link += it; lastLink = it }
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
            scan += ScanSample(measuredAt, ap.bssid, ap.ssid, ap.rssi, ap.frequencyMhz, ap.widthMhz, ap.standard, ap.security, ap.centerMhz)
        }
    }

    fun onRtt(list: List<RttReading>) { if (active) rtt += list }

    /** Scrive il rilievo in CSV con le posizioni attuali (dopo eventuali correzioni). */
    fun writeCsv(f: File) {
        f.bufferedWriter().use { w ->
            w.write(CSV_HEADER + "\n")
            fun pos(p: PathPoint?) = if (p == null) ",,," else "%.2f,%.2f,%d,%s".format(Locale.ROOT, p.x, p.y, p.floor, p.source.name.lowercase())
            fun row(t: Long, tipo: String, p: PathPoint?, bssid: String = "", ssid: String = "", rssi: String = "", freq: Int = 0,
                    dist: String = "", width: Int = 0, std: String = "", sec: String = "", speed: Int = 0, center: Int = 0) {
                val ch = if (freq > 0) channelOf(freq).toString() else ""
                val band = if (freq > 0) bandOf(freq) else ""
                w.write("$t,$tipo,${pos(p)},$bssid,${csv(ssid)},$rssi,${if (freq > 0) freq else ""},$dist,$ch,${csv(band)}," +
                    "${if (width > 0) width else ""},${csv(std)},${csv(sec)},${if (speed > 0) speed else ""},${if (center > 0) center else ""}\n")
            }
            for (p in engine.pathSnapshot()) row(p.t, "percorso", p)
            for (s in link) row(s.t, "connesso", engine.positionAt(s.t), s.bssid, s.ssid, s.rssi.toString(), s.freq, speed = s.speedMbps)
            for (r in rtt) row(r.timeMs, "rtt", engine.positionAt(r.timeMs), r.bssid, rssi = r.rssi.toString(), dist = "%.2f".format(Locale.ROOT, r.distanceM))
            for ((t, p, why) in engine.arEvents) row(t, "ar_scartato", p, ssid = why)
            for ((t, p, m) in engine.arJumps) row(t, "salto_ar", p, ssid = "%.2f m".format(Locale.ROOT, m))
            for (s in scan) row(s.t, "scansione", engine.positionAt(s.t), s.bssid, s.ssid, s.rssi.toString(), s.freq,
                width = s.widthMhz, std = s.standard, sec = s.security, center = s.centerMhz)
        }
    }

    companion object {
        const val CSV_HEADER = "timestamp_ms,tipo,x_m,y_m,piano,fonte_pos,bssid,ssid,rssi_dbm,freq_mhz,dist_m," +
            "canale,banda,larghezza_mhz,standard,sicurezza,velocita_mbps,centro_mhz"
    }

    private fun csv(s: String) = if (s.any { it == ',' || it == '"' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
