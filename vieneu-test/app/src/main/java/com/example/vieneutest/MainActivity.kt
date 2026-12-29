package com.example.vieneutest

import android.content.Context
import android.media.MediaPlayer
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

private const val BASE = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/"
private val FILES = listOf(
    "text_encoder.onnx", "duration_predictor.onnx", "vector_estimator.onnx",
    "codec_decoder.onnx", "config.json", "constants.npz",
)

private fun modelDir(context: Context) = File(context.filesDir, "nano").apply { mkdirs() }
private fun hasModel(context: Context) = FILES.all { File(modelDir(context), it).exists() }

suspend fun downloadFile(url: String, target: File, onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
    val part = File(target.path + ".part")
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 30_000
    connection.readTimeout = 60_000
    try {
        check(connection.responseCode == 200) { "Tải ${target.name} lỗi HTTP ${connection.responseCode}" }
        val total = connection.contentLengthLong
        var done = 0L
        var shown = 0L
        connection.inputStream.use { input ->
            part.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    if (done - shown > 1_000_000) {
                        shown = done
                        val msg = "Đang tải ${target.name}: ${done / 1_000_000} / ${total / 1_000_000} MB"
                        withContext(Dispatchers.Main) { onProgress(msg) }
                    }
                }
            }
        }
        check(total < 0 || done == total) { "Tải chưa đủ, hãy thử lại" }
        check(part.renameTo(target)) { "Không lưu được ${target.name}" }
    } finally {
        connection.disconnect()
    }
}

private suspend fun download(context: Context, onProgress: (String) -> Unit) {
    FILES.forEach { name ->
        val target = File(modelDir(context), name)
        if (!target.exists()) downloadFile(BASE + name, target, onProgress)
    }
}

/** Nạp một lần, dùng lại cho các lần đọc sau. */
private object Models {
    private var loaded: Pair<Phonemizer, NanoEngine>? = null

    @Synchronized
    fun get(context: Context): Pair<Phonemizer, NanoEngine> = loaded ?: run {
        val dict = File(context.filesDir, "sea_g2p.bin")
        if (!dict.exists()) {
            val part = File(dict.path + ".part")
            context.assets.open("sea_g2p.bin").use { i -> part.outputStream().use { i.copyTo(it) } }
            check(part.renameTo(dict))
        }
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        (Phonemizer(dict.path) to NanoEngine(modelDir(context), threads)).also { loaded = it }
    }
}

/** Chia câu, mỗi đoạn tối đa khoảng 140 ký tự. */
private fun chunks(text: String): List<String> {
    val sentences = text.split(Regex("""(?<=[.!?…])\s+|\n+""")).filter { it.isNotBlank() }
    val pieces = sentences.flatMap { s ->
        if (s.length <= 140) listOf(s)
        else s.split(' ').fold(mutableListOf<String>()) { acc, w ->
            if (acc.isNotEmpty() && acc.last().length + w.length < 140) acc[acc.lastIndex] = acc.last() + " " + w
            else acc.add(w)
            acc
        }
    }
    return pieces
}

fun writeWav(file: File, samples: FloatArray) {
    val b = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVEfmt ".toByteArray())
    b.putInt(16).putShort(1).putShort(1).putInt(24000).putInt(48000).putShort(2).putShort(16)
    b.put("data".toByteArray()).putInt(samples.size * 2)
    samples.forEach { b.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
    file.writeBytes(b.array())
}

class MainActivity : ComponentActivity() {
    private var player: MediaPlayer? = null

    private fun play(file: File) {
        player?.release()
        player = MediaPlayer().apply { setDataSource(file.path); prepare(); start() }
    }

    override fun onDestroy() {
        player?.release()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { Home(::play) } } }
    }
}

