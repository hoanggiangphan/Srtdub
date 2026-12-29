package com.example.vieneutest

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private object VietVoiceModel {
    private var engine: VietVoiceEngine? = null
    @Synchronized
    fun get(context: android.content.Context) = engine ?: VietVoiceEngine(context).also { engine = it }
}

@Composable
fun VietVoiceScreen(play: (File) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(hasVietVoice(context)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("Trời ơi, tui nói hoài mà ổng hổng chịu nghe.") }
    var samples by remember { mutableStateOf(listOf<Sample>()) }
    var sample by remember { mutableStateOf<Sample?>(null) }
    var area by remember { mutableStateOf("southern") }
    var menu by remember { mutableStateOf(false) }
    var ownFile by remember { mutableStateOf<File?>(null) }
    var ownText by remember { mutableStateOf("") }
    LocalView.current.keepScreenOn = busy

    LaunchedEffect(ready) {
        if (ready) runCatching { withContext(Dispatchers.IO) { vietVoiceSamples(context) } }
            .onSuccess { samples = it; sample = it.firstOrNull { s -> s.area == area } ?: it.firstOrNull() }
            .onFailure { status = "Lỗi đọc danh sách giọng: ${it.message}" }
    }

    fun task(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                status = "Lỗi: ${e.javaClass.simpleName}: ${e.message}"
            }
            busy = false
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task {
            ownFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "giong_mau").also { file ->
                    context.contentResolver.openInputStream(uri)!!.use { i -> file.outputStream().use { i.copyTo(it) } }
                }
            }
            status = "Đã chọn giọng mẫu. Hãy gõ đúng lời trong đoạn ghi âm."
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!ready) {
            Text("Cần tải model một lần (dung lượng lớn, dùng Wi-Fi và để trống vài GB). Giữ app mở.")
            Button(enabled = !busy, onClick = {
                task {
                    val archive = File(context.filesDir, "vietvoice.tar")
                    if (!archive.exists()) downloadFile(VIETVOICE_URL, archive) { status = it }
                    status = "Đang giải nén…"
                    withContext(Dispatchers.IO) { installVietVoice(context, archive) }
                    ready = true
                    status = "Tải xong. Bạn có thể tắt mạng."
                }
            }) { Text("Tải model VietVoice") }
        }
        OutlinedTextField(text, { text = it }, label = { Text("Câu cần đọc") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("southern" to "Nam", "central" to "Trung", "northern" to "Bắc").forEach { (id, name) ->
                FilterChip(area == id, {
                    area = id
                    sample = samples.firstOrNull { it.area == id }
                }, { Text("Miền $name") })
            }
        }
        Box {
            OutlinedButton(onClick = { menu = true }) { Text("Giọng: ${sample?.label ?: "…"} ▾") }
            DropdownMenu(menu, { menu = false }) {
                samples.filter { it.area == area }.take(60).forEach { s ->
                    DropdownMenuItem(text = { Text(s.label) }, onClick = { sample = s; ownFile = null; menu = false })
                }
            }
        }
        OutlinedButton(onClick = { pick.launch(arrayOf("audio/*")) }, enabled = !busy) {
            Text(if (ownFile == null) "Clone: chọn đoạn ghi âm 3–8 giây" else "Đang dùng giọng mẫu riêng")
        }
        if (ownFile != null) {
            OutlinedTextField(ownText, { ownText = it }, label = { Text("Lời trong đoạn ghi âm (gõ đúng từng chữ)") }, modifier = Modifier.fillMaxWidth())
            Text("Chỉ dùng giọng của bạn hoặc của người đã đồng ý.")
        }
        Button(
            enabled = ready && !busy && text.isNotBlank() && (if (ownFile != null) ownText.isNotBlank() else sample != null),
            onClick = {
                task {
                    status = "Đang nạp model…"
                    val input = text
                    val refFile = ownFile ?: sample!!.file
                    val refText = if (ownFile != null) ownText else sample!!.text
                    val (file, report) = withContext(Dispatchers.Default) {
                        val engine = VietVoiceModel.get(context)
                        val start = System.nanoTime()
                        val audio = engine.infer(input, refFile, refText, { msg -> scope.launch { status = msg } }, { ensureActive() })
                        val took = (System.nanoTime() - start) / 1e9
                        val out = File(context.cacheDir, "vietvoice.wav")
                        writeWav(out, audio)
                        out to String.format(Locale.US, "Âm thanh %.1f giây, máy tạo mất %.1f giây.", audio.size / 24000.0, took)
                    }
                    kotlinx.coroutines.delay(100)
                    status = report
                    play(file)
                }
            },
        ) { Text("Đọc") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(status)
        Text("VietVoice-TTS chạy khá nặng, một câu có thể mất vài phút. Số đọc bằng chữ số nên viết thành chữ.")
    }
}
