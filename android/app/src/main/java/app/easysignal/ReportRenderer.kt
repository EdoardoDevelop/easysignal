package app.easysignal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import app.easysignal.position.PosSource
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Scala di colori di una grandezza: il valore viene portato su −90…−30 ("pseudo-dBm") così
 * la stessa tavolozza e lo stesso calcolo della mappa di calore valgono per tutto.
 */
data class HeatScale(val unit: String, val lo: Float, val hi: Float, val log: Boolean, val higherBetter: Boolean) {
    fun toPseudo(v: Float): Float {
        val a = if (log) kotlin.math.ln(lo) else lo; val b = if (log) kotlin.math.ln(hi) else hi
        val x = if (log) kotlin.math.ln(v.coerceAtLeast(0.01f)) else v
        val q = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return -90f + 60f * (if (higherBetter) q else 1f - q)
    }
    fun fromPseudo(p: Float): Float {
        val q0 = (p + 90f) / 60f; val q = if (higherBetter) q0 else 1f - q0
        return if (log) kotlin.math.exp(kotlin.math.ln(lo) + q * (kotlin.math.ln(hi) - kotlin.math.ln(lo))) else lo + q * (hi - lo)
    }
    /** Etichette in corrispondenza dei colori della scala. */
    fun labels(): List<String> = HEAT_STOPS.map { p -> val v = fromPseudo(p); if (unit == "dBm") "${p.toInt()}" else if (v >= 10) "%.0f".format(v) else "%.1f".format(v) }

    companion object {
        val SIGNAL = HeatScale("dBm", -90f, -30f, false, true)
        val LINK_RATE = HeatScale("Mbit/s", 6f, 1200f, true, true)
        val LATENCY = HeatScale("ms", 2f, 200f, true, false)
        val DOWNLOAD = HeatScale("Mbit/s", 2f, 500f, true, true)
    }
}

/** Da quali misure fare la mappa di calore. */
sealed class HeatSource(val scale: HeatScale) {
    data object Connected : HeatSource(HeatScale.SIGNAL)
    data object LinkRate : HeatSource(HeatScale.LINK_RATE)
    data object LatencyGateway : HeatSource(HeatScale.LATENCY)
    data object LatencyInternet : HeatSource(HeatScale.LATENCY)
    data object Download : HeatSource(HeatScale.DOWNLOAD)
    data class Ap(val bssid: String, val label: String) : HeatSource(HeatScale.SIGNAL)
}

/** Misure della sorgente come (x, y, valore reale). */
fun sourceValues(s: SavedSurvey, src: HeatSource): List<Triple<Float, Float, Float>> = when (src) {
    HeatSource.Connected -> s.link.map { Triple(it.x, it.y, it.rssi.toFloat()) }
    HeatSource.LinkRate -> s.link.filter { it.speedMbps > 0 }.map { Triple(it.x, it.y, it.speedMbps.toFloat()) }
    HeatSource.LatencyGateway -> s.latency.mapNotNull { l -> l.gatewayMs?.let { Triple(l.x, l.y, it) } }
    HeatSource.LatencyInternet -> s.latency.mapNotNull { l -> l.internetMs?.let { Triple(l.x, l.y, it) } }
    HeatSource.Download -> s.speed.map { Triple(it.x, it.y, it.mbps) }
    is HeatSource.Ap -> s.scan.filter { it.bssid == src.bssid }.map { Triple(it.x, it.y, it.rssi.toFloat()) }
}

/** Punti per la mappa di calore, già portati sulla scala comune. */
fun heatPoints(s: SavedSurvey, src: HeatSource): List<Triple<Float, Float, Float>> =
    sourceValues(s, src).map { (x, y, v) -> Triple(x, y, src.scale.toPseudo(v)) }

/** Trasformazione metri → pixel di una mappa disegnata. */
data class MapRender(val bitmap: Bitmap, val minX: Float, val minY: Float, val k: Float, val ox: Float, val top: Float) {
    fun toPx(x: Float, y: Float) = android.graphics.PointF(ox + (x - minX) * k, top + (y - minY) * k)
    fun toMeters(px: Float, py: Float) = android.graphics.PointF((px - ox) / k + minX, (py - top) / k + minY)
}

/** Un AP sulla mappa: segnato dall'utente o stimato dalle misure. */
data class ApPin(val x: Float, val y: Float, val label: String, val estimated: Boolean)

