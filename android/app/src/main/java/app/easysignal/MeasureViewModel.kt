package app.easysignal

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.easysignal.position.ArPose
import app.easysignal.position.PositionEngine
import app.easysignal.position.StepTracker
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
    val steps = StepTracker(app) { t, yaw -> engine.onStep(t, yaw) }
    private var stepsRunning = false

    val monitor = WifiMonitor(
        context = app,
        scope = viewModelScope,
        onLink = { recorder.link(it); survey.onLink(it); publish(); publishSurvey() },
        onScan = { t, fresh, aps -> recorder.scan(t, fresh, aps); survey.onScan(t, fresh, aps); publish(); publishSurvey() },
        onEvent = { t, text -> recorder.event(t, text) },
    )

    fun startSensors() { if (!stepsRunning) { steps.start(); stepsRunning = true } }
    fun stopSensors() { if (stepsRunning) { steps.stop(); stepsRunning = false } }

    /** Chiamato dal thread GL a ogni fotogramma AR. */
    fun onArPose(p: ArPose) {
        viewModelScope.launch(Dispatchers.Main) {
            engine.onArPose(p.t, p.x, p.z, p.forwardYaw, p.tracking, steps.yaw)
            if (_survey.value.arFailure != p.reason) _survey.value = _survey.value.copy(arFailure = p.reason)
        }
    }

    fun setArMessage(msg: String?) { _survey.value = _survey.value.copy(arMessage = msg) }

    fun toggleSurvey() {
        if (survey.active) survey.stop() else survey.start(System.currentTimeMillis())
        publishSurvey()
    }

    var correctionCount = 0; private set

    fun correctTo(x: Float, y: Float) {
        correctionCount++
        engine.correctTo(System.currentTimeMillis(), x, y)
        publishSurvey()
    }

    fun shareSurvey(): Intent? {
        if (!_survey.value.hasData) return null
        return share(survey.export(getApplication()))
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
        monitor.stop()
        recorder.stop()
        stopSensors()
    }
}
