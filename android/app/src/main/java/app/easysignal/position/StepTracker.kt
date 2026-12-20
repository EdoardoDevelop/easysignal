package app.easysignal.position

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Contapassi + direzione + ampiezza del passo.
 *
 * Direzione: quella in cui "guarda" il telefono (la fotocamera se lo tieni in verticale,
 * la parte alta dello schermo se lo tieni piatto), da GAME_ROTATION_VECTOR, senza magnetometro:
 * in casa ferro ed elettrodomestici disturbano la bussola molto più della lenta deriva del giroscopio,
 * che comunque viene riallineata dall'AR quando c'è.
 *
 * Ampiezza: tra un passo e l'altro si registra l'escursione dell'accelerazione (massimo − minimo).
 * Con il modello di Weinberg la lunghezza del passo è  K · escursione^¼ ; K viene calibrato
 * dal motore di posizione confrontando i passi con i metri misurati dall'AR.
 */
class StepTracker(
    context: Context,
    private val onStep: (t: Long, yaw: Float, factor: Float) -> Unit,
) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val stepSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val accSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val rotSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val r = FloatArray(9)
    private var accMin = Float.MAX_VALUE
    private var accMax = -Float.MAX_VALUE
    private var accSmooth = SensorManager.GRAVITY_EARTH
    private var gravity = SensorManager.GRAVITY_EARTH
    private var inPeak = false
    private var lastStepT = 0L
    private var count = 0

    /** Ultima direzione nota (radianti, in senso orario), null finché non arriva il sensore. */
    @Volatile var yaw: Float? = null
        private set

    val hasStepSensor get() = stepSensor != null

    fun start() {
        rotSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        accSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (accSensor == null) stepSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(r, e.values)
                // r: mondo = r · dispositivo. Colonna 2 = asse Z del dispositivo, colonna 1 = asse Y.
                val camDown = -r[8]
                yaw = if (abs(camDown) < 0.7f) atan2(-r[2], -r[5])   // in verticale: dove guarda la camera
                      else atan2(r[1], r[4])                          // piatto: dove punta la parte alta
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val (ax, ay, az) = Triple(e.values[0], e.values[1], e.values[2])
                val mag = sqrt(ax * ax + ay * ay + az * az)
                accSmooth += (mag - accSmooth) * 0.3f   // filtro leggero contro il rumore
                gravity += (accSmooth - gravity) * 0.02f // media lenta: la gravità
                if (accSmooth < accMin) accMin = accSmooth
                if (accSmooth > accMax) accMax = accSmooth
                // Passi dall'accelerometro: un picco sopra la gravità seguito da una discesa sotto.
                // Il sensore "passi" di sistema su molti telefoni (HyperOS compreso) li consegna in ritardo
                // e a gruppi: per il controllo dell'AR servono subito.
                val dyn = accSmooth - gravity
                val now = System.currentTimeMillis()
                if (!inPeak && dyn > PEAK_UP) inPeak = true
                else if (inPeak && dyn < -PEAK_DOWN) {
                    inPeak = false
                    if (now - lastStepT >= MIN_STEP_INTERVAL_MS) { lastStepT = now; step(now) }
                }
            }
            Sensor.TYPE_STEP_DETECTOR -> if (accSensor == null) step(System.currentTimeMillis())
        }
    }

    private fun step(now: Long) {
        val y = yaw ?: return
        val pp = if (accMax > accMin) (accMax - accMin).coerceIn(0.5f, 30f) else DEFAULT_PP
        accMin = Float.MAX_VALUE; accMax = -Float.MAX_VALUE
        if (++count % 10 == 0) android.util.Log.i("EasySignal", "passi: $count")
        onStep(now, y, pp.pow(0.25f))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        /** Escursione tipica di un passo normale (m/s²), usata se l'accelerometro non dà dati. */
        const val DEFAULT_PP = 4f
        /** Soglie del rilevatore di passi (m/s² sopra e sotto la gravità) e passo più rapido possibile. */
        const val PEAK_UP = 0.6f
        const val PEAK_DOWN = 0.3f
        const val MIN_STEP_INTERVAL_MS = 280L
    }
}
