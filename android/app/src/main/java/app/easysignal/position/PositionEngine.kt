package app.easysignal.position

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Da dove viene la posizione in un certo istante. */
enum class PosSource { AR, STEPS, MANUAL }

/** Un punto del percorso: tempo, posizione in metri (y verso il basso = indietro rispetto alla partenza). */
data class PathPoint(val t: Long, val x: Float, val y: Float, val source: PosSource, val floor: Int = 0)

data class PositionState(
    val x: Float = 0f,
    val y: Float = 0f,
    val source: PosSource = PosSource.STEPS,
    val arTracking: Boolean = false,
    val arAvailable: Boolean = false,
    val steps: Int = 0,
    val pathVersion: Int = 0,          // cambia quando il percorso viene ridisegnato (correzione)
    val uncertaintyM: Float = 0f,      // crescita stimata dell'errore dall'ultimo punto sicuro
    val arReason: String? = null,      // perché l'AR è scartato ora
    val features: Int = 0,             // punti visibili all'AR (media)
    val stepLengthM: Float = 0.7f,     // lunghezza dell'ultimo passo stimata
    val stepCalibrated: Boolean = false, // K del passo calibrato con l'AR
    val heightM: Float = 0f,           // altezza relativa dal barometro
    val floor: Int = 0,                // piano relativo (0 = quello di partenza)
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
    /** Coefficiente di Weinberg: lunghezza passo = stepK · fattore (fattore ≈ 1,4 per un passo normale). */
    var stepK = 0.5f; private set
    private var stepCalibrated = false
    private var lastStepLen = 0.7f
    private val calib = ArrayDeque<Pair<Float, Float>>()   // (metri AR tra due passi, fattore del passo)
    private var calibX = Float.NaN
    private var calibY = Float.NaN
    private var floor = 0
    private var heightM = 0f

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
    private var lastArT = 0L                   // ultimo fotogramma AR usato (per riconoscere i salti)
    private var lastArX = 0f
    private var lastArY = 0f

    private var featEma = -1f                  // punti visibili, media mobile
    private var goodSince = 0L                 // da quando l'AR è di nuovo buono
    private val arHist = ArrayDeque<Triple<Long, Float, Float>>()   // posizioni AR grezze recenti
    private val stepTimes = ArrayDeque<Long>()                       // passi recenti
    /** Perché l'AR non è usato in questo momento (null = AR in uso o non ancora agganciato). */
    var arReason: String? = null; private set

    /** Salti dell'AR assorbiti (istante, posizione, ampiezza in metri): finiscono nell'export. */
    val arJumps = ArrayList<Triple<Long, PathPoint, Float>>()
    /** Momenti in cui l'AR è stato scartato, con il motivo: finiscono nell'export. */
    val arEvents = ArrayList<Triple<Long, PathPoint, String>>()

    fun reset(nowMs: Long) {
        path.clear(); x = 0f; y = 0f; arOffX = 0f; arOffY = 0f
        arWasTracking = false; headingOffset = null; anchorIndex = 0; driftM = 0f; version++
        arJumps.clear(); arEvents.clear(); arHist.clear(); stepTimes.clear(); goodSince = 0
        calibX = Float.NaN; floor = 0; heightM = 0f
        path += PathPoint(nowMs, 0f, 0f, PosSource.MANUAL)
        publish(PosSource.MANUAL, steps = 0)
    }

    fun pathSnapshot(): List<PathPoint> = ArrayList(path)

    /**
     * Riprende un rilievo salvato: il percorso vecchio torna com'era e la posizione riparte
     * dal suo ultimo punto. L'AR si riaggancia da lì (il suo riferimento è nuovo); se l'utente
     * non è esattamente lì, una correzione sposta solo il tratto nuovo.
     */
    fun restore(old: List<PathPoint>, nowMs: Long) {
        path.clear(); path.addAll(old.sortedBy { it.t })
        val last = path.lastOrNull() ?: PathPoint(nowMs, 0f, 0f, PosSource.MANUAL)
        x = last.x; y = last.y; floor = last.floor
        arOffX = 0f; arOffY = 0f; arWasTracking = false; headingOffset = null; driftM = 0f
        arJumps.clear(); arEvents.clear(); arHist.clear(); stepTimes.clear(); goodSince = 0; calibX = Float.NaN
        path += PathPoint(nowMs, x, y, PosSource.MANUAL, floor)   // inizio del tratto nuovo
        anchorIndex = path.lastIndex
        version++
        publish(PosSource.MANUAL, steps = 0)
    }

    /** Posizione in un istante passato, interpolata sul percorso. */
    fun positionAt(t: Long): PathPoint? {
        if (path.isEmpty()) return null
        if (t <= path.first().t) return path.first()
        if (t >= path.last().t) return path.last()
        var lo = 0; var hi = path.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (path[mid].t <= t) lo = mid else hi = mid }
        val a = path[lo]; val b = path[hi]
        val f = (t - a.t).toFloat() / (b.t - a.t).coerceAtLeast(1)
        val n = if (f < .5f) a else b
        return PathPoint(t, a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, n.source, n.floor)
    }

    fun setArAvailable(available: Boolean) {
        _state.value = _state.value.copy(arAvailable = available)
    }

    /**
     * Posa della camera dall'AR (coordinate ARCore: x a destra, z indietro).
     * [forwardYaw] = direzione in cui guarda la camera, in radianti, nel riferimento AR.
     * [features] = punti visivi che l'AR sta seguendo in questo fotogramma (qualità del tracciamento).
     *
     * L'AR è considerato affidabile solo se: è in tracciamento, vede abbastanza punti
     * (al buio o davanti a un muro vicino ne vede pochissimi) e il suo spostamento è coerente
     * con i passi. Quando non è affidabile si usano i passi; si torna all'AR solo dopo
     * [AR_STABLE_MS] di AR di nuovo buono, riagganciandolo senza salti.
     */
    fun onArPose(t: Long, arX: Float, arZ: Float, forwardYaw: Float, tracking: Boolean, compassYaw: Float?, features: Int = 999) {
        featEma = if (featEma < 0) features.toFloat() else featEma + (features - featEma) * 0.15f
        if (tracking) { arHist.addLast(Triple(t, arX, arZ)); while (arHist.size > 2 && t - arHist.first().first > CHECK_WINDOW_MS) arHist.removeFirst() }
        else arHist.clear()
        while (stepTimes.isNotEmpty() && t - stepTimes.first() > CHECK_WINDOW_MS) stepTimes.removeFirst()

        val reason = when {
            !tracking -> "perso"
            featEma < MIN_FEATURES -> "pochi punti visibili (buio o muro vicino)"
            implausibleMotion() -> "movimento incoerente con i passi"
            else -> null
        }
        if (reason != null) {
            goodSince = 0
            calibX = Float.NaN
            if (arWasTracking) {
                arWasTracking = false
                if (reason == "movimento incoerente con i passi") rollBack(t - CHECK_WINDOW_MS)
                arEvents += Triple(t, PathPoint(t, x, y, PosSource.STEPS), reason)
                publish(PosSource.STEPS)
            }
            arReason = reason
            lastArT = t; lastArX = arX; lastArY = arZ
            return
        }
        arReason = null
        if (!arWasTracking) {
            // aspetta che l'AR resti buono per un po' prima di fidarsi di nuovo
            if (goodSince == 0L) goodSince = t
            if (t - goodSince < AR_STABLE_MS) { lastArT = t; lastArX = arX; lastArY = arZ; publish(_state.value.source); return }
            // riaggancio: nessun salto, l'AR riparte da dove siamo
            arOffX = x - arX; arOffY = y - arZ
            arWasTracking = true
        } else {
            // ARCore a volte "si riposiziona" di colpo pur restando in tracciamento:
            // uno spostamento impossibile a piedi viene assorbito, la posizione resta continua.
            val dt = ((t - lastArT).coerceAtLeast(1)) / 1000f
            val jump = hypot(arX - lastArX, arZ - lastArY)
            if (jump > MAX_JUMP_M && jump / dt > MAX_SPEED_MPS) {
                arOffX += lastArX - arX; arOffY += lastArY - arZ
                arJumps += Triple(t, PathPoint(t, x, y, PosSource.AR), jump)
            }
        }
        lastArT = t; lastArX = arX; lastArY = arZ
        // allinea la bussola al riferimento AR (media mobile, per quando l'AR si perde)
        if (compassYaw != null) {
            val diff = wrap(forwardYaw - compassYaw)
            headingOffset = headingOffset?.let { wrap(it + wrap(diff - it) * 0.05f) } ?: diff
        }
        move(t, arX + arOffX, arZ + arOffY, PosSource.AR)
        driftM = 0f
    }

    /** Nella finestra recente l'AR si è spostato molto più di quanto permettano i passi fatti? */
    private fun implausibleMotion(): Boolean {
        if (arHist.size < 2) return false
        val a = arHist.first(); val b = arHist.last()
        if (b.first - a.first < CHECK_WINDOW_MS / 2) return false
        val moved = hypot(b.second - a.second, b.third - a.third)
        val allowed = stepTimes.size * MAX_STEP_M * 2f + 1.0f
        return moved > allowed
    }

    /** Toglie dal percorso quello che l'AR ha disegnato dopo [since] (era già sbagliato). */
    private fun rollBack(since: Long) {
        val keep = path.indexOfLast { it.t <= since }.coerceAtLeast(anchorIndex)
        if (keep < 0 || keep >= path.lastIndex) return
        while (path.size > keep + 1) path.removeAt(path.lastIndex)
        x = path.last().x; y = path.last().y
        version++
    }

    /**
     * L'AR è stato messo in pausa o chiuso (app in background, cambio scheda, AR spento):
     * alla ripresa il suo sistema di coordinate può essere diverso, quindi si riaggancia da capo.
     */
    fun onArInterrupted() {
        arHist.clear(); goodSince = 0; calibX = Float.NaN
        if (arWasTracking) { arWasTracking = false; publish(PosSource.STEPS) }
    }

    /**
     * Un passo rilevato. [compassYaw] = direzione della camera (radianti), [factor] = escursione^¼
     * dell'accelerazione nel passo. Con l'AR affidabile il passo serve solo a calibrare stepK
     * (metri AR / somma dei fattori sugli ultimi passi); senza AR sposta la posizione.
     */
    fun onStep(t: Long, compassYaw: Float, factor: Float = 1.414f) {
        val steps = _state.value.steps + 1
        stepTimes.addLast(t)
        lastStepLen = (stepK * factor).coerceIn(MIN_STEP_M, MAX_STEP_M)
        if (arWasTracking) {
            if (!calibX.isNaN()) {
                calib.addLast(hypot(x - calibX, y - calibY) to factor)
                while (calib.size > 30) calib.removeFirst()
                val dist = calib.sumOf { it.first.toDouble() }.toFloat()
                val fac = calib.sumOf { it.second.toDouble() }.toFloat()
                if (calib.size >= 8 && dist >= 4f && fac > 0f) {
                    // calibrazione: media mobile verso la stima, entro limiti realistici
                    stepK = (stepK + ((dist / fac).coerceIn(0.3f, 0.75f) - stepK) * 0.3f)
                    stepCalibrated = true
                }
            }
            calibX = x; calibY = y
            _state.value = _state.value.copy(steps = steps, stepLengthM = lastStepLen, stepCalibrated = stepCalibrated)
            return
        }
        calibX = Float.NaN
        val off = headingOffset ?: (-compassYaw).also { headingOffset = it } // senza AR: avanti = in alto
        val yaw = compassYaw + off
        driftM += lastStepLen
        move(t, x + sin(yaw) * lastStepLen, y - cos(yaw) * lastStepLen, PosSource.STEPS, steps)
    }

    /** Altezza relativa e piano dal barometro. */
    fun onAltitude(h: Float, f: Int) {
        heightM = h
        if (f != floor) { floor = f; version++ }
        publish(_state.value.source)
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
        path += PathPoint(t, x, y, PosSource.MANUAL, floor)
        anchorIndex = path.lastIndex
        driftM = 0f
        version++
        publish(PosSource.MANUAL)
    }

    private fun move(t: Long, nx: Float, ny: Float, src: PosSource, steps: Int = _state.value.steps) {
        x = nx; y = ny
        val last = path.lastOrNull()
        if (last == null || t - last.t >= 100 || hypot(nx - last.x, ny - last.y) >= 0.1f) {
            path += PathPoint(t, nx, ny, src, floor)
        }
        publish(src, steps)
    }

    private fun publish(src: PosSource, steps: Int = _state.value.steps) {
        _state.value = _state.value.copy(
            x = x, y = y, source = src, arTracking = arWasTracking, steps = steps,
            pathVersion = version + path.size, uncertaintyM = 0.3f + driftM * 0.1f,
            arReason = arReason, features = featEma.toInt().coerceAtLeast(0),
            stepLengthM = lastStepLen, stepCalibrated = stepCalibrated, heightM = heightM, floor = floor,
        )
    }

    companion object {
        /** Oltre questo spostamento tra due fotogrammi, a questa velocità, è un salto dell'AR. */
        const val MAX_JUMP_M = 0.35f
        const val MAX_SPEED_MPS = 2.5f
        /** Sotto questa media di punti visibili l'AR non è affidabile. */
        const val MIN_FEATURES = 25f
        /** Finestra per confrontare lo spostamento AR con i passi. */
        const val CHECK_WINDOW_MS = 2_000L
        /** Per quanto l'AR deve restare buono prima di riagganciarlo. */
        const val AR_STABLE_MS = 1_200L
        const val MIN_STEP_M = 0.35f
        const val MAX_STEP_M = 1.1f
    }

    private fun wrap(a: Float): Float {
        var v = a
        while (v > Math.PI) v -= (2 * Math.PI).toFloat()
        while (v < -Math.PI) v += (2 * Math.PI).toFloat()
        return v
    }
}
