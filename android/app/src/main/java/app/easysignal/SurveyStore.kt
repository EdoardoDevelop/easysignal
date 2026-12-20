package app.easysignal

import android.content.Context
import app.easysignal.position.PathPoint
import app.easysignal.position.PosSource
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot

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
)

data class PosLink(val t: Long, val x: Float, val y: Float, val rssi: Int, val bssid: String, val ssid: String, val freq: Int, val speedMbps: Int)
data class PosScan(
    val t: Long, val x: Float, val y: Float, val bssid: String, val ssid: String, val rssi: Int, val freq: Int,
    val widthMhz: Int, val standard: String, val security: String, val centerMhz: Int,
)
data class PosRtt(val t: Long, val x: Float, val y: Float, val bssid: String, val distanceM: Float)

/** Un rilievo caricato dal disco, con le posizioni già calcolate. */
data class SavedSurvey(
    val meta: SavedMeta,
    val path: List<PathPoint>,
    val link: List<PosLink>,
    val scan: List<PosScan>,
    val rtt: List<PosRtt>,
    val csvFile: File,
)

/**
 * Archivio dei rilievi in files/rilievi: per ognuno <id>.csv (i dati) e <id>.json (nome e riassunto).
 * L'id è l'ora di inizio (yyyyMMdd_HHmmss); il nome si può cambiare senza toccare i dati.
 */
class SurveyStore(context: Context) {
    private val dir = File(context.filesDir, "rilievi").apply { mkdirs() }
    private val legacy = File(context.filesDir, "sessioni")

    init { migrateLegacy() }

    fun defaultName(startedAt: Long): String =
        "Rilievo " + SimpleDateFormat("d MMM yyyy HH:mm", Locale.ITALIAN).format(Date(startedAt))

    /** Salva il rilievo appena fatto; restituisce l'id. */
    fun save(session: SurveySession, name: String? = null): String {
        val id = idOf(session.startedAt)
        val csv = File(dir, "$id.csv")
        session.writeCsv(csv)
        val loaded = parse(csv, id, name ?: defaultName(session.startedAt), session.startedAt)
        writeMeta(loaded.meta)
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
        return s
    }

    fun rename(id: String, name: String) {
        val m = readMeta(id) ?: load(id)?.meta ?: return
        writeMeta(m.copy(name = name.trim().ifEmpty { m.name }))
    }

    fun delete(id: String) {
        File(dir, "$id.csv").delete(); File(dir, "$id.json").delete()
    }

    // ---- interno

    private fun idOf(t: Long) = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(t))

    private fun writeMeta(m: SavedMeta) {
        val o = JSONObject()
            .put("name", m.name).put("startedAt", m.startedAt).put("durationMs", m.durationMs)
            .put("distanceM", m.distanceM.toDouble()).put("linkCount", m.linkCount).put("scanCount", m.scanCount)
            .put("apCount", m.apCount).put("avgRssi", m.avgRssi ?: JSONObject.NULL)
        File(dir, "${m.id}.json").writeText(o.toString(2))
    }

    private fun readMeta(id: String): SavedMeta? {
        val f = File(dir, "$id.json").takeIf { it.exists() } ?: return null
        val o = JSONObject(f.readText())
        return SavedMeta(
            id, o.getString("name"), o.getLong("startedAt"), o.getLong("durationMs"), o.getDouble("distanceM").toFloat(),
            o.getInt("linkCount"), o.getInt("scanCount"), o.getInt("apCount"), if (o.isNull("avgRssi")) null else o.getInt("avgRssi"),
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
        for (line in lines.drop(1)) {
            if (line.isBlank()) continue
            val c = splitCsv(line)
            fun s(k: String) = ix[k]?.let { c.getOrNull(it) } ?: ""
            fun i(k: String) = s(k).toIntOrNull() ?: 0
            val t = s("timestamp_ms").toLongOrNull() ?: continue
            val x = s("x_m").toFloatOrNull(); val y = s("y_m").toFloatOrNull()
            when (s("tipo")) {
                "percorso" -> if (x != null && y != null) path += PathPoint(t, x, y, sourceOf(s("fonte_pos")), i("piano"))
                "connesso" -> if (x != null && y != null) link += PosLink(t, x, y, i("rssi_dbm"), s("bssid"), s("ssid"), i("freq_mhz"), i("velocita_mbps"))
                "scansione" -> if (x != null && y != null) scan += PosScan(t, x, y, s("bssid"), s("ssid"), i("rssi_dbm"), i("freq_mhz"),
                    i("larghezza_mhz").takeIf { it > 0 } ?: 20, s("standard"), s("sicurezza"), i("centro_mhz").takeIf { it > 0 } ?: i("freq_mhz"))
                "rtt" -> if (x != null && y != null) s("dist_m").toFloatOrNull()?.let { rtt += PosRtt(t, x, y, s("bssid"), it) }
            }
        }
        path.sortBy { it.t }; link.sortBy { it.t }; scan.sortBy { it.t }
        val start = path.firstOrNull()?.t ?: startedAtHint
        val end = listOfNotNull(path.lastOrNull()?.t, link.lastOrNull()?.t, scan.lastOrNull()?.t).maxOrNull() ?: start
        val dist = path.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.sum()
        val meta = SavedMeta(
            id, name, if (startedAtHint > 0) startedAtHint else start, end - start, dist, link.size, scan.size,
            scan.map { it.bssid }.toSet().size, if (link.isEmpty()) null else link.map { it.rssi }.average().toInt(),
        )
        return SavedSurvey(meta, path, link, scan, rtt, csv)
    }

    private fun sourceOf(s: String) = when (s) {
        "ar" -> PosSource.AR; "steps" -> PosSource.STEPS; "manual" -> PosSource.MANUAL
        else -> PosSource.entries.firstOrNull { it.name.equals(s, true) } ?: PosSource.STEPS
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
