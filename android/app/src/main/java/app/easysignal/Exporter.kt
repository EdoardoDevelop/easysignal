package app.easysignal

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Esporta un rilievo salvato in CSV, JPG (mappa) o PDF (rapporto completo) e prepara la condivisione. */
class Exporter(private val context: Context) {
    private val dir = File(context.cacheDir, "export").apply { mkdirs() }

    private fun baseName(s: SavedSurvey) =
        s.meta.name.replace(Regex("[^A-Za-z0-9À-ÿ _.-]"), "").trim().replace(' ', '_').ifEmpty { s.meta.id }

    fun csv(s: SavedSurvey): File = File(dir, baseName(s) + ".csv").also { s.csvFile.copyTo(it, overwrite = true) }

    fun jpg(s: SavedSurvey, src: HeatSource, plan: Pair<Bitmap, PlanInfo>? = null): File {
        val heat = NativeCore.heatmap(heatPoints(s, src))
        val bmp = ReportRenderer.map(s, heat, 2160, s.meta.name, subtitle(s) + " · " + sourceLabel(s, src), legend = true,
            scale = src.scale, plan = plan, pins = WifiAnalysis.pins(s, src)).bitmap
        val f = File(dir, baseName(s) + ".jpg")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return f
    }

    fun pdf(s: SavedSurvey, plan: Pair<Bitmap, PlanInfo>? = null): File {
        val doc = PdfDocument()
        val pw = 595; val ph = 842; val m = 36f          // A4 in punti
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var c: Canvas? = null
        var y = 0f
        fun p(size: Float, color: Int = 0xFF111827.toInt(), bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color; typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val grey = 0xFF6B7280.toInt()
        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, pageNo).create())
            c = page!!.canvas
            c!!.drawText("EasySignal · ${s.meta.name}", m, 22f, p(8f, grey))
            c!!.drawText("pagina $pageNo", pw - m, 22f, p(8f, grey).apply { textAlign = Paint.Align.RIGHT })
            y = m + 8f
        }
        fun need(h: Float) { if (c == null || y + h > ph - m) newPage() }
        fun text(t: String, size: Float = 10f, bold: Boolean = false, color: Int = 0xFF111827.toInt(), gap: Float = 4f) {
            need(size + gap); c!!.drawText(t, m, y + size, p(size, color, bold)); y += size + gap
        }
        fun image(b: Bitmap, maxH: Float = ph - 2 * m) {
            val w = pw - 2 * m
            var h = w * b.height / b.width
            var ww = w
            val limit = maxH - 6f
            if (h > limit) { h = limit; ww = h * b.width / b.height }
            need(h + 6f)
            c!!.drawBitmap(b, null, RectF(m, y, m + ww, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
            y += h + 6f
        }

        val aps = WifiAnalysis.aps(s)
        val links = WifiAnalysis.links(s)
        // ---- pagina 1: riassunto e mappa
        newPage()
        text(s.meta.name, 20f, bold = true, gap = 6f)
        text(subtitle(s), 10f, color = grey, gap = 10f)
        text("Rete connessa (misura continua)", 12f, bold = true)
        if (links.isEmpty()) text("Nessuna misura della rete connessa.", 9f, color = grey)
        for (l in links) text("${l.ssid} · ${l.bssid} · ${l.band} canale ${l.channel} · segnale ${l.rssiMin}/${l.rssiAvg}/${l.rssiMax} dBm (min/media/max)" +
            if (l.speedAvg > 0) " · ${l.speedMin}–${l.speedMax} Mbps" else "", 8.5f)
        val q = WifiAnalysis.quality(s.link.map { it.rssi })
        if (q.total > 0) text(WifiAnalysis.QUALITY_LABELS.zip(listOf(q.excellent, q.good, q.fair, q.poor))
            .joinToString("   ") { (lab, v) -> "$lab: ${(v * 100).toInt()}%" }, 8.5f, gap = 4f)
        val roam = WifiAnalysis.roamingCount(s)
        if (roam > 0) text("Passaggi tra AP (roaming): $roam", 8.5f)
        fun st(label: String, v: List<Float>, unit: String) = WifiAnalysis.stat(v)?.let {
            text("$label: min ${"%.0f".format(it.min)} · mediana ${"%.0f".format(it.median)} · max ${"%.0f".format(it.max)} $unit (${it.n} misure)", 8.5f)
        }
        st("Latenza verso il router", s.latency.mapNotNull { it.gatewayMs }, "ms")
        st("Latenza verso internet", s.latency.mapNotNull { it.internetMs }, "ms")
        st("Velocità di download", s.speed.map { it.mbps }, "Mbit/s")
        val lost = s.latency.count { it.gatewayMs == null }
        if (lost > 0) text("Ping al router senza risposta: $lost su ${s.latency.size}", 8.5f)
        y += 6f
        val heat = NativeCore.heatmap(heatPoints(s, HeatSource.Connected))
        image(ReportRenderer.map(s, heat, 1600, legend = true, plan = plan, pins = WifiAnalysis.pins(s)).bitmap, maxH = ph - y - m)
        // mappe di latenza e velocità, se misurate
        val extra = listOf(HeatSource.LatencyGateway to "Latenza verso il router", HeatSource.Download to "Velocità di download")
            .filter { sourceValues(s, it.first).size >= 3 }
        for ((src, label) in extra) {
            newPage()
            text(label, 16f, bold = true, gap = 8f)
            val hg = NativeCore.heatmap(heatPoints(s, src))
            image(ReportRenderer.map(s, hg, 1600, legend = true, scale = src.scale, plan = plan, pins = WifiAnalysis.pins(s),
                dots = sourceValues(s, src).map { (x, yy, v) -> Triple(x, yy, src.scale.toPseudo(v)) }).bitmap, maxH = ph - y - m)
        }

        // ---- canali
        newPage()
        text("Canali", 16f, bold = true, gap = 8f)
        for (band in ReportRenderer.bandsOf(aps)) image(ReportRenderer.channels(aps, band, 1600), maxH = 230f)
        for (a in WifiAnalysis.advice(aps)) text("${a.band}: ${a.text}", 9f)

        // ---- elenco AP
        newPage()
        text("Reti Wi-Fi trovate (scansione ambiente): ${aps.size} AP", 16f, bold = true, gap = 8f)
        val cols = floatArrayOf(0f, 120f, 210f, 265f, 300f, 365f, 440f)
        val heads = listOf("SSID", "BSSID", "Canale", "Largh.", "Standard", "Sicurezza", "Max/Media/Min · n")
        fun row(vals: List<String>, bold: Boolean = false, color: Int = 0xFF111827.toInt()) {
            need(12f)
            val pp = p(7f, color, bold)
            vals.forEachIndexed { i, v -> c!!.drawText(v, m + cols[i], y + 8f, pp) }
            y += 12f
        }
        for (band in listOf("2,4 GHz", "5 GHz", "6 GHz")) {
            val list = aps.filter { it.band == band }
            if (list.isEmpty()) continue
            y += 4f; text("$band · ${list.size} AP", 11f, bold = true); row(heads, bold = true, color = grey)
            for (a in list) row(listOf(
                (if (a.connected) "● " else "") + a.ssid.take(22), a.bssid, "${a.channel}", "${a.widthMhz} MHz",
                a.standard.ifEmpty { "–" }.take(14), a.security.ifEmpty { "–" }.take(16), "${a.rssiMax}/${a.rssiAvg}/${a.rssiMin} · ${a.count}",
            ))
        }
        if (s.marks.isNotEmpty()) {
            y += 6f; text("Posizione degli AP segnata", 11f, bold = true)
            for (mk in s.marks) text("${mk.ssid.ifBlank { "–" }} · ${mk.bssid} · x %.1f m, y %.1f m".format(mk.x, mk.y), 8.5f)
        }
        if (s.rtt.isNotEmpty()) {
            y += 6f; text("Distanze Wi-Fi RTT", 11f, bold = true)
            for ((b, l) in s.rtt.groupBy { it.bssid }) text("$b: ${"%.1f".format(l.minOf { it.distanceM })}–${"%.1f".format(l.maxOf { it.distanceM })} m · ${l.size} misure", 8.5f)
        }
        y += 8f
        text("● = AP a cui era connesso il telefono. Max/Media/Min in dBm, n = numero di rilevazioni.", 7.5f, color = grey)

        page?.let { doc.finishPage(it) }
        val f = File(dir, baseName(s) + ".pdf")
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
        return f
    }

    fun shareIntent(f: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        val mime = when (f.extension) { "pdf" -> "application/pdf"; "jpg" -> "image/jpeg"; else -> "text/csv" }
        return Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, f.nameWithoutExtension)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Esporta ${f.extension.uppercase()}")
    }

    companion object {
        fun subtitle(s: SavedSurvey): String {
            val d = SimpleDateFormat("d MMMM yyyy, HH:mm", Locale.ITALIAN).format(Date(s.meta.startedAt))
            val min = s.meta.durationMs / 60000; val sec = s.meta.durationMs / 1000 % 60
            return "$d · ${min} min ${sec} s · %.1f m percorsi · ${s.meta.apCount} AP".format(s.meta.distanceM)
        }

        fun sourceLabel(s: SavedSurvey, src: HeatSource) = when (src) {
            HeatSource.Connected -> "rete connessa" + (s.link.lastOrNull()?.let { " (${it.ssid})" } ?: "")
            HeatSource.LinkRate -> "velocità di collegamento"
            HeatSource.LatencyGateway -> "latenza verso il router"
            HeatSource.LatencyInternet -> "latenza verso internet"
            HeatSource.Download -> "velocità di download"
            is HeatSource.Ap -> src.label
        }
    }
}