/**
 * Disegna mappa e grafici dei canali su Bitmap con android.graphics:
 * la stessa immagine si vede nell'app e finisce in JPG e PDF.
 */
object ReportRenderer {
    const val BG = 0xFFEDF2F5.toInt()      // sfondo
    private const val LINE = 0xFFD0D9E0.toInt()
    private const val INK = 0xFF3F4E59.toInt()
    private const val MUTED = 0xFF576773.toInt()
    private const val STEPS = 0xFF7C3AED.toInt()     // tratti con i soli passi
    private const val PIN = 0xFF0369A1.toInt()       // AP
    private const val ROOM_FLOOR = 0xB3FFFFFF.toInt()  // pavimento visto: bianco
    private const val ROOM_EDGE = 0xB34A5A66.toInt()   // contorno degli ambienti
    private const val ROOM_OBST = 0x664A5A66.toInt()   // ostacoli (mobili, pareti viste)

    /**
     * Disegna la scansione degli ambienti (già pulita): pavimento, ostacoli e contorno.
     * [k] = pixel per metro, [sx]/[sy] da metri a pixel, [u] = unità per gli spessori.
     */
    fun drawRooms(c: Canvas, r: RoomCells, k: Float, sx: (Float) -> Float, sy: (Float) -> Float, u: Float, fillFloor: Boolean = true) {
        if (r.isEmpty) return
        val cell = RoomCells.CELL
        val fill = Paint().apply { color = ROOM_FLOOR }
        // con la mappa di calore sotto si disegnano solo contorno e ostacoli, per non sbiadirne i colori
        // un rettangolo per casella, con i bordi arrotondati al pixel: le caselle vicine si toccano senza sovrapporsi
        if (fillFloor) for (key in r.floor) {
            val x = RoomCells.ci(key) * cell; val y = RoomCells.cj(key) * cell
            c.drawRect(Math.round(sx(x)).toFloat(), Math.round(sy(y)).toFloat(), Math.round(sx(x + cell)).toFloat(), Math.round(sy(y + cell)).toFloat(), fill)
        }
        val ob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ROOM_OBST }
        val rad = maxOf(1.5f * u, cell * k * 0.35f)
        for (key in r.obstacles) {
            val x = (RoomCells.ci(key) + 0.5f) * cell; val y = (RoomCells.cj(key) + 0.5f) * cell
            c.drawCircle(sx(x), sy(y), rad, ob)
        }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ROOM_EDGE; strokeWidth = maxOf(2f * u, 1.5f); strokeCap = Paint.Cap.SQUARE }
        for (l in r.outline()) c.drawLine(sx(l[0]), sy(l[1]), sx(l[2]), sy(l[3]), edge)
    }

    private fun paint(color: Int, size: Float = 0f, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; textSize = size
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /**
     * Mappa del rilievo: griglia di 1 m, pianta (se c'è), mappa di calore (se [heat] non è null),
     * percorso, punti di misura, AP. [title] in alto e legenda in basso se richiesti (per JPG/PDF).
     */
    fun map(
        s: SavedSurvey, heat: HeatGrid?, widthPx: Int, title: String? = null, subtitle: String? = null,
        legend: Boolean = heat != null, scale: HeatScale = HeatScale.SIGNAL,
        plan: Pair<Bitmap, PlanInfo>? = null, pins: List<ApPin> = emptyList(), dots: List<Triple<Float, Float, Float>>? = null,
    ): MapRender {
        val rooms = s.rooms.cleaned(s.path)
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        s.path.forEach { xs += it.x; ys += it.y }; s.link.forEach { xs += it.x; ys += it.y }; s.scan.forEach { xs += it.x; ys += it.y }
        pins.forEach { xs += it.x; ys += it.y }
        rooms.bounds()?.let { b -> xs += b[0]; xs += b[2]; ys += b[1]; ys += b[3] }
        plan?.let { (b, p) -> planCorners(b, p).forEach { xs += it.first; ys += it.second } }
        var minX = (xs.minOrNull() ?: 0f) - 1.5f; var maxX = (xs.maxOrNull() ?: 0f) + 1.5f
        var minY = (ys.minOrNull() ?: 0f) - 1.5f; var maxY = (ys.maxOrNull() ?: 0f) + 1.5f
        if (maxX - minX < 4f) { val c = (minX + maxX) / 2; minX = c - 2; maxX = c + 2 }
        if (maxY - minY < 4f) { val c = (minY + maxY) / 2; minY = c - 2; maxY = c + 2 }
        val pad = widthPx * 0.04f
        val top = if (title != null) widthPx * 0.13f else pad
        val bottom = if (legend) widthPx * 0.12f else pad
        var k = (widthPx - 2 * pad) / (maxX - minX)
        val maxMapH = widthPx * 1.5f
        if ((maxY - minY) * k > maxMapH) k = maxMapH / (maxY - minY)
        val mapW = (maxX - minX) * k; val mapH = (maxY - minY) * k
        val ox = (widthPx - mapW) / 2
        val h = (top + mapH + bottom).toInt()
        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(BG)
        fun sx(x: Float) = ox + (x - minX) * k
        fun sy(y: Float) = top + (y - minY) * k
        val u = widthPx / 1080f   // unità di misura per spessori e testi

        if (title != null) {
            c.drawText(title, pad, top * 0.45f, paint(INK, 44f * u, true))
            subtitle?.let { c.drawText(it, pad, top * 0.8f, paint(MUTED, 28f * u)) }
        }
        // griglia 1 m
        val grid = paint(LINE).apply { strokeWidth = 1.5f * u }
        for (gx in ceil(minX).toInt()..floor(maxX).toInt()) c.drawLine(sx(gx.toFloat()), top, sx(gx.toFloat()), top + mapH, grid)
        for (gy in ceil(minY).toInt()..floor(maxY).toInt()) c.drawLine(ox, sy(gy.toFloat()), ox + mapW, sy(gy.toFloat()), grid)
        // pianta
        plan?.let { (pb, p) ->
            c.save()
            c.clipRect(ox, top, ox + mapW, top + mapH)
            c.translate(sx(p.x), sy(p.y))
            c.rotate(Math.toDegrees(p.r.toDouble()).toFloat())
            c.scale(p.s * k, p.s * k)
            c.drawBitmap(pb, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (p.alpha * 255).toInt() })
            c.restore()
        }
        // mappa di calore
        if (heat != null && heat.cols > 0 && heat.rows > 0) {
            val a = if (plan != null) 0xB0 else 0xDD
            val px = IntArray(heat.cols * heat.rows) { i -> val v = heat.values[i]; if (v.isNaN()) 0 else (heatColor(v) and 0x00FFFFFF) or (a shl 24) }
            val hb = Bitmap.createBitmap(px, heat.cols, heat.rows, Bitmap.Config.ARGB_8888)
            val dst = RectF(sx(heat.x0), sy(heat.y0), sx(heat.x0 + heat.cols * heat.cell), sy(heat.y0 + heat.rows * heat.cell))
            c.drawBitmap(hb, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        // scansione degli ambienti: la forma del pavimento visto dall'AR
        drawRooms(c, rooms, k, { sx(it) }, { sy(it) }, u, fillFloor = heat == null)
        // percorso: ardesia con AR, viola con i soli passi; nessuna linea tra un rilievo e la sua ripresa
        val pp = paint(INK).apply { style = Paint.Style.STROKE; strokeWidth = 4f * u; strokeCap = Paint.Cap.ROUND; alpha = 200 }
        val py = paint(STEPS).apply { style = Paint.Style.STROKE; strokeWidth = 4f * u; strokeCap = Paint.Cap.ROUND; alpha = 220 }
        s.path.zipWithNext { a, b ->
            if (b.t - a.t <= SurveyStore.GAP_MS) c.drawLine(sx(a.x), sy(a.y), sx(b.x), sy(b.y), if (b.source == PosSource.STEPS) py else pp)
        }
        // punti di misura (senza mappa di calore)
        if (heat == null) (dots ?: s.link.map { Triple(it.x, it.y, it.rssi.toFloat()) }).forEach { (x, y, v) ->
            c.drawCircle(sx(x), sy(y), 7f * u, paint(heatColor(v)))
        }
        // partenza e arrivo
        s.path.firstOrNull()?.let { c.drawRect(sx(it.x) - 9 * u, sy(it.y) - 9 * u, sx(it.x) + 9 * u, sy(it.y) + 9 * u, paint(INK)) }
        s.path.lastOrNull()?.let {
            c.drawCircle(sx(it.x), sy(it.y), 11f * u, paint(INK))
            c.drawCircle(sx(it.x), sy(it.y), 11f * u, paint(BG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * u })
        }
        // AP: pieni se segnati, tratteggiati se stimati
        for (pin in pins) {
            val x = sx(pin.x); val y = sy(pin.y)
            if (pin.estimated) {
                c.drawCircle(x, y, 22f * u, paint(PIN).apply {
                    style = Paint.Style.STROKE; strokeWidth = 4f * u; pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f * u, 8f * u), 0f)
                })
                c.drawCircle(x, y, 5f * u, paint(PIN))
            } else {
                c.drawCircle(x, y, 17f * u, paint(PIN))
                c.drawCircle(x, y, 17f * u, paint(BG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * u })
                c.drawCircle(x, y, 5f * u, paint(BG))
            }
            val tp = paint(PIN, 24f * u, !pin.estimated).apply { textAlign = Paint.Align.CENTER }
            val txt = (if (pin.estimated) "≈ " else "") + pin.label.take(20)
            val tw = tp.measureText(txt)
            c.drawRect(x - tw / 2 - 4 * u, y - 52 * u, x + tw / 2 + 4 * u, y - 26 * u, paint(BG).apply { alpha = 190 })
            c.drawText(txt, x, y - 32 * u, tp)
        }
        // scala
        val sb = paint(MUTED).apply { strokeWidth = 4f * u }
        c.drawLine(ox + 12 * u, top + mapH - 16 * u, ox + 12 * u + k, top + mapH - 16 * u, sb)
        c.drawText("1 m", ox + 18 * u + k, top + mapH - 8 * u, paint(MUTED, 24f * u))

        if (legend) {
            val ly = top + mapH + bottom * 0.3f
            val lw = widthPx - 2 * pad
            val g = paint(0).apply { shader = LinearGradient(pad, 0f, pad + lw, 0f, HEAT_COLORS, null, Shader.TileMode.CLAMP) }
            c.drawRoundRect(RectF(pad, ly, pad + lw, ly + 18 * u), 9 * u, 9 * u, g)
            val lp = paint(MUTED, 24f * u)
            for ((i, v) in scale.labels().withIndex()) {
                val x = pad + lw * i / (HEAT_STOPS.size - 1)
                lp.textAlign = when (i) { 0 -> Paint.Align.LEFT; HEAT_STOPS.lastIndex -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
                c.drawText(v, x, ly + 48 * u, lp)
            }
            lp.textAlign = Paint.Align.LEFT
            c.drawText("${scale.unit} · vuoto = non misurato · viola = tratto stimato con i passi", pad, ly + 80 * u, lp)
        }
        return MapRender(bmp, minX, minY, k, ox, top)
    }

    /** I quattro angoli della pianta, in metri. */
    fun planCorners(b: Bitmap, p: PlanInfo): List<Pair<Float, Float>> {
        val cs = kotlin.math.cos(p.r); val sn = kotlin.math.sin(p.r)
        return listOf(0f to 0f, b.width.toFloat() to 0f, 0f to b.height.toFloat(), b.width.toFloat() to b.height.toFloat()).map { (u, v) ->
            (p.x + p.s * (u * cs - v * sn)) to (p.y + p.s * (u * sn + v * cs))
        }
    }

    /** Grafico dei canali di una banda: ogni AP è una "collina" larga quanto il suo canale, alta quanto il segnale. */
    fun channels(aps: List<ApSummary>, band: String, widthPx: Int): Bitmap {
        val list = aps.filter { it.band == band }
        val (fLo, fHi, ticks) = when (band) {
            "2,4 GHz" -> Triple(2400, 2495, (1..13).map { it to 2407 + it * 5 })
            "5 GHz" -> Triple(5160, 5845, (listOf(36, 44, 52, 60) + listOf(100, 108, 116, 124, 132, 140) + listOf(149, 157, 165)).map { it to 5000 + it * 5 })
            else -> Triple(5945, 7125, (1..233 step 32).map { it to 5950 + it * 5 })
        }
        val u = widthPx / 1080f
        val h = (520 * u).toInt()
        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(BG)
        val l = 80 * u; val r = widthPx - 24 * u; val t = 56 * u; val b = h - 64 * u
        fun fx(f: Int) = l + (f - fLo).toFloat() / (fHi - fLo) * (r - l)
        fun dy(dbm: Int) = b - ((dbm.coerceIn(-100, -20) + 100) / 80f) * (b - t)
        c.drawText(band, l, 38 * u, paint(INK, 32f * u, true))
        c.drawText("${list.size} AP", r, 38 * u, paint(MUTED, 26f * u).apply { textAlign = Paint.Align.RIGHT })
        // assi
        val gp = paint(LINE).apply { strokeWidth = 1.5f * u }
        val lab = paint(MUTED, 22f * u)
        for (d in -90..-30 step 20) { c.drawLine(l, dy(d), r, dy(d), gp); c.drawText("$d", 8 * u, dy(d) + 8 * u, lab) }
        lab.textAlign = Paint.Align.CENTER
        for ((ch, f) in ticks) c.drawText("$ch", fx(f), b + 34 * u, lab)
        c.drawLine(l, b, r, b, paint(MUTED).apply { strokeWidth = 2f * u })
        // AP: dal più debole al più forte, così i forti restano sopra
        val palette = intArrayOf(0xFF0284C7.toInt(), 0xFF7C3AED.toInt(), 0xFFDB2777.toInt(), 0xFF059669.toInt(),
            0xFFC2410C.toInt(), 0xFF2563EB.toInt(), 0xFF8A5A06.toInt(), 0xFFA21CAF.toInt())
        val labeled = list.sortedByDescending { it.rssiMax }.take(6).map { it.bssid }.toSet()
        val placed = ArrayList<RectF>()   // etichette già scritte, per non sovrapporle
        val labels = ArrayList<Triple<String, Float, Float>>()
        for (ap in list.sortedBy { it.rssiMax }) {
            val col = if (ap.connected) INK else palette[(ap.ssid.hashCode() and 0x7fffffff) % palette.size]
            val x0 = fx(ap.centerMhz - ap.widthMhz / 2); val x1 = fx(ap.centerMhz + ap.widthMhz / 2)
            val top = dy(ap.rssiMax); val edge = (x1 - x0) * 0.12f
            // una cubica con i due punti di controllo alla stessa altezza arriva al 75% di essi:
            // li alzo di 4/3 così la cima della collina sta esattamente sul segnale massimo
            val ctrl = b - (b - top) * 4f / 3f
            val path = Path().apply { moveTo(x0, b); cubicTo(x0 + edge, ctrl, x1 - edge, ctrl, x1, b) }
            c.drawPath(path, paint(col).apply { alpha = 50 })
            c.drawPath(path, paint(col).apply { style = Paint.Style.STROKE; strokeWidth = (if (ap.connected) 4f else 2.5f) * u })
            if (ap.bssid in labeled) labels += Triple((if (ap.connected) "● " else "") + ap.ssid.take(16), (x0 + x1) / 2, top)
        }
        // etichette dalla più forte: ognuna sopra la sua collina, spostata in alto se si sovrappone a un'altra
        for ((txt, cx, top) in labels.sortedBy { it.third }) {
            val ap = list.first { (if (it.connected) "● " else "") + it.ssid.take(16) == txt }
            val col = if (ap.connected) INK else palette[(ap.ssid.hashCode() and 0x7fffffff) % palette.size]
            val tp = paint(col, 22f * u, ap.connected).apply { textAlign = Paint.Align.CENTER }
            val w = tp.measureText(txt); val hh = 26f * u
            val x = cx.coerceIn(l + w / 2, r - w / 2)
            var y = max(t + hh, top - 10 * u)
            var rect = RectF(x - w / 2, y - hh, x + w / 2, y + 4 * u)
            var tries = 0
            while (placed.any { RectF.intersects(it, rect) } && tries < 12) {
                y -= hh; tries++
                if (y < hh) { y = top - 10 * u + hh * tries; }
                rect = RectF(x - w / 2, y - hh, x + w / 2, y + 4 * u)
            }
            placed += rect
            c.drawRect(rect, paint(BG).apply { alpha = 170 })
            c.drawText(txt, x, y, tp)
        }
        if (list.isEmpty()) c.drawText("Nessun AP in questa banda", (l + r) / 2, (t + b) / 2,
            paint(MUTED, 28f * u).apply { textAlign = Paint.Align.CENTER })
        return bmp
    }

    fun bandsOf(aps: List<ApSummary>) = listOf("2,4 GHz", "5 GHz", "6 GHz").filter { b -> aps.any { it.band == b } }

    @Suppress("unused") private fun clamp(v: Float, a: Float, b: Float) = min(max(v, a), b)
}
