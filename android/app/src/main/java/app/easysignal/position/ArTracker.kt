package app.easysignal.position

import android.app.Activity
import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2

/** Pose della camera ricevuta dall'AR (thread GL). */
data class ArPose(val t: Long, val x: Float, val z: Float, val forwardYaw: Float, val tracking: Boolean, val reason: String, val features: Int = 0)

/** Muro riconosciuto dall'AR, come segmento sul pavimento, in coordinate AR (x, z). [id] resta lo stesso mentre ARCore lo affina. */

/**
 * Tracciamento ARCore. Mostra l'anteprima della camera in una GLSurfaceView
 * e, a ogni fotogramma, passa la posa della camera a [onPose] (dal thread GL).
 */
/** Torcia durante il rilievo: automatica (si accende quando è troppo buio per l'AR), sempre accesa o spenta. */
enum class TorchMode { AUTO, ON, OFF }

class ArTracker(private val activity: Activity, private val onPose: (ArPose) -> Unit) : GLSurfaceView.Renderer {
    private var session: Session? = null
    private var config: Config? = null
    /** Scelta dell'utente; letta sul thread GL. */
    @Volatile var torchMode = TorchMode.AUTO
    /** La torcia è accesa adesso. */
    val torchOn = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var darkSince = 0L
    /** Registrare la scansione degli ambienti (pavimento e ostacoli): solo se l'utente l'ha scelta. */
    @Volatile var roomsEnabled = false
    /** Punti nuovi della scansione, chiamato dal thread GL circa due volte al secondo quando [roomsEnabled]. */
    @Volatile var onRooms: ((List<app.easysignal.RoomSample>) -> Unit)? = null
    private val rooms = RoomSampler()
    private val points = PointRenderer()
    private var brightSince = 0L
    private var onLux = 0f                       // luce della stanza quando la torcia si è accesa
    // sensore di luminosità ambientale (fronte del telefono)
    private val sensors = activity.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
    private val lightSensor = sensors.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT)
    @Volatile private var lux: Float? = null
    private val lightListener = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) { lux = e.values[0] }
        override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
    }
    private var installRequested = false
    val view: GLSurfaceView = GLSurfaceView(activity).apply {
        preserveEGLContextOnPause = true
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(this@ArTracker)
        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
    }
    private val bg = BackgroundRenderer()
    @Volatile private var viewportChanged = false
    private var vw = 0; private var vh = 0

    companion object {
        /** Luminosità media dell'immagine (0–1) sotto cui la torcia automatica si accende. */
        const val DARK_INTENSITY = 0.12f
        /** Luce minima (lux) perché la torcia automatica si spenga (e comunque il doppio di quella all'accensione). */
        const val LUX_OFF = 15f
        /** true se il telefono supporta ARCore (può servire installare "Google Play Services for AR"). */
        fun isSupported(context: Context): Boolean {
            val a = ArCoreApk.getInstance().checkAvailability(context)
            return a.isSupported || a == ArCoreApk.Availability.UNKNOWN_CHECKING
        }
    }

    /** Avvia o riprende. Restituisce un messaggio d'errore, oppure null se tutto ok. */
    fun resume(): String? {
        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(activity, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; return "Installazione di Google Play Services for AR…" }
                    ArCoreApk.InstallStatus.INSTALLED -> {}
                }
                session = Session(activity).also { s ->
                    val c = Config(s).apply {
                        focusMode = Config.FocusMode.AUTO
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                        planeFindingMode = Config.PlaneFindingMode.HORIZONTAL // aiuta l'aggancio iniziale
                        lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY  // serve per la torcia automatica
                    }
                    s.configure(c); config = c; torchOn.value = false; rooms.reset()
                }
            } catch (e: Exception) {
                Log.w("ArTracker", "ARCore non disponibile", e)
                return "AR non disponibile: ${e.javaClass.simpleName}"
            }
        }
        return try {
            lightSensor?.let { sensors.registerListener(lightListener, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL) }
            session?.resume(); view.onResume(); null
        } catch (e: Exception) {
            Log.w("ArTracker", "resume", e)
            session = null
            "Camera non disponibile: ${e.javaClass.simpleName}"
        }
    }

    fun pause() {
        sensors.unregisterListener(lightListener)
        view.onPause()
        session?.pause()
    }

    fun close() {
        session?.close(); session = null
    }

    // ---------------- GLSurfaceView.Renderer (thread GL)
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.04f, 0.09f, 0.15f, 1f)
        bg.create()
        points.create()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        vw = width; vh = height; viewportChanged = true
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (viewportChanged) {
            @Suppress("DEPRECATION")
            val rot = (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay?.rotation ?: Surface.ROTATION_0
            s.setDisplayGeometry(rot, vw, vh); viewportChanged = false
        }
        s.setCameraTextureName(bg.textureId)
        val frame = try { s.update() } catch (e: Exception) { return }
        bg.draw(frame)
        val cam = frame.camera
        val now = System.currentTimeMillis()
        updateTorch(s, frame, cam.trackingFailureReason == com.google.ar.core.TrackingFailureReason.INSUFFICIENT_LIGHT, now)
        if (cam.trackingState == TrackingState.TRACKING) {
            val p = cam.pose
            val z = p.zAxis // la camera guarda verso -Z
            // punti visivi che l'AR sta seguendo: disegnati sull'anteprima (così si vede dove "aggancia")
            // e contati (al buio o davanti a un muro vicino sono pochissimi)
            val features = runCatching {
                frame.acquirePointCloud().use { pc ->
                    cam.getViewMatrix(viewM, 0); cam.getProjectionMatrix(projM, 0, 0.05f, 50f)
                    android.opengl.Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0)
                    points.draw(pc.points, vpM)
                    if (roomsEnabled) rooms.points(now, p, pc.points.duplicate())
                    pc.points.remaining() / 4
                }
            }.getOrDefault(0)
            onPose(ArPose(now, p.tx(), p.tz(), atan2(-z[0], z[2]), true, "", features))
            if (roomsEnabled) {
                rooms.updateFloor(now, s, p.ty())
                rooms.take(now)?.let { onRooms?.invoke(it) }
            }
        } else {
            onPose(ArPose(now, 0f, 0f, 0f, false, cam.trackingFailureReason.name))
        }
    }

    private val viewM = FloatArray(16); private val projM = FloatArray(16); private val vpM = FloatArray(16)

    /**
     * Torcia automatica. Si accende quando ARCore segnala poca luce per più di un secondo (è lui a sapere se
     * l'immagine gli basta). Si spegne quando la stanza diventa nettamente più luminosa di quando si è accesa:
     * la luce si legge dal sensore sul fronte del telefono, che la torcia (sul retro) non influenza.
     * Tenuto in mano il sensore guarda verso il basso e legge poco: per questo si confronta con il valore
     * all'accensione invece di usare una soglia fissa alta.
     */
    private fun updateTorch(s: Session, frame: com.google.ar.core.Frame, lowLight: Boolean, now: Long) {
        val lux = this.lux
        val want = when (torchMode) {
            TorchMode.ON -> true
            TorchMode.OFF -> false
            TorchMode.AUTO -> if (torchOn.value) {
                val bright = lux != null && lux > maxOf(LUX_OFF, onLux * 2f)
                if (bright) { if (brightSince == 0L) brightSince = now } else brightSince = 0
                !(brightSince != 0L && now - brightSince > 3_000)
            } else {
                val le = frame.lightEstimate
                val dark = lowLight || (lightSensor == null && le.state == com.google.ar.core.LightEstimate.State.VALID && le.pixelIntensity < DARK_INTENSITY)
                if (!dark) darkSince = 0 else if (darkSince == 0L) darkSince = now
                darkSince != 0L && now - darkSince > 1_000
            }
        }
        if (want && !torchOn.value) onLux = lux ?: 0f
        if (want == torchOn.value) return
        val c = config ?: return
        darkSince = 0; brightSince = 0
        runCatching {
            c.flashMode = if (want) Config.FlashMode.TORCH else Config.FlashMode.OFF
            s.configure(c)
            torchOn.value = want
            Log.i("EasySignal", (if (want) "torcia accesa" else "torcia spenta") + " (luce ${lux?.let { "%.0f lux".format(it) } ?: "?"})")
        }.onFailure { Log.w("EasySignal", "torcia non disponibile", it); torchMode = TorchMode.OFF }
    }
}

