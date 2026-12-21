package app.easysignal

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.easysignal.position.ArPose
import app.easysignal.position.PositionEngine
import app.easysignal.position.StepTracker
import app.easysignal.position.Barometer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

data class RecInfo(
    val recording: Boolean = false,
    val fileName: String? = null,
    val startedAtMs: Long = 0,
    val linkRows: Int = 0,
    val scanRows: Int = 0,
    val hasFile: Boolean = false,
)

data class SurveyInfo(
    val active: Boolean = false,
    val startedAt: Long = 0,
    val linkSamples: Int = 0,
    val scanSamples: Int = 0,
    val apCount: Int = 0,
    val roomsOn: Boolean = false,
    /** Metri quadri di pavimento visti finora dalla scansione degli ambienti. */
    val roomsM2: Float = 0f,
    val version: Int = 0,
    val arMessage: String? = null,
    val arFailure: String = "",
    val hasData: Boolean = false,
)

class MeasureViewModel(app: Application) : AndroidViewModel(app) {
    private val recorder = Recorder(app)
    private val _rec = MutableStateFlow(RecInfo())
    val rec: StateFlow<RecInfo> = _rec

    // ---- posizione e rilievo
    val engine = PositionEngine()
    val survey = SurveySession(engine)
    private val _survey = MutableStateFlow(SurveyInfo())
    val surveyInfo: StateFlow<SurveyInfo> = _survey
    val steps = StepTracker(app) { t, yaw, factor -> engine.onStep(t, yaw, factor) }
    val barometer = Barometer(app) { h, f -> viewModelScope.launch(Dispatchers.Main) { engine.onAltitude(h, f) } }
    private var stepsRunning = false

    // ---- archivio
    val store = SurveyStore(app)
    val exporter = Exporter(app)
    private val _saved = MutableStateFlow<List<SavedMeta>>(emptyList())
    val saved: StateFlow<List<SavedMeta>> = _saved
    /** Rilievo appena salvato, per chiedere il nome. */
    private val _justSaved = MutableStateFlow<SavedMeta?>(null)
    val justSaved: StateFlow<SavedMeta?> = _justSaved
    /** Rilievo da aprire nella scheda Salvati (null = elenco). */
    val openSaved = MutableStateFlow<String?>(null)
    /** Sezione del dettaglio da mostrare (0 mappa, 1 reti, 2 canali): usata dai comandi di debug. */
    val openSection = MutableStateFlow<Int?>(null)

