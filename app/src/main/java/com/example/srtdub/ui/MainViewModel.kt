package com.example.srtdub.ui

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arthenica.ffmpegkit.FFmpegKit
import com.example.srtdub.audio.AudioPipeline
import com.example.srtdub.audio.FrameExtractor
import com.example.srtdub.audio.MediaSaver
import com.example.srtdub.core.Role
import com.example.srtdub.core.SrtLine
import com.example.srtdub.core.SrtParser
import com.example.srtdub.core.Timeline
import com.example.srtdub.core.Turn
import com.example.srtdub.core.TurnBuilder
import com.example.srtdub.data.GeminiClient
import com.example.srtdub.data.ProjectStore
import com.example.srtdub.data.Settings
import com.example.srtdub.data.SettingsStore
import com.example.srtdub.data.sha256
import com.example.srtdub.offline.OfflineTts
import com.example.srtdub.offline.Speed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val settingsStore = SettingsStore(app)
    private val projects = ProjectStore(app)
    private val pipeline = AudioPipeline(app)
    private val gemini = GeminiClient()
    private val offline = OfflineTts(app)
    var offlineReady by mutableStateOf(offline.hasModel()); private set
    val offlineVoices: List<String> by lazy { offline.voices.map { it.name } }

    fun downloadOffline() = launchTask("Đang tải model offline…") {
        offline.download { msg -> viewModelScope.launch { if (busy) status = msg } }
        offlineReady = true
        delay(100)
        status = "Đã tải xong. Giọng offline dùng được không cần mạng."
    }

    var settings by mutableStateOf(Settings()); private set
    var loaded by mutableStateOf(false); private set
    val lines = mutableStateListOf<SrtLine>()
    val turns by derivedStateOf { TurnBuilder.build(lines.toList()) }
    var srtName by mutableStateOf(""); private set
    var videoUri by mutableStateOf<Uri?>(null); private set
    var preview by mutableStateOf<Pair<Int, Bitmap>?>(null); private set
    var busy by mutableStateOf(false); private set
    var status by mutableStateOf(""); private set
    /** null = không rõ tiến độ */
    var progress by mutableStateOf<Float?>(null); private set
    /** Tăng lên để giao diện kiểm tra lại cache. */
    var cacheVersion by mutableIntStateOf(0); private set

    private var projectId = ""
    private var job: Job? = null
    private var saveJob: Job? = null
    private var player: MediaPlayer? = null

    init {
        viewModelScope.launch {
            settings = settingsStore.load()
            loaded = true
        }
    }

    fun saveSettings(value: Settings) {
        viewModelScope.launch {
            runCatching { settingsStore.save(value) }
                .onSuccess { settings = value; status = "Đã lưu cài đặt" }
                .onFailure { status = "Không lưu được: ${it.message}" }
        }
    }

    fun openSrt(uri: Uri) = launchTask("Đang đọc file .srt…") {
        val resolver = getApplication<Application>().contentResolver
        val (name, text) = withContext(Dispatchers.IO) {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "phude.srt"
            name to SrtParser.decode(resolver.openInputStream(uri)!!.use { it.readBytes() })
        }
        val parsed = SrtParser.parse(text)
        require(parsed.isNotEmpty()) { "Không tìm thấy dòng thoại nào" }
        projectId = sha256(text)
        val restored = withContext(Dispatchers.IO) { projects.load(projectId) }
        lines.clear()
        lines.addAll(restored ?: parsed)
        srtName = name
        status = "${lines.size} dòng" + if (restored != null) " (đã khôi phục chỉnh sửa cũ)" else ""
    }

    fun openVideo(uri: Uri) {
        videoUri = uri
        preview = null
        status = "Đã chọn video"
    }

    fun update(line: SrtLine) {
        val i = lines.indexOfFirst { it.index == line.index }
        if (i < 0) return
        lines[i] = line
        scheduleSave()
    }

    fun setRole(turn: Turn, role: Role) = turn.lines.forEach { update(it.copy(role = role)) }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(700)
            val snapshot = lines.toList()
            val id = projectId
            withContext(Dispatchers.IO) { projects.save(id, snapshot) }
        }
    }

    fun showFrame(line: SrtLine) {
        val uri = videoUri ?: return
        launchTask("Đang trích khung hình…") {
            val bitmap = withContext(Dispatchers.IO) {
                FrameExtractor(getApplication(), uri).use { it.frame((line.startMs + line.endMs) / 2) }
            }
            preview = bitmap?.let { line.index to it }
            status = if (bitmap == null) "Không lấy được khung hình" else ""
        }
    }

    fun autoAssignRoles() {
        val uri = videoUri ?: return
        if (!hasKey()) return
        launchTask("Đang phân vai…") {
            val batches = lines.toList().chunked(16)
            FrameExtractor(getApplication(), uri).use { extractor ->
                batches.forEachIndexed { n, batch ->
                    status = "Phân vai nhóm ${n + 1}/${batches.size}"
                    progress = n.toFloat() / batches.size
                    val items = withContext(Dispatchers.IO) {
                        batch.map {
                            ensureActive()
                            it to extractor.jpeg((it.startMs + it.endMs) / 2)
                        }
                    }
                    val roles = gemini.classify(settings.apiKey, settings.visionModel, items) { status = it }
                    batch.forEach { line -> roles[line.index]?.let { update(line.copy(role = it)) } }
                }
            }
            status = "Đã phân vai. Hãy kiểm tra lại trước khi tạo giọng."
        }
    }

    private fun voice(turn: Turn) = when {
        settings.offline -> if (turn.role == Role.MALE) settings.offlineMale else settings.offlineFemale
        else -> if (turn.role == Role.MALE) settings.maleVoice else settings.femaleVoice
    }

    private fun style(turn: Turn) =
        if (turn.style.isBlank()) settings.style else "${settings.style}. Cảm xúc đoạn này: ${turn.style}"

    private fun speed() = Speed.entries.firstOrNull { it.label == settings.offlineSpeed } ?: Speed.FAST

    private fun key(turn: Turn) =
        if (settings.offline) pipeline.key("vieneu-nano-${speed().name}", voice(turn), "", turn.text)
        else pipeline.key(settings.ttsModel, voice(turn), style(turn), turn.text)

    fun isReady(turn: Turn): Boolean {
        cacheVersion // đọc để Compose theo dõi
        return pipeline.isReady(key(turn))
    }

    private suspend fun ensureAudio(turn: Turn): String {
        val key = key(turn)
        if (!pipeline.isReady(key)) {
            if (!pipeline.hasRaw(key)) {
                val wav = if (settings.offline) offline.synthesize(turn.text, voice(turn), speed())
                else gemini.tts(
                    settings.apiKey, settings.ttsModel, voice(turn), style(turn), turn.text,
                ) { status = it }
                withContext(Dispatchers.IO) { pipeline.saveRaw(key, wav) }
            }
            pipeline.process(key)
            cacheVersion++
        }
        return key
    }

    fun playTurn(turn: Turn, regenerate: Boolean) {
        if (!canSpeak()) return
        launchTask("Đang tạo đoạn…") {
            if (regenerate) {
                pipeline.delete(key(turn))
                cacheVersion++
            }
            val start = System.nanoTime()
            val file = pipeline.processedFile(ensureAudio(turn))
            val took = (System.nanoTime() - start) / 1e9
            stopPlayer()
            player = MediaPlayer().apply {
                setDataSource(file.path)
                setOnCompletionListener { stopPlayer() }
                prepare()
                start()
            }
            status = "Đang phát đoạn #${turn.id}" +
                if (took > 0.5) String.format(java.util.Locale.US, " (tạo mất %.1f giây)", took) else ""
        }
    }

    fun export(toMusic: Boolean) {
        if (!canSpeak()) return
        launchTask("Bắt đầu tạo giọng…") {
            val all = turns.filter { it.text.isNotBlank() }
            require(all.isNotEmpty()) { "Chưa có lời thoại" }
            val segments = all.mapIndexed { n, turn ->
                status = "Đang xử lý lượt ${n + 1}/${all.size}"
                progress = n.toFloat() / all.size
                AudioPipeline.Segment(turn.id, turn.startMs, ensureAudio(turn))
            }
            progress = null
            val videoMs = videoUri?.let { uri ->
                withContext(Dispatchers.IO) {
                    FrameExtractor(getApplication(), uri).use { it.durationMs }
                }
            } ?: 0L
            val (mp3, plan) = pipeline.export(segments, videoMs) { msg ->
                viewModelScope.launch { status = msg }
            }
            val name = srtName.substringBeforeLast('.') + "_longtieng_" + System.currentTimeMillis() / 1000 + ".mp3"
            val path = withContext(Dispatchers.IO) {
                MediaSaver.save(getApplication(), mp3, name, toMusic)
            }
            val fast = plan.filter { it.tempo > Timeline.SOFT_TEMPO }.map { "#${it.turnId}" }
            val cut = plan.filter { it.cut }.map { "#${it.turnId}" }
            // Đợi các thông báo tiến trình đã xếp hàng chạy xong
            delay(100)
            status = buildString {
                append("Đã lưu: $path")
                if (fast.isNotEmpty()) append("\nĐọc khá nhanh, nên rút gọn lời: ${fast.joinToString()}")
                if (cut.isNotEmpty()) append("\nBị cắt đuôi, cần rút gọn lời: ${cut.joinToString()}")
            }
        }
    }

    fun clearCache() {
        if (busy) return
        pipeline.clearCache()
        cacheVersion++
        status = "Đã xóa cache âm thanh"
    }

    fun message(text: String) { status = text }

    fun cancel() {
        job?.cancel()
        FFmpegKit.cancel()
    }

    private fun canSpeak(): Boolean {
        if (!settings.offline) return hasKey()
        if (offlineReady) return true
        status = "Hãy mở Cài đặt và bấm Tải model offline"
        return false
    }

    private fun hasKey(): Boolean {
        if (settings.apiKey.isNotBlank()) return true
        status = "Hãy nhập Gemini API Key trong Cài đặt và bấm Lưu"
        return false
    }

    private fun launchTask(start: String, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        if (busy) return
        busy = true
        status = start
        progress = null
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                status = "Đã hủy"
                throw e
            } catch (e: Throwable) {
                status = "Lỗi: ${e.message}"
            } finally {
                busy = false
                progress = null
                cacheVersion++
            }
        }
    }

    private fun stopPlayer() {
        player?.release()
        player = null
    }

    override fun onCleared() {
        stopPlayer()
        FFmpegKit.cancel()
    }
}