/** Disegna i punti seguiti dall'AR sopra l'anteprima (azzurri, più opachi quelli più affidabili). */
private class PointRenderer {
    private var program = 0
    fun create() {
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shaderOf(GLES20.GL_VERTEX_SHADER,
                "uniform mat4 u_Mvp; attribute vec4 a_Pt; varying float v_C; void main(){ gl_Position=u_Mvp*vec4(a_Pt.xyz,1.0); gl_PointSize=9.0; v_C=a_Pt.w; }"))
            GLES20.glAttachShader(it, shaderOf(GLES20.GL_FRAGMENT_SHADER,
                "precision mediump float; varying float v_C; void main(){ vec2 d=gl_PointCoord-vec2(0.5); if(dot(d,d)>0.25) discard; gl_FragColor=vec4(0.13,0.83,0.93,0.35+0.65*clamp(v_C,0.0,1.0)); }"))
            GLES20.glLinkProgram(it)
        }
    }
    fun draw(pts: FloatBuffer, mvp: FloatArray) {
        val n = pts.remaining() / 4
        if (n == 0 || program == 0) return
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "u_Mvp"), 1, false, mvp, 0)
        val a = GLES20.glGetAttribLocation(program, "a_Pt")
        GLES20.glVertexAttribPointer(a, 4, GLES20.GL_FLOAT, false, 16, pts)
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, n)
        GLES20.glDisableVertexAttribArray(a)
        GLES20.glDisable(GLES20.GL_BLEND)
    }
}

