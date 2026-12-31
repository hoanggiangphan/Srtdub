package com.example.douyintm

import android.content.Context
import android.media.MediaPlayer
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.srtdub.core.SrtLine
import com.example.srtdub.core.Wav
import com.example.srtdub.data.GeminiClient
import com.example.srtdub.data.PACES
import com.example.srtdub.data.Settings
import com.example.srtdub.offline.OfflineTts
import com.example.srtdub.offline.Speed
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private class Clip(val file: File, val durationMs: Long)

/** Dịch và tạo giọng trước vài câu, phát đúng lúc theo thời gian của video. */
class Dubbing(private val context: Context, val tts: OfflineTts, private val scope: CoroutineScope) {
    var status by mutableStateOf("")
    var subtitle by mutableStateOf("")
    var running by mutableStateOf(false); private set

    private val gemini = GeminiClient()
    private var jobs = listOf<Job>()
    private var player: MediaPlayer? = null
    private var mlkit: Translator? = null
    private var web: WebView? = null

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        stopPlayer()
        mlkit?.close()
        mlkit = null
        web?.evaluateJavascript("(function(){var v=document.querySelector('video');if(v)v.volume=1})()", null)
        running = false
        subtitle = ""
    }

    private fun stopPlayer() {
        player?.release()
        player = null
    }

    private fun js(code: String) = web?.evaluateJavascript(
        "(function(){var v=document.querySelector('video');if(v){$code}})()", null,
    )

    private suspend fun videoState(): Pair<Long, Boolean>? = suspendCancellableCoroutine { cont ->
        val view = web
        if (view == null) cont.resume(null)
        else view.evaluateJavascript(
            "(function(){var v=document.querySelector('video');return v?[v.currentTime,v.paused]:null})()",
        ) { result ->
            val state = runCatching { JSONArray(result).let { (it.getDouble(0) * 1000).toLong() to it.getBoolean(1) } }
            if (cont.isActive) cont.resume(state.getOrNull())
        }
    }

    /** [language] là mã ngôn ngữ của lời thoại hoặc null nếu đã là tiếng Việt (file .srt đã dịch). */
    fun start(
        view: WebView, lines: List<SrtLine>, language: String?,
        settings: Settings, waitForVoice: Boolean, originalVolume: Float,
    ) {
        stop()
        web = view
        running = true
        status = "Đang chuẩn bị ${lines.size} câu…"
        val speed = Speed.entries.firstOrNull { it.label == settings.speed } ?: Speed.FAST
        val pace = PACES[settings.pace] ?: 1.0
        val translated = ConcurrentHashMap<Int, String>()
        val clips = ConcurrentHashMap<Int, Clip>()
        val folder = File(context.cacheDir, "douyin").apply { deleteRecursively(); mkdirs() }
        var now = 0L
        val useGemini = settings.apiKey.isNotBlank()
        val vietnamese = language == null || language.startsWith("vi")

        // Luồng 1: dịch và tạo giọng cho các câu trong khoảng 60 giây tới
        val producer = scope.launch {
            while (true) {
                val at = now
                val line = lines.firstOrNull { it.endMs > at && it.startMs < at + 60_000 && !clips.containsKey(it.index) }
                if (line == null) {
                    delay(300)
                    continue
                }
                try {
                    if (!translated.containsKey(line.index)) {
                        if (vietnamese) translated[line.index] = line.text
                        else if (useGemini) {
                            val batch = lines.filter { it.index >= line.index && !translated.containsKey(it.index) }.take(30)
                            val result = gemini.translate(settings.apiKey, settings.visionModel, batch) { status = it }
                            batch.forEach { translated[it.index] = result[it.index].orEmpty() }
                        } else translated[line.index] = onDevice(language!!, line.text)
                    }
                    val text = translated[line.index].orEmpty()
                    val file = File(folder, "${line.index}.wav")
                    if (text.any { it.isLetterOrDigit() }) {
                        val wav = tts.synthesize(text, settings.femaleVoice, speed, pace)
                        withContext(Dispatchers.IO) { file.writeBytes(wav) }
                        clips[line.index] = Clip(file, Wav.durationMs(file))
                    } else clips[line.index] = Clip(file, 0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    status = "Lỗi: ${e.message}"
                    delay(5000)
                }
            }
        }

        // Luồng 2: theo dõi thời gian video và phát câu tương ứng
        val follower = scope.launch {
            var last = 0
            var lastTime = 0L
            var heldByUs = false
            var userPaused = false
            while (true) {
                delay(150)
                val (time, paused) = videoState() ?: continue
                now = time
                if (kotlin.math.abs(time - lastTime) > 2500) {
                    stopPlayer()
                    last = 0
                }
                lastTime = time
                js("v.volume=$originalVolume")
                val voice = player
                if (paused && !heldByUs) {
                    if (voice?.isPlaying == true) {
                        voice.pause()
                        userPaused = true
                    }
                    continue
                }
                if (userPaused) {
                    voice?.start()
                    userPaused = false
                }
                val line = lines.lastOrNull { it.startMs <= time && time < it.endMs }
                if (line == null || line.index == last) {
                    if (heldByUs && line == null) {
                        js("v.play()")
                        heldByUs = false
                    }
                    continue
                }
                val busy = player?.isPlaying == true
                val clip = clips[line.index]
                if (waitForVoice && (busy || clip == null)) {
                    if (!heldByUs) {
                        js("v.pause()")
                        heldByUs = true
                    }
                    status = if (clip == null) "Đang chờ tạo giọng câu ${line.index}…" else "Chờ đọc xong câu trước…"
                    continue
                }
                if (heldByUs) {
                    js("v.play()")
                    heldByUs = false
                }
                last = line.index
                subtitle = translated[line.index] ?: line.text
                if (clip == null) {
                    status = "Máy tạo giọng không kịp, bỏ qua câu ${line.index}"
                    continue
                }
                status = "Câu ${line.index}/${lines.size}" + if (vietnamese) "" else if (useGemini) " (Gemini dịch)" else " (dịch trên máy)"
                stopPlayer()
                if (clip.durationMs == 0L) continue
                val next = lines.firstOrNull { it.startMs > line.startMs }?.startMs ?: (time + clip.durationMs)
                val room = maxOf(next - time, 300L)
                val rate = (clip.durationMs.toFloat() / room).coerceIn(1f, 1.5f)
                player = MediaPlayer().apply {
                    setDataSource(clip.file.path)
                    prepare()
                    playbackParams = playbackParams.setSpeed(rate)
                    start()
                }
            }
        }
        jobs = listOf(producer, follower)
    }

    /** Dịch miễn phí ngay trên máy bằng ML Kit (lần đầu tải gói ngôn ngữ). */
    private suspend fun onDevice(language: String, text: String): String {
        val translator = mlkit ?: run {
            val source = if ("zh" in language) TranslateLanguage.CHINESE
            else TranslateLanguage.fromLanguageTag(language.substringAfter("ai-").substringBefore('-'))
                ?: TranslateLanguage.ENGLISH
            val created = Translation.getClient(
                TranslatorOptions.Builder().setSourceLanguage(source)
                    .setTargetLanguage(TranslateLanguage.VIETNAMESE).build(),
            )
            status = "Đang tải gói dịch (một lần)…"
            suspendCancellableCoroutine<Unit> { cont ->
                created.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener { if (cont.isActive) cont.resume(Unit) }
                    .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
            }
            created.also { mlkit = it }
        }
        return suspendCancellableCoroutine { cont ->
            translator.translate(text)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
        }
    }
}
