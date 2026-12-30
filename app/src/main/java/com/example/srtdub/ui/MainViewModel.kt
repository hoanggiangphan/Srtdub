package com.example.srtdub.ui

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaPlayer
import kotlinx.coroutines.NonCancellable
import com.example.srtdub.core.VideoScript
import com.example.srtdub.core.Placement
import android.media.MediaMetadataRetriever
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
import com.example.srtdub.core.EmotionTags
import com.example.srtdub.core.Role
import com.example.srtdub.core.SrtLine
import com.example.srtdub.core.SrtParser
import com.example.srtdub.core.Timeline
import com.example.srtdub.core.Turn
import com.example.srtdub.core.TurnBuilder
import com.example.srtdub.data.GeminiClient
import com.example.srtdub.data.PACES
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
import java.io.File

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val settingsStore = SettingsStore(app)
    private val projects = ProjectStore(app)
    private val pipeline = AudioPipeline(app)
    private val gemini = GeminiClient()
    private val offline = OfflineTts(app)
    var offlineReady by mutableStateOf(offline.hasModel()); private set
    var voiceNames by mutableStateOf(listOf<String>()); private set
    var clonedNames by mutableStateOf(listOf<String>()); private set
    var cloneSource by mutableStateOf<Pair<Uri, String>?>(null); private set

    private fun refreshVoices() {
        runCatching { offline.voiceNames() to offline.clonedNames() }
            .onSuccess { voiceNames = it.first; clonedNames = it.second }
            .onFailure { status = "Lỗi đọc danh sách giọng: ${it.message}" }
    }

    fun pickCloneSource(uri: Uri) {
        val name = getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "ghi âm"
        cloneSource = uri to name
    }

    fun cloneVoice(name: String) {
        val source = cloneSource ?: return
        launchTask("Đang chuẩn bị clone giọng…") {
            val app = getApplication<Application>()
            val copy = withContext(Dispatchers.IO) {
                File(app.cacheDir, "clone_source").also { file ->
                    app.contentResolver.openInputStream(source.first)!!.use { i -> file.outputStream().use { i.copyTo(it) } }
                }
            }
            val saved = offline.clone(name, copy) { msg -> viewModelScope.launch { if (busy) status = msg } }
            copy.delete()
            refreshVoices()
            status = "Đang đọc thử giọng mới…"
            val sample = withContext(Dispatchers.IO) {
                File(app.cacheDir, "clone_sample.wav").apply {
                    writeBytes(offline.synthesize("Xin chào, đây là giọng mới của tôi. Bạn nghe thử coi có giống không nha.", saved, speed(), pace()))
                }
            }
            play(sample)
            delay(100)
            status = "Đã tạo giọng \"$saved\". Chọn nó ở Giọng nam hoặc Giọng nữ rồi bấm Lưu."
        }
    }

    fun deleteClone(name: String) {
        if (busy) return
        offline.deleteClone(name)
        refreshVoices()
        // Vai đang dùng giọng vừa xóa thì trở về giọng mặc định
        val d = Settings()
        saveSettings(
            settings.copy(
                maleVoice = if (settings.maleVoice == name) d.maleVoice else settings.maleVoice,
                femaleVoice = if (settings.femaleVoice == name) d.femaleVoice else settings.femaleVoice,
            )
        )
    }

    private fun play(file: File) {
        stopPlayer()
        player = MediaPlayer().apply {
            setDataSource(file.path)
            setOnCompletionListener { stopPlayer() }
            prepare()
            start()
        }
    }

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
            refreshVoices()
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

    fun insertTags() {
        if (lines.isEmpty()) return
        launchTask("Đang chèn thẻ cảm xúc…") {
            val source = lines.toList()
            val useGemini = settings.apiKey.isNotBlank()
            val tags = if (useGemini) {
                val result = HashMap<Int, String>()
                val batches = source.chunked(80)
                batches.forEachIndexed { n, batch ->
                    status = "Gemini đang chọn thẻ, phần ${n + 1}/${batches.size}"
                    result += gemini.tagEmotions(settings.apiKey, settings.visionModel, batch) { status = it }
                }
                result
            } else {
                source.mapNotNull { line -> EmotionTags.guess(line.text)?.let { line.index to it } }.toMap()
            }
            var added = 0
            source.forEach { line ->
                val tag = tags[line.index] ?: return@forEach
                val text = EmotionTags.add(line.text, tag)
                if (text != line.text) {
                    update(line.copy(text = text))
                    added++
                }
            }
            status = "Đã chèn $added thẻ" + (if (useGemini) " (Gemini chọn)" else " (theo từ khóa)") +
                ". Xem lại trước khi xuất MP3."
        }
    }

    fun removeTags() {
        if (busy) return
        lines.toList().filter { EmotionTags.has(it.text) }.forEach { update(it.copy(text = EmotionTags.remove(it.text))) }
        status = "Đã xóa các thẻ cảm xúc"
    }

    private fun voice(turn: Turn) = if (turn.role == Role.MALE) settings.maleVoice else settings.femaleVoice

    private fun speed() = Speed.entries.firstOrNull { it.label == settings.speed } ?: Speed.FAST

    private fun pace() = PACES[settings.pace] ?: 1.0

    private fun key(turn: Turn) = pipeline.key("vieneu-nano2-${speed().name}-${pace()}", offline.voiceId(voice(turn)), "", turn.text)

    fun isReady(turn: Turn): Boolean {
        cacheVersion // đọc để Compose theo dõi
        return pipeline.isReady(key(turn))
    }

    private suspend fun ensureAudio(turn: Turn): String {
        val key = key(turn)
        if (!pipeline.isReady(key)) {
            if (!pipeline.hasRaw(key)) {
                val wav = offline.synthesize(turn.text, voice(turn), speed(), pace())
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
            play(file)
            status = "Đang phát đoạn #${turn.id}" +
                if (took > 0.5) String.format(java.util.Locale.US, " (tạo mất %.1f giây)", took) else ""
        }
    }

    /** Âm lượng tiếng gốc trong video xuất ra (0..1). */
    var originalVolume by mutableStateOf(0.15f)

    /** Tạo giọng mọi câu rồi ghép theo mốc thời gian. */
    private suspend fun renderDub(): Pair<File, List<Placement>> {
        val all = turns.filter { it.text.isNotBlank() }
        require(all.isNotEmpty()) { "Chưa có lời thoại" }
        val segments = all.mapIndexed { n, turn ->
            status = "Đang tạo giọng câu ${n + 1}/${all.size}"
            progress = n.toFloat() / all.size
            AudioPipeline.Segment(turn.id, turn.startMs, turn.endMs, ensureAudio(turn))
        }
        progress = null
        val videoMs = videoUri?.let { uri ->
            withContext(Dispatchers.IO) { FrameExtractor(getApplication(), uri).use { it.durationMs } }
        } ?: 0L
        return pipeline.export(segments, videoMs) { msg -> viewModelScope.launch { status = msg } }
    }

    private suspend fun finish(path: String, plan: List<Placement>) {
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

    private fun outputName(extension: String) =
        srtName.substringBeforeLast('.') + "_longtieng_" + System.currentTimeMillis() / 1000 + extension

    fun export(toMusic: Boolean) {
        if (!canSpeak()) return
        launchTask("Bắt đầu tạo giọng…") {
            val (mp3, plan) = renderDub()
            val name = outputName(".mp3")
            val path = withContext(Dispatchers.IO) { MediaSaver.save(getApplication(), mp3, name, toMusic) }
            finish(path, plan)
        }
    }

    private suspend fun copyVideo(uri: Uri): File = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        File(app.cacheDir, "input_video").also { file ->
            app.contentResolver.openInputStream(uri)!!.use { i -> file.outputStream().use { i.copyTo(it) } }
        }
    }

    private fun displayName(uri: Uri) = getApplication<Application>().contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "video.mp4"

    private suspend fun renderVideo(uri: Uri, video: File) {
        val (mp3, plan) = renderDub()
        status = "Đang ghép vào video…"
        val hasAudio = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(video.path)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            } finally {
                retriever.release()
            }
        }
        val mp4 = pipeline.mux(video, mp3, originalVolume.toDouble(), hasAudio)
        val name = outputName(".mp4")
        val path = withContext(Dispatchers.IO) {
            MediaSaver.save(getApplication(), mp4, name, false, "video/mp4")
        }
        mp4.delete()
        finish(path, plan)
    }

    fun exportVideo() {
        val uri = videoUri ?: return
        if (!canSpeak()) return
        launchTask("Chuẩn bị video…") {
            val video = copyVideo(uri)
            try {
                renderVideo(uri, video)
            } finally {
                video.delete()
            }
        }
    }

    /** Một nút: Gemini đọc lời và dịch, VieNeu thuyết minh, ghép thành MP4. */
    fun autoDub() {
        val uri = videoUri ?: return
        if (!canSpeak() || !hasKey()) return
        launchTask("Đang chuẩn bị video…") {
            val video = copyVideo(uri)
            try {
                val duration = withContext(Dispatchers.IO) {
                    FrameExtractor(getApplication(), uri).use { it.durationMs }
                }
                require(duration > 0) { "Không đọc được thời lượng video" }
                val key = settings.apiKey
                val model = settings.visionModel
                val mime = getApplication<Application>().contentResolver.getType(uri) ?: "video/mp4"
                val upload = gemini.upload(key, video, mime) { status = it }
                val found = mutableListOf<SrtLine>()
                try {
                    val window = 120_000L
                    val count = ((duration + window - 5_000) / window).toInt().coerceAtLeast(1)
                    for (n in 0 until count) {
                        val from = n * window
                        val to = if (n == count - 1) duration else from + window
                        status = "Gemini đang đọc lời và dịch, phần ${n + 1}/$count"
                        progress = n.toFloat() / count
                        val part = gemini.script(key, model, upload, from, to, count > 1) { status = it }
                        found += VideoScript.place(part, from, to)
                    }
                } finally {
                    // Xóa bản video đã gửi lên, kể cả khi lỗi hoặc bấm Hủy
                    withContext(NonCancellable) { runCatching { gemini.delete(key, upload) } }
                }
                require(found.isNotEmpty()) { "Không tìm thấy lời thoại trong video" }
                val result = found.sortedBy { it.startMs }.mapIndexed { i, l -> l.copy(index = i + 1) }
                srtName = displayName(uri)
                projectId = sha256("$srtName:${video.length()}")
                lines.clear()
                lines.addAll(result)
                preview = null
                scheduleSave()
                renderVideo(uri, video)
            } finally {
                video.delete()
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
