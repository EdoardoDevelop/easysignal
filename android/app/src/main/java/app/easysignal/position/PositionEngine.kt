package app.easysignal.position

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Da dove viene la posizione in un certo istante. */
enum class PosSource { AR, STEPS, MANUAL }

/** Un punto del percorso: tempo, posizione in metri (y verso il basso = indietro rispetto alla partenza). */
data class PathPoint(val t: Long, val x: Float, val y: Float, val source: PosSource)

data class PositionState(
    val x: Float = 0f,
    val y: Float = 0f,
    val source: PosSource = PosSource.STEPS,
    val arTracking: Boolean = false,
    val arAvailable: Boolean = false,
    val steps: Int = 0,
    val pathVersion: Int = 0,          // cambia quando il percorso viene ridisegnato (correzione)
    val uncertaintyM: Float = 0f,      // crescita stimata dell'errore dall'ultimo punto sicuro
)

/**
 * Tiene la posizione corrente e lo storico del percorso.
 *
 * Regole:
 *  - con l'AR in tracciamento, la posizione segue la camera (più un offset per la continuità);
 *  - senza AR, ogni passo sposta la posizione di [stepLengthM] nella direzione della bussola;
 *  - quando l'AR torna, si riaggancia senza salti (l'offset assorbe la differenza);
 *  - una correzione manuale sposta il punto attuale e ridistribuisce in proporzione
 *    tutto il tratto dall'ultimo punto sicuro: le misure, agganciate per ora, si spostano con lui.
 *
 * Chiamare solo dal thread principale.
 */
class PositionEngine {
    var stepLengthM = 0.7f

    private val _state = MutableStateFlow(PositionState())
    val state: StateFlow<PositionState> = _state

    private val path = ArrayList<PathPoint>()
    private var x = 0f
    private var y = 0f
    private var arOffX = 0f
    private var arOffY = 0f
    private var arWasTracking = false
    private var headingOffset: Float? = null   // differenza tra direzione AR e bussola
    private var anchorIndex = 0                // inizio del tratto dall'ultimo punto sicuro
    private var driftM = 0f                    // metri fatti con i soli passi dall'ultimo punto sicuro
    private var version = 0

    fun reset(nowMs: Long) {
        path.clear(); x = 0f; y = 0f; arOffX = 0f; arOffY = 0f
        arWasTracking = false; headingOffset = null; anchorIndex = 0; driftM = 0f; version++
        path += PathPoint(nowMs, 0f, 0f, PosSource.MANUAL)
        publish(PosSource.MANUAL, steps = 0)
    }

    fun pathSnapshot(): List<PathPoint> = ArrayList(path)

    /** Posizione in un istante passato, interpolata sul percorso. */
    fun positionAt(t: Long): PathPoint? {
        if (path.isEmpty()) return null
        if (t <= path.first().t) return path.first()
        if (t >= path.last().t) return path.last()
        var lo = 0; var hi = path.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (path[mid].t <= t) lo = mid else hi = mid }
        val a = path[lo]; val b = path[hi]
        val f = (t - a.t).toFloat() / (b.t - a.t).coerceAtLeast(1)
        return PathPoint(t, a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, if (f < .5f) a.source else b.source)
    }

    fun setArAvailable(available: Boolean) {
        _state.value = _state.value.copy(arAvailable = available)
    }

    /**
     * Posa della camera dall'AR (coordinate ARCore: x a destra, z indietro).
     * [forwardYaw] = direzione in cui guarda la camera, in radianti, nel riferimento AR.
     */
    fun onArPose(t: Long, arX: Float, arZ: Float, forwardYaw: Float, tracking: Boolean, compassYaw: Float?) {
        if (!tracking) {
            if (arWasTracking) { arWasTracking = false; publish(PosSource.STEPS) }
            return
        }
        if (!arWasTracking) {
            // ripresa (o primo aggancio): nessun salto, l'AR riparte da dove siamo
            arOffX = x - arX; arOffY = y - arZ
            arWasTracking = true
        }
        // allinea la bussola al riferimento AR (media mobile, per quando l'AR si perde)
        if (compassYaw != null) {
            val diff = wrap(forwardYaw - compassYaw)
            headingOffset = headingOffset?.let { wrap(it + wrap(diff - it) * 0.05f) } ?: diff
        }
        move(t, arX + arOffX, arZ + arOffY, PosSource.AR)
        driftM = 0f
    }

    /** Un passo rilevato; [compassYaw] = direzione della camera dalla bussola (radianti). */
    fun onStep(t: Long, compassYaw: Float) {
        val steps = _state.value.steps + 1
        if (arWasTracking) { _state.value = _state.value.copy(steps = steps); return }
        val off = headingOffset ?: (-compassYaw).also { headingOffset = it } // senza AR: avanti = in alto
        val yaw = compassYaw + off
        driftM += stepLengthM
        move(t, x + sin(yaw) * stepLengthM, y - cos(yaw) * stepLengthM, PosSource.STEPS, steps)
    }

    /**
     * L'utente dice "sono qui". Il tratto dall'ultimo punto sicuro viene stirato
     * in proporzione al tempo, così il punto attuale finisce esattamente su (qx, qy).
     */
    fun correctTo(t: Long, qx: Float, qy: Float) {
        val dx = qx - x; val dy = qy - y
        if (path.isEmpty()) return
        val start = path[anchorIndex.coerceIn(0, path.lastIndex)]
        val span = (t - start.t).coerceAtLeast(1).toFloat()
        for (i in anchorIndex until path.size) {
            val p = path[i]
            val f = ((p.t - start.t) / span).coerceIn(0f, 1f)
            path[i] = p.copy(x = p.x + dx * f, y = p.y + dy * f)
        }
        x = qx; y = qy
        arOffX += dx; arOffY += dy
        path += PathPoint(t, x, y, PosSource.MANUAL)
        anchorIndex = path.lastIndex
        driftM = 0f
        version++
        publish(PosSource.MANUAL)
    }

    private fun move(t: Long, nx: Float, ny: Float, src: PosSource, steps: Int = _state.value.steps) {
        x = nx; y = ny
        val last = path.lastOrNull()
        if (last == null || t - last.t >= 100 || hypot(nx - last.x, ny - last.y) >= 0.1f) {
            path += PathPoint(t, nx, ny, src)
        }
        publish(src, steps)
    }

    private fun publish(src: PosSource, steps: Int = _state.value.steps) {
        _state.value = _state.value.copy(
            x = x, y = y, source = src, arTracking = arWasTracking, steps = steps,
            pathVersion = version + path.size, uncertaintyM = 0.3f + driftM * 0.1f,
        )
    }

    private fun wrap(a: Float): Float {
        var v = a
        while (v > Math.PI) v -= (2 * Math.PI).toFloat()
        while (v < -Math.PI) v += (2 * Math.PI).toFloat()
        return v
    }
}
