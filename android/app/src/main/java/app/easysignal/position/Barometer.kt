package app.easysignal.position

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Altezza relativa dal barometro, per accorgersi dei cambi di piano.
 * La pressione cambia di ~0,12 hPa per metro: la risoluzione dei sensori basta per ~0,5-1 m.
 * Il riferimento si azzera all'inizio di ogni rilievo; il piano cambia quando l'altezza
 * si allontana di più di [FLOOR_SWITCH_M] dal piano attuale (isteresi contro il rumore).
 */
class Barometer(context: Context, private val onChange: (heightM: Float, floor: Int) -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private var p0 = -1f
    private var pSmooth = -1f
    private var floor = 0
    private var lastSent = 0L

    val available get() = sensor != null

    fun start() { sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
    fun stop() = sm.unregisterListener(this)

    /** Nuovo riferimento: l'altezza attuale diventa 0 m, piano 0. */
    fun resetBaseline() { p0 = pSmooth; floor = 0 }

    override fun onSensorChanged(e: SensorEvent) {
        val p = e.values[0]
        pSmooth = if (pSmooth < 0) p else pSmooth + (p - pSmooth) * 0.1f
        if (p0 < 0) p0 = pSmooth
        val h = SensorManager.getAltitude(p0, pSmooth)
        if (abs(h - floor * FLOOR_HEIGHT_M) > FLOOR_SWITCH_M) floor = (h / FLOOR_HEIGHT_M).roundToInt()
        val now = System.currentTimeMillis()
        if (now - lastSent >= 250) { lastSent = now; onChange(h, floor) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        const val FLOOR_HEIGHT_M = 3.0f
        const val FLOOR_SWITCH_M = 2.0f
    }
}
