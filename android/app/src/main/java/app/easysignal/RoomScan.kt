package app.easysignal

import app.easysignal.position.PathPoint
import app.easysignal.position.PositionEngine
import java.io.File
import kotlin.math.floor

/**
 * Scansione degli ambienti: quello che l'AR ha visto, su un reticolo di [CELL] metri.
 * - pavimento: caselle in cui l'AR ha visto punti all'altezza del pavimento;
 * - ostacoli: caselle con punti tra 20 cm e 2 m da terra (mobili, stipiti, pareti con un po' di trama).
 * Il bordo del pavimento visto è, in pratica, la forma degli ambienti (spazio calpestabile).
 * Le caselle sono chiavi Long ([key]); le coordinate sono quelle della mappa (metri).
 */
class RoomCells(val floor: Set<Long> = emptySet(), val obstacles: Set<Long> = emptySet()) {
    val isEmpty get() = floor.isEmpty()

    /** Limiti in metri (x0, y0, x1, y1) del pavimento, o null. */
    fun bounds(): FloatArray? {
        if (floor.isEmpty()) return null
        var i0 = Int.MAX_VALUE; var i1 = Int.MIN_VALUE; var j0 = Int.MAX_VALUE; var j1 = Int.MIN_VALUE
        for (k in floor) { val i = ci(k); val j = cj(k); if (i < i0) i0 = i; if (i > i1) i1 = i; if (j < j0) j0 = j; if (j > j1) j1 = j }
        return floatArrayOf(i0 * CELL, j0 * CELL, (i1 + 1) * CELL, (j1 + 1) * CELL)
    }

    /**
     * Versione da mostrare: chiude i buchi piccoli (una casella), tiene solo le zone di pavimento collegate al
     * percorso (scarta quello visto lontano, attraverso porte e finestre) e gli ostacoli ai loro bordi.
     */
    fun cleaned(path: List<PathPoint>): RoomCells {
        if (floor.isEmpty()) return this
        // chiusura: dilato di una casella, poi tengo solo le caselle con tutti i vicini nella dilatazione
        val dil = HashSet<Long>(floor.size * 2)
        for (k in floor) { val i = ci(k); val j = cj(k); for (a in -1..1) for (b in -1..1) dil += key(i + a, j + b) }
        val closed = HashSet<Long>(floor.size * 2)
        for (k in dil) {
            val i = ci(k); val j = cj(k)
            var all = true
            loop@ for (a in -1..1) for (b in -1..1) if (key(i + a, j + b) !in dil) { all = false; break@loop }
            if (all || k in floor) closed += k
        }
        // semi: caselle entro 40 cm dal percorso
        val queue = ArrayDeque<Long>(); val kept = HashSet<Long>()
        val near = (0.4f / CELL).toInt()
        val seen = HashSet<Long>()
        for (p in path) {
            val pi = cellOf(p.x); val pj = cellOf(p.y)
            if (!seen.add(key(pi, pj))) continue
            for (a in -near..near) for (b in -near..near) {
                val k = key(pi + a, pj + b)
                if (k in closed && kept.add(k)) queue += k
            }
        }
        if (kept.isEmpty()) return RoomCells(closed, obstacles)   // senza percorso (non dovrebbe capitare): tengo tutto
        while (queue.isNotEmpty()) {
            val k = queue.removeFirst(); val i = ci(k); val j = cj(k)
            for (a in -1..1) for (b in -1..1) {
                val n = key(i + a, j + b)
                if (n in closed && kept.add(n)) queue += n
            }
        }
        val obs = obstacles.filterTo(HashSet()) { k ->
            val i = ci(k); val j = cj(k)
            var hit = false
            loop@ for (a in -2..2) for (b in -2..2) if (key(i + a, j + b) in kept) { hit = true; break@loop }
            hit
        }
        return RoomCells(kept, obs)
    }

    /** Lati delle caselle di pavimento che confinano con caselle vuote: il contorno degli ambienti, in metri. */
    fun outline(): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (k in floor) {
            val i = ci(k); val j = cj(k)
            val x0 = i * CELL; val y0 = j * CELL; val x1 = x0 + CELL; val y1 = y0 + CELL
            if (key(i - 1, j) !in floor) out += floatArrayOf(x0, y0, x0, y1)
            if (key(i + 1, j) !in floor) out += floatArrayOf(x1, y0, x1, y1)
            if (key(i, j - 1) !in floor) out += floatArrayOf(x0, y0, x1, y0)
            if (key(i, j + 1) !in floor) out += floatArrayOf(x0, y1, x1, y1)
        }
        return out
    }

    fun write(f: File) {
        f.bufferedWriter().use { w ->
            w.write("ambienti,cella_m=$CELL\n")
            for (k in floor) w.write("p,${ci(k)},${cj(k)}\n")
            for (k in obstacles) w.write("o,${ci(k)},${cj(k)}\n")
        }
    }

    companion object {
        /** Lato della casella, in metri. */
        const val CELL = 0.1f
        fun cellOf(m: Float) = floor(m / CELL).toInt()
        fun key(i: Int, j: Int): Long = (i.toLong() shl 32) or (j.toLong() and 0xFFFFFFFFL)
        fun ci(k: Long) = (k shr 32).toInt()
        fun cj(k: Long) = k.toInt()

        fun read(f: File): RoomCells {
            if (!f.exists()) return RoomCells()
            val fl = HashSet<Long>(); val ob = HashSet<Long>()
            f.forEachLine { l ->
                val c = l.split(',')
                if (c.size == 3) {
                    val i = c[1].toIntOrNull() ?: return@forEachLine; val j = c[2].toIntOrNull() ?: return@forEachLine
                    when (c[0]) { "p" -> fl += key(i, j); "o" -> ob += key(i, j) }
                }
            }
            return RoomCells(fl, ob)
        }
    }
}

/**
 * Punto visto dall'AR durante il rilievo, rispetto alla camera nell'istante [t] (metri, assi AR orizzontali).
 * La posizione sulla mappa è posizione(t) + (dx, dz): così una correzione del percorso sposta anche la scansione.
 */
class RoomSample(val t: Long, val dx: Float, val dz: Float, val obstacle: Boolean)

/** Scansione in corso: caselle già salvate (rilievo ripreso) più i punti nuovi agganciati al percorso. */
class RoomScan {
    private val fixed = ArrayList<RoomCells>()
    val samples = ArrayList<RoomSample>()
    private var cache: RoomCells? = null
    private var cacheKey = -1L

    fun clear() { fixed.clear(); samples.clear(); cache = null; cacheKey = -1 }
    fun addFixed(c: RoomCells) { if (!c.isEmpty) fixed += c; cache = null }
    fun add(list: List<RoomSample>) { samples += list }
    val isEmpty get() = samples.isEmpty() && fixed.isEmpty()

    /** Caselle con le posizioni attuali; ricalcolate solo se ci sono punti nuovi o il percorso è stato corretto. */
    fun cells(engine: PositionEngine, rewrite: Int): RoomCells {
        val k = (rewrite.toLong() shl 32) or samples.size.toLong()
        cache?.let { if (k == cacheKey) return it }
        val fl = HashSet<Long>(); val ob = HashSet<Long>()
        for (c in fixed) { fl += c.floor; ob += c.obstacles }
        for (s in samples) {
            val p = engine.positionAt(s.t) ?: continue
            val key = RoomCells.key(RoomCells.cellOf(p.x + s.dx), RoomCells.cellOf(p.y + s.dz))
            if (s.obstacle) ob += key else fl += key
        }
        return RoomCells(fl, ob).also { cache = it; cacheKey = k }
    }
}
