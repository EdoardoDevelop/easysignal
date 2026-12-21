package app.easysignal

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

/** Latenza misurata in un istante: verso il router (gateway) e verso internet. null = nessuna risposta. */
data class LatencySample(val t: Long, val gatewayMs: Float?, val internetMs: Float?)

/** Velocità di download misurata in un punto ([t] = metà della prova). */
data class SpeedSample(val t: Long, val mbps: Float, val bytes: Long, val durationMs: Long)

/**
 * Posizione di un AP segnata dall'utente. Durante il rilievo si segna "qui" ([t], la posizione
 * segue il percorso e le correzioni); dopo, toccando la mappa ([x], [y] fissi).
 */
data class ApMark(val t: Long, val bssid: String, val ssid: String, val x: Float? = null, val y: Float? = null)

/**
 * Le misure del rilievo, agganciate al percorso **per ora**: la posizione di ogni misura
 * si calcola dal percorso al momento di disegnarla o esportarla. Così una correzione
 * successiva sposta anche le misure già fatte.
 */
class SurveySession(private val engine: PositionEngine) {
    var active = false; private set
    var startedAt = 0L; private set
    /** Nome scelto all'avvio (null = automatico). */
    var name: String? = null
    /** Se il rilievo è la ripresa di uno salvato, il suo id: al salvataggio lo si sovrascrive. */
    var resumedId: String? = null; private set
    val link = ArrayList<LinkSample>()
    val scan = ArrayList<ScanSample>()
    val rtt = ArrayList<RttReading>()
    val latency = ArrayList<LatencySample>()
    val speed = ArrayList<SpeedSample>()
    val marks = ArrayList<ApMark>()
    /** Scansione degli ambienti (pavimento e ostacoli visti dall'AR). */
    val rooms = RoomScan()
    /** L'utente ha scelto di registrare la scansione degli ambienti. */
    var roomsOn = false; private set
    private val lastScanT = HashMap<String, Long>()
    private var lastLink: LinkSample? = null

    private fun clear() {
        link.clear(); scan.clear(); rtt.clear(); latency.clear(); speed.clear(); marks.clear(); rooms.clear()
        lastScanT.clear(); lastLink = null
    }

    fun start(now: Long, name: String? = null, rooms: Boolean = false) {
        clear()
        roomsOn = rooms
        this.name = name; resumedId = null
        startedAt = now; active = true
        engine.reset(now)
    }

