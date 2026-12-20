package app.easysignal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.easysignal.position.PathPoint
import app.easysignal.position.PosSource
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot

/**
 * Pianta allineata al rilievo: il pixel (u, v) dell'immagine sta nel punto
 * (x + s·(u·cos r − v·sin r), y + s·(u·sin r + v·cos r)) in metri. [s] = metri per pixel, [r] in radianti.
 */
data class PlanInfo(val file: String, val x: Float, val y: Float, val s: Float, val r: Float, val alpha: Float = 0.55f)

/** Riassunto di un rilievo salvato (file .json accanto al .csv). */
data class SavedMeta(
    val id: String,
    val name: String,
    val startedAt: Long,
    val durationMs: Long,
    val distanceM: Float,
    val linkCount: Int,
    val scanCount: Int,
    val apCount: Int,
    val avgRssi: Int?,
    val plan: PlanInfo? = null,
)

data class PosLink(val t: Long, val x: Float, val y: Float, val rssi: Int, val bssid: String, val ssid: String, val freq: Int, val speedMbps: Int)
data class PosScan(
    val t: Long, val x: Float, val y: Float, val bssid: String, val ssid: String, val rssi: Int, val freq: Int,
    val widthMhz: Int, val standard: String, val security: String, val centerMhz: Int,
)
data class PosRtt(val t: Long, val x: Float, val y: Float, val bssid: String, val distanceM: Float)
data class PosLatency(val t: Long, val x: Float, val y: Float, val gatewayMs: Float?, val internetMs: Float?)
data class PosSpeed(val t: Long, val x: Float, val y: Float, val mbps: Float)
data class PosMark(val t: Long, val x: Float, val y: Float, val bssid: String, val ssid: String)
data class PosWall(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

/** Un rilievo caricato dal disco, con le posizioni già calcolate. */
data class SavedSurvey(
    val meta: SavedMeta,
    val path: List<PathPoint>,
    val link: List<PosLink>,
    val scan: List<PosScan>,
    val rtt: List<PosRtt>,
    val latency: List<PosLatency>,
    val speed: List<PosSpeed>,
    val marks: List<PosMark>,
    val csvFile: File,
    /** Bozza della pianta (muri riconosciuti dall'AR); vuota se non è stata scelta. */
    val walls: List<PosWall> = emptyList(),
)

/**
 * Archivio dei rilievi in files/rilievi: per ognuno <id>.csv (i dati), <id>.json (nome, riassunto,
 * allineamento della pianta) ed eventualmente <id>_pianta.png.
 * L'id è l'ora di inizio (yyyyMMdd_HHmmss); il nome si può cambiare senza toccare i dati.
 */
class SurveyStore(context: Context) {
    private val dir = File(context.filesDir, "rilievi").apply { mkdirs() }
    private val legacy = File(context.filesDir, "sessioni")

    init { migrateLegacy() }

    fun defaultName(startedAt: Long): String =
        "Rilievo " + SimpleDateFormat("d MMM yyyy HH:mm", Locale.ITALIAN).format(Date(startedAt))

    /** Salva il rilievo appena fatto (o ripreso, sovrascrivendolo); restituisce l'id. */
    fun save(session: SurveySession): String {
        val id = session.resumedId ?: idOf(session.startedAt)
        val old = readMeta(id)
        val csv = File(dir, "$id.csv")
        val tmp = File(dir, "$id.csv.tmp")
        session.writeCsv(tmp)
        if (!tmp.renameTo(csv)) { tmp.copyTo(csv, overwrite = true); tmp.delete() }
        val name = session.name?.takeIf { it.isNotBlank() } ?: old?.name ?: defaultName(session.startedAt)
        val loaded = parse(csv, id, name, session.startedAt)
        writeMeta(loaded.meta.copy(plan = old?.plan))
        return id
    }

    fun list(): List<SavedMeta> = dir.listFiles { f -> f.extension == "csv" }.orEmpty()
        .mapNotNull { csv -> runCatching { readMeta(csv.nameWithoutExtension) ?: load(csv.nameWithoutExtension)?.meta }.getOrNull() }
        .sortedByDescending { it.startedAt }

    fun load(id: String): SavedSurvey? {
        val csv = File(dir, "$id.csv").takeIf { it.exists() } ?: return null
        val meta = readMeta(id)
        val s = parse(csv, id, meta?.name ?: id, meta?.startedAt ?: 0L)
        if (meta == null) writeMeta(s.meta)
        return s.copy(meta = s.meta.copy(plan = meta?.plan))
    }

    fun rename(id: String, name: String) {
        val m = readMeta(id) ?: load(id)?.meta ?: return
        writeMeta(m.copy(name = name.trim().ifEmpty { m.name }))
    }

    fun delete(id: String) {
        File(dir, "$id.csv").delete(); File(dir, "$id.json").delete(); File(dir, "${id}_pianta.png").delete()
    }

    /** Toglie dal CSV tutte le righe di un tipo (es. "muro" per eliminare la bozza della pianta). */
    fun removeRows(id: String, tipo: String) {
        val csv = File(dir, "$id.csv").takeIf { it.exists() } ?: return
        val lines = csv.readLines()
        val col = splitCsv(lines.firstOrNull() ?: return).indexOf("tipo")
        val tmp = File(dir, "$id.csv.tmp")
        tmp.bufferedWriter().use { w ->
            w.write(lines.first() + "\n")
            lines.drop(1).filter { it.isNotBlank() && splitCsv(it).getOrNull(col) != tipo }.forEach { w.write(it + "\n") }
        }
        if (!tmp.renameTo(csv)) { tmp.copyTo(csv, overwrite = true); tmp.delete() }
    }

    /** Sostituisce le posizioni degli AP segnate (righe "ap" del CSV). */
    fun setMarks(id: String, marks: List<PosMark>) {
        val csv = File(dir, "$id.csv").takeIf { it.exists() } ?: return
        val lines = csv.readLines()
        val head = splitCsv(lines.firstOrNull() ?: return)
        val tipo = head.indexOf("tipo")
        val kept = lines.drop(1).filter { it.isNotBlank() && splitCsv(it).getOrNull(tipo) != "ap" }
        val tmp = File(dir, "$id.csv.tmp")
        tmp.bufferedWriter().use { w ->
            // se il file è di un formato vecchio lo riscrivo con le colonne attuali, riga per riga per nome
            if (head.joinToString(",") == SurveySession.CSV_HEADER) {
                w.write(lines.first() + "\n"); kept.forEach { w.write(it + "\n") }
            } else {
                val cols = SurveySession.CSV_HEADER.split(",")
                w.write(SurveySession.CSV_HEADER + "\n")
                for (l in kept) {
                    val c = splitCsv(l)
                    w.write(cols.joinToString(",") { k -> head.indexOf(k).takeIf { it >= 0 }?.let { CsvRow.csv(c.getOrElse(it) { "" }) } ?: "" } + "\n")
                }
            }
            val row = CsvRow(w)
            for (m in marks) row.write(m.t, "ap", PathPoint(m.t, m.x, m.y, PosSource.MANUAL), m.bssid, m.ssid)
        }
        if (!tmp.renameTo(csv)) { tmp.copyTo(csv, overwrite = true); tmp.delete() }
    }

    // ---- pianta

    fun planFile(id: String) = File(dir, "${id}_pianta.png")

    fun loadPlanBitmap(id: String): Bitmap? = planFile(id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    fun setPlan(id: String, bitmap: Bitmap?, info: PlanInfo?) {
        val m = readMeta(id) ?: load(id)?.meta ?: return
        if (bitmap != null) planFile(id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (info == null) planFile(id).delete()
        writeMeta(m.copy(plan = info))
    }

    // ---- interno

    private fun idOf(t: Long) = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(t))

    private fun writeMeta(m: SavedMeta) {
        val o = JSONObject()
            .put("name", m.name).put("startedAt", m.startedAt).put("durationMs", m.durationMs)
            .put("distanceM", m.distanceM.toDouble()).put("linkCount", m.linkCount).put("scanCount", m.scanCount)
            .put("apCount", m.apCount).put("avgRssi", m.avgRssi ?: JSONObject.NULL)
        m.plan?.let { p ->
            o.put("plan", JSONObject().put("file", p.file).put("x", p.x.toDouble()).put("y", p.y.toDouble())
                .put("s", p.s.toDouble()).put("r", p.r.toDouble()).put("alpha", p.alpha.toDouble()))
        }
        File(dir, "${m.id}.json").writeText(o.toString(2))
    }

    private fun readMeta(id: String): SavedMeta? {
        val f = File(dir, "$id.json").takeIf { it.exists() } ?: return null
        val o = JSONObject(f.readText())
        val plan = o.optJSONObject("plan")?.let { p ->
            PlanInfo(p.getString("file"), p.getDouble("x").toFloat(), p.getDouble("y").toFloat(), p.getDouble("s").toFloat(),
                p.getDouble("r").toFloat(), p.optDouble("alpha", 0.55).toFloat())
        }
        return SavedMeta(
            id, o.getString("name"), o.getLong("startedAt"), o.getLong("durationMs"), o.getDouble("distanceM").toFloat(),
            o.getInt("linkCount"), o.getInt("scanCount"), o.getInt("apCount"), if (o.isNull("avgRssi")) null else o.getInt("avgRssi"),
            plan,
        )
    }

    /** I rilievi salvati dalle versioni precedenti (files/sessioni/rilievo_*.csv) entrano nell'archivio. */
    private fun migrateLegacy() {
        legacy.listFiles { f -> f.name.startsWith("rilievo_") && f.extension == "csv" }.orEmpty().forEach { old ->
            val id = old.nameWithoutExtension.removePrefix("rilievo_")
            val dest = File(dir, "$id.csv")
            if (!dest.exists()) runCatching {
                old.copyTo(dest)
                val t = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).parse(id)?.time ?: 0L
                writeMeta(parse(dest, id, defaultName(t), t).meta)
            }
            old.delete()
        }
    }

    /** Legge il CSV guardando i nomi delle colonne, così funziona anche con i formati precedenti. */
    private fun parse(csv: File, id: String, name: String, startedAtHint: Long): SavedSurvey {
        val lines = csv.readLines()
        val head = splitCsv(lines.firstOrNull() ?: "")
        val ix = head.withIndex().associate { it.value to it.index }
        val path = ArrayList<PathPoint>(); val link = ArrayList<PosLink>()
        val scan = ArrayList<PosScan>(); val rtt = ArrayList<PosRtt>()
        val lat = ArrayList<PosLatency>(); val spd = ArrayList<PosSpeed>(); val marks = ArrayList<PosMark>()
        val walls = ArrayList<PosWall>()
        for (line in lines.drop(1)) {
            if (line.isBlank()) continue
            val c = splitCsv(line)
            fun s(k: String) = ix[k]?.let { c.getOrNull(it) } ?: ""
            fun i(k: String) = s(k).toIntOrNull() ?: 0
            fun f(k: String) = s(k).toFloatOrNull()
            val t = s("timestamp_ms").toLongOrNull() ?: continue
            val x = f("x_m") ?: continue; val y = f("y_m") ?: continue
            when (s("tipo")) {
                "percorso" -> path += PathPoint(t, x, y, sourceOf(s("fonte_pos")), i("piano"))
                "connesso" -> link += PosLink(t, x, y, i("rssi_dbm"), s("bssid"), s("ssid"), i("freq_mhz"), i("velocita_mbps"))
                "scansione" -> scan += PosScan(t, x, y, s("bssid"), s("ssid"), i("rssi_dbm"), i("freq_mhz"),
                    i("larghezza_mhz").takeIf { it > 0 } ?: 20, s("standard"), s("sicurezza"), i("centro_mhz").takeIf { it > 0 } ?: i("freq_mhz"))
                "rtt" -> f("dist_m")?.let { rtt += PosRtt(t, x, y, s("bssid"), it) }
                "latenza" -> lat += PosLatency(t, x, y, f("latenza_gw_ms"), f("latenza_net_ms"))
                "velocita" -> f("download_mbps")?.let { spd += PosSpeed(t, x, y, it) }
                "ap" -> marks += PosMark(t, x, y, s("bssid"), s("ssid"))
                "muro" -> { val x2 = f("x2_m"); val y2 = f("y2_m"); if (x2 != null && y2 != null) walls += PosWall(x, y, x2, y2) }
            }
        }
        path.sortBy { it.t }; link.sortBy { it.t }; scan.sortBy { it.t }
        val start = path.firstOrNull()?.t ?: startedAtHint
        val end = listOfNotNull(path.lastOrNull()?.t, link.lastOrNull()?.t, scan.lastOrNull()?.t).maxOrNull() ?: start
        // distanza senza contare i salti tra una sessione e la sua ripresa
        val dist = path.zipWithNext { a, b -> if (b.t - a.t > GAP_MS) 0f else hypot(b.x - a.x, b.y - a.y) }.sum()
        val active = path.zipWithNext { a, b -> (b.t - a.t).takeIf { it <= GAP_MS } ?: 0L }.sum().takeIf { it > 0 } ?: (end - start)
        val meta = SavedMeta(
            id, name, if (startedAtHint > 0) startedAtHint else start, active, dist, link.size, scan.size,
            scan.map { it.bssid }.toSet().size, if (link.isEmpty()) null else link.map { it.rssi }.average().toInt(),
        )
        return SavedSurvey(meta, path, link, scan, rtt, lat, spd, marks, csv, walls)
    }

    private fun sourceOf(s: String) = when (s) {
        "ar" -> PosSource.AR; "steps" -> PosSource.STEPS; "manual" -> PosSource.MANUAL
        else -> PosSource.entries.firstOrNull { it.name.equals(s, true) } ?: PosSource.STEPS
    }

    companion object {
        /** Oltre questa pausa tra due punti del percorso, è una ripresa: non si disegna la linea tra i due. */
        const val GAP_MS = 10_000L
    }
}

/** Divide una riga CSV rispettando le virgolette. */
fun splitCsv(line: String): List<String> {
    val out = ArrayList<String>(); val sb = StringBuilder(); var q = false; var i = 0
    while (i < line.length) {
        val ch = line[i]
        when {
            q && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
            ch == '"' -> q = !q
            ch == ',' && !q -> { out += sb.toString(); sb.clear() }
            else -> sb.append(ch)
        }
        i++
    }
    out += sb.toString()
    return out
}