@androidx.compose.runtime.Composable
private fun Home(play: (File) -> Unit) {
    var vietVoice by remember { mutableStateOf(true) }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(vietVoice, { vietVoice = true }, { Text("VietVoice") })
            FilterChip(!vietVoice, { vietVoice = false }, { Text("VieNeu Nano") })
        }
        if (vietVoice) VietVoiceScreen(play) else Screen(play)
    }
}

@androidx.compose.runtime.Composable
private fun Screen(play: (File) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(hasModel(context)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("Trời ơi, tui nói hoài mà ổng hổng chịu nghe. [thở dài] Thôi kệ đi nghen.") }
    var voices by remember { mutableStateOf(listOf<Voice>()) }
    var voice by remember { mutableStateOf<Voice?>(null) }
    var menu by remember { mutableStateOf(false) }
    var fast by remember { mutableStateOf(true) }
    LocalView.current.keepScreenOn = busy

    LaunchedEffect(Unit) {
        runCatching {
            withContext(Dispatchers.IO) {
                parseVoices(context.assets.open("voices.json").bufferedReader().use { it.readText() })
            }
        }.onSuccess { list ->
            voices = list
            voice = list.firstOrNull { it.name == "Ái Hân" } ?: list.firstOrNull()
        }.onFailure { status = "Lỗi đọc giọng: ${it.message}" }
    }

    fun task(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                status = "Lỗi: ${e.javaClass.simpleName}: ${e.message}"
            }
            busy = false
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("VieNeu Nano – bản thử offline", style = MaterialTheme.typography.titleLarge)
        if (!ready) {
            Text("Cần tải model một lần (khoảng 280 MB, nên dùng Wi-Fi). Giữ app mở khi tải.")
            Button(onClick = { task { download(context) { status = it }; ready = true; status = "Tải xong. Bạn có thể tắt mạng." } }, enabled = !busy) {
                Text("Tải model")
            }
        }
        OutlinedTextField(text, { text = it }, label = { Text("Câu cần đọc") }, modifier = Modifier.fillMaxWidth())
        Box {
            OutlinedButton(onClick = { menu = true }) { Text("Giọng: ${voice?.name ?: "…"} (${voice?.description ?: ""}) ▾") }
            DropdownMenu(menu, { menu = false }) {
                voices.forEach { v ->
                    DropdownMenuItem(text = { Text("${v.name}: ${v.description}") }, onClick = { voice = v; menu = false })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(fast, { fast = true }, { Text("Nhanh (8 bước)") })
            FilterChip(!fast, { fast = false }, { Text("Kỹ (16 bước)") })
        }
        Button(
            enabled = ready && !busy && voice != null && text.isNotBlank(),
            onClick = {
                task {
                    status = "Đang nạp model và đọc…"
                    val selected = voice!!
                    val input = text
                    val (file, report) = withContext(Dispatchers.Default) {
                        val (phonemizer, engine) = Models.get(context)
                        val start = System.nanoTime()
                        val audio = ArrayList<FloatArray>()
                        for (chunk in chunks(input)) {
                            ensureActive()
                            audio += engine.infer(
                                phonemizer.phonemize(chunk), selected,
                                steps = if (fast) 8 else 16, sway = if (fast) -1.0 else 0.0,
                            )
                        }
                        val gap = 4800
                        val all = FloatArray(audio.sumOf { it.size + gap })
                        var at = 0
                        audio.forEach { it.copyInto(all, at); at += it.size + gap }
                        val took = (System.nanoTime() - start) / 1e9
                        val out = File(context.cacheDir, "thu.wav")
                        writeWav(out, all)
                        out to String.format(Locale.US, "Âm thanh %.1f giây, máy tạo mất %.1f giây.", all.size / 24000.0, took)
                    }
                    status = report
                    play(file)
                }
            },
        ) { Text("Đọc") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(status)
        Text("Thẻ thử nghiệm: [cười] [thở dài] [hắng giọng]. Model VieNeu-TTS v3 Nano và sea-g2p, giấy phép Apache-2.0.",
            style = MaterialTheme.typography.bodySmall)
    }
}
