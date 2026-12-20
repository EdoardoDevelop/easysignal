package app.easysignal

import kotlin.math.log10
import kotlin.math.pow

/** Riassunto di un AP visto nelle scansioni del rilievo. */
data class ApSummary(
    val bssid: String,
    val ssid: String,
    val freq: Int,
    val centerMhz: Int,
    val channel: Int,
    val band: String,
    val widthMhz: Int,
    val standard: String,
    val security: String,
    val rssiMax: Int,
    val rssiAvg: Int,
    val rssiMin: Int,
    val count: Int,
    val connected: Boolean,
)

/** Riassunto della rete connessa per un singolo AP (BSSID): con il roaming possono essere più d'uno. */
data class LinkSummary(
    val bssid: String,
    val ssid: String,
    val freq: Int,
    val channel: Int,
    val band: String,
    val rssiMax: Int,
    val rssiAvg: Int,
    val rssiMin: Int,
    val speedMax: Int,
    val speedAvg: Int,
    val speedMin: Int,
    val count: Int,
    val durationMs: Long,
)

/** Quota di misure per fascia di qualità. */
data class Quality(val excellent: Float, val good: Float, val fair: Float, val poor: Float, val total: Int)

/** Canale consigliato in una banda, con il motivo. */
data class ChannelAdvice(val band: String, val text: String)

object WifiAnalysis {
    val QUALITY_LABELS = listOf("Ottimo ≥ −60", "Buono −60…−67", "Discreto −67…−75", "Scarso < −75")

    fun quality(rssi: List<Int>): Quality {
        if (rssi.isEmpty()) return Quality(0f, 0f, 0f, 0f, 0)
        val n = rssi.size.toFloat()
        return Quality(
            rssi.count { it >= -60 } / n, rssi.count { it in -67 until -60 } / n,
            rssi.count { it in -75 until -67 } / n, rssi.count { it < -75 } / n, rssi.size,
        )
    }

    fun aps(s: SavedSurvey): List<ApSummary> {
        val connected = s.link.map { it.bssid }.toSet()
        return s.scan.groupBy { it.bssid }.map { (bssid, list) ->
            val last = list.last()
            ApSummary(
                bssid = bssid,
                ssid = list.map { it.ssid }.lastOrNull { it.isNotBlank() } ?: "(nascosto)",
                freq = last.freq, centerMhz = list.map { it.centerMhz }.lastOrNull { it > 0 } ?: last.freq,
                channel = channelOf(last.freq), band = bandOf(last.freq),
                widthMhz = list.maxOf { it.widthMhz }, standard = list.map { it.standard }.lastOrNull { it.isNotBlank() } ?: "",
                security = list.map { it.security }.lastOrNull { it.isNotBlank() } ?: "",
                rssiMax = list.maxOf { it.rssi }, rssiAvg = avgDbm(list.map { it.rssi }), rssiMin = list.minOf { it.rssi },
                count = list.size, connected = bssid in connected,
            )
        }.sortedByDescending { it.rssiMax }
    }

    fun links(s: SavedSurvey): List<LinkSummary> = s.link.groupBy { it.bssid }.map { (bssid, list) ->
        val speeds = list.map { it.speedMbps }.filter { it > 0 }
        LinkSummary(
            bssid, list.last().ssid, list.last().freq, channelOf(list.last().freq), bandOf(list.last().freq),
            list.maxOf { it.rssi }, avgDbm(list.map { it.rssi }), list.minOf { it.rssi },
            speeds.maxOrNull() ?: 0, if (speeds.isEmpty()) 0 else speeds.average().toInt(), speeds.minOrNull() ?: 0,
            list.size, list.last().t - list.first().t,
        )
    }.sortedByDescending { it.count }

    /** Quante volte il telefono è passato da un AP a un altro durante il rilievo. */
    fun roamingCount(s: SavedSurvey): Int = s.link.zipWithNext().count { (a, b) -> a.bssid != b.bssid }

    /** Media aritmetica dei dBm (come la mostrano gli altri strumenti di rilievo). */
    private fun avgDbm(v: List<Int>): Int = if (v.isEmpty()) 0 else v.average().toInt()

    /** Interferenza percepita su un intervallo di frequenze: somma delle potenze (mW) degli AP che lo coprono. */
    private fun interference(aps: List<ApSummary>, lo: Int, hi: Int): Double =
        aps.filter { it.centerMhz - it.widthMhz / 2 < hi && it.centerMhz + it.widthMhz / 2 > lo }
            .sumOf { 10.0.pow(it.rssiMax / 10.0) }

    fun advice(aps: List<ApSummary>): List<ChannelAdvice> {
        val out = ArrayList<ChannelAdvice>()
        val b24 = aps.filter { it.band == "2,4 GHz" }
        if (b24.isNotEmpty()) {
            val scores = listOf(1, 6, 11).associateWith { ch -> val f = 2407 + ch * 5; interference(b24, f - 10, f + 10) }
            val best = scores.minBy { it.value }
            val crowd = listOf(1, 6, 11).joinToString(" · ") { ch ->
                "ch $ch: ${b24.count { a -> val f = 2407 + ch * 5; a.centerMhz - a.widthMhz / 2 < f + 10 && a.centerMhz + a.widthMhz / 2 > f - 10 }} AP"
            }
            out += ChannelAdvice("2,4 GHz", "Consigliato canale ${best.key} a 20 MHz ($crowd). In 2,4 GHz usa solo 1, 6 o 11.")
        }
        val b5 = aps.filter { it.band == "5 GHz" }
        if (b5.isNotEmpty()) {
            val blocks = listOf(36 to 48, 52 to 64, 100 to 112, 116 to 128, 132 to 144, 149 to 161)
            val scores = blocks.associateWith { (a, b) -> interference(b5, 5000 + a * 5 - 10, 5000 + b * 5 + 10) }
            val best = scores.minBy { it.value }.key
            val dfs = best.first in 52..144
            val level = scores[best]!!.let { if (it <= 0.0) "libero" else "%.0f dBm di disturbo".format(10 * log10(it)) }
            out += ChannelAdvice("5 GHz", "Consigliato il blocco a 80 MHz ${best.first}–${best.second} ($level)" +
                if (dfs) ". È un canale DFS: il router può spostarsi se rileva radar." else ".")
        }
        val b6 = aps.filter { it.band == "6 GHz" }
        if (b6.isNotEmpty()) out += ChannelAdvice("6 GHz", "${b6.size} AP in 6 GHz: la banda è ampia e di solito poco affollata.")
        return out
    }
}