private fun shaderOf(type: Int, src: String) = GLES20.glCreateShader(type).also {
    GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
}

/** Disegna l'immagine della camera come sfondo. */
private class BackgroundRenderer {
    var textureId = -1; private set
    private var program = 0
    private val quad: FloatBuffer = floatBuf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val tex: FloatBuffer = floatBuf(FloatArray(8))

    fun create() {
        val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); textureId = ids[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec4 a_Pos; attribute vec2 a_Tex; varying vec2 v; void main(){ gl_Position=a_Pos; v=a_Tex; }"))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 v; uniform samplerExternalOES s; void main(){ gl_FragColor=texture2D(s,v); }"))
            GLES20.glLinkProgram(it)
        }
    }

    fun draw(frame: com.google.ar.core.Frame) {
        if (frame.hasDisplayGeometryChanged()) {
            quad.position(0); tex.position(0)
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad,
                Coordinates2d.TEXTURE_NORMALIZED, tex)
        }
        if (frame.timestamp == 0L) return
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        val aPos = GLES20.glGetAttribLocation(program, "a_Pos")
        val aTex = GLES20.glGetAttribLocation(program, "a_Tex")
        quad.position(0); tex.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tex)
        GLES20.glEnableVertexAttribArray(aPos); GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aTex)
    }

    private fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
        GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
    }
}

private fun floatBuf(a: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }


/**
 * Scansione degli ambienti: divide i punti visti dall'AR in "pavimento" e "ostacolo" in base all'altezza dal
 * pavimento, e li passa una volta sola per cubetto di 10 cm. L'altezza del pavimento è quella del piano
 * orizzontale più grande tra 0,6 e 2 m sotto la camera (esclude tavoli e mensole, che stanno più in alto).
 */
private class RoomSampler {
    private val seen = HashSet<Long>()
    private val pending = ArrayList<app.easysignal.RoomSample>()
    private var floorY: Float? = null
    private var lastFloorT = 0L
    private var lastTakeT = 0L

    fun reset() { seen.clear(); pending.clear(); floorY = null }

    fun updateFloor(now: Long, s: Session, camY: Float) {
        if (now - lastFloorT < 1000) return
        lastFloorT = now
        var best = 0f; var y: Float? = null
        for (pl in s.getAllTrackables(com.google.ar.core.Plane::class.java)) {
            if (pl.type != com.google.ar.core.Plane.Type.HORIZONTAL_UPWARD_FACING || pl.trackingState != TrackingState.TRACKING || pl.subsumedBy != null) continue
            val drop = camY - pl.centerPose.ty()
            if (drop < 0.6f || drop > 2f) continue
            val area = pl.extentX * pl.extentZ
            if (area > best) { best = area; y = pl.centerPose.ty() }
        }
        if (y != null && best >= 0.25f) floorY = y
    }

    fun points(now: Long, cam: com.google.ar.core.Pose, b: FloatBuffer) {
        val fy = floorY ?: return
        val cx = cam.tx(); val cz = cam.tz()
        while (b.remaining() >= 4) {
            val x = b.get(); val y = b.get(); val z = b.get(); val c = b.get()
            if (c < 0.2f) continue
            val h = y - fy
            val obstacle = when { kotlin.math.abs(h) <= 0.10f -> false; h in 0.2f..2f -> true; else -> continue }
            if (kotlin.math.hypot(x - cx, z - cz) > 6f) continue      // troppo lontano: poco preciso
            val k = (kotlin.math.floor(x * 10).toLong() and 0xFFFFF) or ((kotlin.math.floor(z * 10).toLong() and 0xFFFFF) shl 20) or
                ((if (obstacle) 1L else 0L) shl 40)
            if (seen.add(k)) pending += app.easysignal.RoomSample(now, x - cx, z - cz, obstacle)
        }
    }

    /** I punti raccolti dall'ultima volta, al massimo due volte al secondo. */
    fun take(now: Long): List<app.easysignal.RoomSample>? {
        if (now - lastTakeT < 500 || pending.isEmpty()) return null
        lastTakeT = now
        return ArrayList(pending).also { pending.clear() }
    }
}
