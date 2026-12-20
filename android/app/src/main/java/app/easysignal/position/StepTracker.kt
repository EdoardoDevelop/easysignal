package app.easysignal.position

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Contapassi + direzione.
 * La direzione è quella in cui "guarda" il telefono: la fotocamera se lo tieni in verticale,
 * la parte alta dello schermo se lo tieni piatto.
 * Usa GAME_ROTATION_VECTOR (senza magnetometro): in casa il ferro e gli elettrodomestici
 * disturbano la bussola magnetica molto più della lenta deriva del giroscopio,
 * che comunque viene ricalibrata dall'AR quando c'è.
 */
class StepTracker(
    context: Context,
    private val onStep: (t: Long, yaw: Float) -> Unit,
) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val stepSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val rotSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val r = FloatArray(9)

    /** Ultima direzione nota (radianti, in senso orario), null finché non arriva il sensore. */
    @Volatile var yaw: Float? = null
        private set

    val hasStepSensor get() = stepSensor != null

    fun start() {
        rotSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        stepSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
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
            Sensor.TYPE_STEP_DETECTOR -> yaw?.let { onStep(System.currentTimeMillis(), it) }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