    /** Riprende un rilievo salvato: tutte le misure vecchie restano, le nuove si aggiungono. */
    fun resume(s: SavedSurvey, now: Long) {
        clear()
        name = s.meta.name; resumedId = s.meta.id
        startedAt = s.meta.startedAt
        link += s.link.map { LinkSample(it.t, it.rssi, it.bssid, it.ssid, it.freq, it.speedMbps) }
        scan += s.scan.map { ScanSample(it.t, it.bssid, it.ssid, it.rssi, it.freq, it.widthMhz, it.standard, it.security, it.centerMhz) }
        rtt += s.rtt.map { RttReading(it.t, it.bssid, it.distanceM, 0f, 0) }
        latency += s.latency.map { LatencySample(it.t, it.gatewayMs, it.internetMs) }
        speed += s.speed.map { SpeedSample(it.t, it.mbps, 0, 0) }
        marks += s.marks.map { ApMark(it.t, it.bssid, it.ssid, it.x, it.y) }
        rooms.addFixed(s.rooms)
        roomsOn = !s.rooms.isEmpty
        active = true
        engine.restore(s.path, now)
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
    fun onLatency(s: LatencySample) { if (active) latency += s }
    fun onSpeed(s: SpeedSample) { if (active) speed += s }
    fun markAp(t: Long, bssid: String, ssid: String) { if (active) marks += ApMark(t, bssid, ssid) }

    /** Punti nuovi della scansione degli ambienti. */
    fun onRoomSamples(list: List<RoomSample>): Boolean {
        if (!active || !roomsOn || list.isEmpty()) return false
        rooms.add(list); return true
    }

    /** Scansione degli ambienti con le posizioni attuali (null se non c'è). */
    fun roomCells(): RoomCells? = if (rooms.isEmpty) null else rooms.cells(engine, engine.rewrites)

    /** Scrive il rilievo in CSV con le posizioni attuali (dopo eventuali correzioni). */
    fun writeCsv(f: File) {
        f.bufferedWriter().use { w ->
            w.write(CSV_HEADER + "\n")
            val row = CsvRow(w)
            for (p in engine.pathSnapshot()) row.write(p.t, "percorso", p)
            for (s in link) row.write(s.t, "connesso", engine.positionAt(s.t), s.bssid, s.ssid, s.rssi.toString(), s.freq, speed = s.speedMbps)
            for (r in rtt) row.write(r.timeMs, "rtt", engine.positionAt(r.timeMs), r.bssid, rssi = r.rssi.toString(), dist = "%.2f".format(Locale.ROOT, r.distanceM))
            for ((t, p, why) in engine.arEvents) row.write(t, "ar_scartato", p, ssid = why)
            for ((t, p, m) in engine.arJumps) row.write(t, "salto_ar", p, ssid = "%.2f m".format(Locale.ROOT, m))
            for (s in scan) row.write(s.t, "scansione", engine.positionAt(s.t), s.bssid, s.ssid, s.rssi.toString(), s.freq,
                width = s.widthMhz, std = s.standard, sec = s.security, center = s.centerMhz)
            for (l in latency) row.write(l.t, "latenza", engine.positionAt(l.t), latGw = l.gatewayMs, latNet = l.internetMs)
            for (v in speed) row.write(v.t, "velocita", engine.positionAt(v.t), mbps = v.mbps)
            for (m in marks) {
                val p = if (m.x != null && m.y != null) PathPoint(m.t, m.x, m.y, app.easysignal.position.PosSource.MANUAL)
                        else engine.positionAt(m.t)
                row.write(m.t, "ap", p, m.bssid, m.ssid)
            }
        }
    }

    companion object {
        const val CSV_HEADER = "timestamp_ms,tipo,x_m,y_m,piano,fonte_pos,bssid,ssid,rssi_dbm,freq_mhz,dist_m," +
            "canale,banda,larghezza_mhz,standard,sicurezza,velocita_mbps,centro_mhz,latenza_gw_ms,latenza_net_ms,download_mbps"
    }
}

/** Scrive una riga del CSV di rilievo (stesse colonne di [SurveySession.CSV_HEADER]). */
class CsvRow(private val w: java.io.Writer) {
    private fun pos(p: PathPoint?) = if (p == null) ",,," else "%.2f,%.2f,%d,%s".format(Locale.ROOT, p.x, p.y, p.floor, p.source.name.lowercase())
    private fun f1(v: Float?) = v?.let { "%.1f".format(Locale.ROOT, it) } ?: ""

    fun write(t: Long, tipo: String, p: PathPoint?, bssid: String = "", ssid: String = "", rssi: String = "", freq: Int = 0,
              dist: String = "", width: Int = 0, std: String = "", sec: String = "", speed: Int = 0, center: Int = 0,
              latGw: Float? = null, latNet: Float? = null, mbps: Float? = null) {
        val ch = if (freq > 0) channelOf(freq).toString() else ""
        val band = if (freq > 0) bandOf(freq) else ""
        w.write("$t,$tipo,${pos(p)},$bssid,${csv(ssid)},$rssi,${if (freq > 0) freq else ""},$dist,$ch,${csv(band)}," +
            "${if (width > 0) width else ""},${csv(std)},${csv(sec)},${if (speed > 0) speed else ""},${if (center > 0) center else ""}," +
            "${f1(latGw)},${f1(latNet)},${f1(mbps)}\n")
    }

    companion object {
        fun csv(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}