    fun refreshSaved() { viewModelScope.launch(Dispatchers.IO) { _saved.value = store.list() } }
    fun renameSaved(id: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) { store.rename(id, name); _saved.value = store.list() }
    }
    fun deleteSaved(id: String) {
        viewModelScope.launch(Dispatchers.IO) { store.delete(id); _saved.value = store.list() }
        if (openSaved.value == id) openSaved.value = null
    }
    fun dismissJustSaved() { _justSaved.value = null }

    // ---- latenza e velocità
    val speedTester = SpeedTester(app, viewModelScope,
        onLatency = { s -> viewModelScope.launch(Dispatchers.Main) { survey.onLatency(s); publishSurvey() } },
        onSpeed = { s -> viewModelScope.launch(Dispatchers.Main) { survey.onSpeed(s); publishSurvey() } },
    )

    /** Pianta mostrata sulla mappa dal vivo (quando si riprende un rilievo che ne ha una). */
    private val _livePlan = MutableStateFlow<Pair<android.graphics.Bitmap, PlanInfo>?>(null)
    val livePlan: StateFlow<Pair<android.graphics.Bitmap, PlanInfo>?> = _livePlan

    /** Avvia un rilievo nuovo dal flusso "Nuovo rilievo". */
    fun startSurvey(name: String, latency: Boolean, rooms: Boolean = false) {
        if (survey.active) return
        barometer.resetBaseline()
        _livePlan.value = null
        survey.start(System.currentTimeMillis(), name.trim().ifEmpty { null }, rooms)
        if (latency) speedTester.startLatency()
        publishSurvey()
    }

    /** Riprende un rilievo salvato: le misure vecchie restano, si continua dal suo ultimo punto. */
    fun resumeSurvey(id: String, latency: Boolean = true) {
        if (survey.active) return
        viewModelScope.launch(Dispatchers.IO) {
            val s = store.load(id) ?: return@launch
            val plan = s.meta.plan?.let { p -> store.loadPlanBitmap(id)?.let { it to p } }
            launch(Dispatchers.Main) {
                barometer.resetBaseline()
                _livePlan.value = plan
                survey.resume(s, System.currentTimeMillis())
                if (latency) speedTester.startLatency()
                openSaved.value = null
                _resumeTick.value++
                publishSurvey()
            }
        }
    }
    /** Scheda da aprire (3 = "Nuovo rilievo"), solo per i comandi di debug. */
    val wantedTab = MutableStateFlow<Int?>(null)
    /** Cambia a ogni ripresa: la schermata del rilievo la usa per aprirsi e chiedere dove sei. */
    private val _resumeTick = MutableStateFlow(0)
    val resumeTick: StateFlow<Int> = _resumeTick

    fun markApHere(bssid: String, ssid: String) {
        survey.markAp(System.currentTimeMillis(), bssid, ssid)
        publishSurvey()
    }

    fun setMarks(id: String, marks: List<PosMark>) {
        viewModelScope.launch(Dispatchers.IO) { store.setMarks(id, marks); _storeTick.value++ }
    }

    /** Elimina la scansione degli ambienti da un rilievo salvato. */
    fun removeRooms(id: String) {
        viewModelScope.launch(Dispatchers.IO) { store.removeRooms(id); _storeTick.value++ }
    }

    fun setPlan(id: String, bitmap: android.graphics.Bitmap?, info: PlanInfo?) {
        viewModelScope.launch(Dispatchers.IO) { store.setPlan(id, bitmap, info); _saved.value = store.list(); _storeTick.value++ }
    }
    /** Cambia quando i dati di un rilievo salvato cambiano (AP segnati, pianta): il dettaglio si ricarica. */
    private val _storeTick = MutableStateFlow(0)
    val storeTick: StateFlow<Int> = _storeTick
    init { refreshSaved() }

    val monitor = WifiMonitor(
        context = app,
        scope = viewModelScope,
        onLink = { recorder.link(it); survey.onLink(it); publish(); publishSurvey() },
        onScan = { t, fresh, aps -> recorder.scan(t, fresh, aps); survey.onScan(t, fresh, aps); publish(); publishSurvey() },
        onEvent = { t, text -> recorder.event(t, text) },
        onRtt = { list -> survey.onRtt(list) },
    )

    fun startSensors() { if (!stepsRunning) { steps.start(); barometer.start(); stepsRunning = true } }
    fun stopSensors() { if (stepsRunning) { steps.stop(); barometer.stop(); stepsRunning = false } }

    /** Punti della scansione degli ambienti (thread GL, circa due volte al secondo). */
    fun onRoomSamples(list: List<RoomSample>) {
        viewModelScope.launch(Dispatchers.Main) { if (survey.onRoomSamples(list)) publishRooms() }
    }
    private var lastRoomsPublish = 0L
    /** Aggiorna i m² della scansione al massimo ogni 2 s (contare le caselle costa un po'). */
    private fun publishRooms() {
        val now = System.currentTimeMillis()
        if (now - lastRoomsPublish < 2000) return
        lastRoomsPublish = now
        _survey.value = _survey.value.copy(roomsM2 = (survey.roomCells()?.floor?.size ?: 0) * RoomCells.CELL * RoomCells.CELL)
    }

    /** Chiamato dal thread GL a ogni fotogramma AR. */

    fun onArPose(p: ArPose) {
        viewModelScope.launch(Dispatchers.Main) {
            engine.onArPose(p.t, p.x, p.z, p.forwardYaw, p.tracking, steps.yaw, p.features)
            if (_survey.value.arFailure != p.reason) _survey.value = _survey.value.copy(arFailure = p.reason)
        }
    }

    fun onArInterrupted() {
        viewModelScope.launch(Dispatchers.Main) { engine.onArInterrupted() }
    }

    fun setArMessage(msg: String?) { _survey.value = _survey.value.copy(arMessage = msg) }

    fun toggleSurvey() {
        if (survey.active) {
            survey.stop()
            speedTester.stopLatency()
            // salvataggio subito, con un nome automatico: poi si può rinominare
            runCatching { store.save(survey) }.onSuccess { id ->
                _saved.value = store.list()
                _justSaved.value = _saved.value.firstOrNull { it.id == id }
            }
        } else {
            barometer.resetBaseline()
            survey.start(System.currentTimeMillis())
        }
        publishSurvey()
    }

    var correctionCount = 0; private set

    fun correctTo(x: Float, y: Float) {
        correctionCount++
        engine.correctTo(System.currentTimeMillis(), x, y)
        publishSurvey()
    }

    fun toggleRecording() {
        if (recorder.isRecording) {
            recorder.event(System.currentTimeMillis(), "fine registrazione")
            recorder.stop()
        } else {
            recorder.start()
            monitor.resetStats()
            val s = monitor.state.value
            recorder.event(
                System.currentTimeMillis(),
                "inizio; intervallo ${s.scanIntervalMs} ms; limitazione=${s.throttleEnabled}",
            )
        }
        publish()
    }

    fun shareIntent(): Intent? {
        val f = recorder.file ?: return null
        if (recorder.isRecording) recorder.stop().also { publish() }
        return share(f)
    }

    private fun share(f: File): Intent {
        val uri = FileProvider.getUriForFile(getApplication(), "${getApplication<Application>().packageName}.files", f)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, f.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun publishSurvey() {
        _survey.value = _survey.value.copy(
            active = survey.active,
            startedAt = survey.startedAt,
            linkSamples = survey.link.size,
            scanSamples = survey.scan.size,
            apCount = survey.scan.mapTo(HashSet()) { it.bssid }.size,
            roomsOn = survey.roomsOn, roomsM2 = if (survey.rooms.isEmpty) 0f else _survey.value.roomsM2,
            version = _survey.value.version + 1,
            hasData = survey.startedAt > 0,
        )
    }

    private fun publish() {
        _rec.value = RecInfo(
            recording = recorder.isRecording,
            fileName = recorder.file?.name,
            startedAtMs = recorder.startedAtMs,
            linkRows = recorder.linkRows,
            scanRows = recorder.scanRows,
            hasFile = recorder.file != null,
        )
    }

    override fun onCleared() {
        speedTester.stopLatency()
        monitor.stop()
        recorder.stop()
        stopSensors()
    }
}
