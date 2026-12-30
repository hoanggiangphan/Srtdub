package com.example.srtdub.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.srtdub.core.Role
import com.example.srtdub.core.SrtLine
import com.example.srtdub.core.Turn
import com.example.srtdub.offline.Speed
import com.example.srtdub.data.PACES
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel) {
    val context = LocalContext.current
    LocalView.current.keepScreenOn = vm.busy

    val pickSrt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openSrt(uri)
    }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openVideo(uri)
    }
    var toMusic by rememberSaveable { mutableStateOf(false) }
    val askWrite = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.export(toMusic) else vm.message("Cần quyền ghi bộ nhớ để lưu file")
    }
    val askVideo = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.message(if (ok) "Đã cấp quyền, bấm lại nút video" else "Cần quyền ghi bộ nhớ để lưu file")
    }
    fun export() {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) askWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else vm.export(toMusic)
    }

    // Android 9 trở xuống cần quyền ghi trước khi lưu video
    fun video(action: () -> Unit) {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) askVideo.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else action()
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("SRT Lồng Tiếng") }) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)) {
                    if (vm.busy) {
                        val p = vm.progress
                        if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    }
                    if (vm.status.isNotBlank()) Text(vm.status, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = toMusic,
                            onClick = { toMusic = !toMusic },
                            label = { Text(if (toMusic) "Lưu vào Music" else "Lưu vào Downloads") },
                        )
                        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                        if (vm.busy) OutlinedButton(onClick = vm::cancel) { Text("Hủy") }
                        else Button(onClick = { export() }, enabled = vm.lines.isNotEmpty()) { Text("Xuất MP3") }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "settings") { if (vm.loaded) SettingsCard(vm) }
            item(key = "files") {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { pickSrt.launch(arrayOf("*/*")) }, enabled = !vm.busy) { Text("Chọn .srt") }
                        OutlinedButton(onClick = { pickVideo.launch(arrayOf("video/*")) }, enabled = !vm.busy) {
                            Text(if (vm.videoUri == null) "Chọn video" else "Đổi video")
                        }
                    }
                    if (vm.srtName.isNotBlank()) Text("${vm.srtName} • ${vm.turns.size} lượt thoại")
                    if (vm.videoUri != null) {
                        Button(onClick = { video(vm::autoDub) }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                            Text("✨ Tự động thuyết minh video")
                        }
                        Text(
                            "Video được gửi lên Google để lấy lời và dịch. Tiếng gốc còn ${(vm.originalVolume * 100).toInt()}%.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Slider(vm.originalVolume, { vm.originalVolume = it }, enabled = !vm.busy)
                        if (vm.lines.isNotEmpty()) {
                            OutlinedButton(onClick = { video(vm::exportVideo) }, enabled = !vm.busy) {
                                Text("Xuất lại video (sau khi sửa lời)")
                            }
                        }
                    }
                    if (vm.lines.isNotEmpty()) {
                        Row {
                            TextButton(onClick = vm::insertTags, enabled = !vm.busy) { Text("Tự chèn thẻ cảm xúc") }
                            TextButton(onClick = vm::removeTags, enabled = !vm.busy) { Text("Xóa thẻ") }
                        }
                    }
                    if (vm.videoUri != null && vm.lines.isNotEmpty()) {
                        TextButton(onClick = vm::autoAssignRoles, enabled = !vm.busy) {
                            Text("Tự phân vai Nam/Nữ bằng Gemini Vision")
                        }
                    }
                }
            }
            items(vm.turns, key = { it.id }) { turn -> TurnCard(vm, turn) }
        }
    }
}

@Composable
private fun SettingsCard(vm: MainViewModel) {
    var open by rememberSaveable { mutableStateOf(!vm.offlineReady) }
    var draft by remember(vm.settings) { mutableStateOf(vm.settings) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { open = !open }) { Text(if (open) "Cài đặt ▲" else "Cài đặt ▼") }
            if (open) {
                if (vm.offlineReady) Text("✓ Đã có model giọng đọc")
                else Button(onClick = vm::downloadOffline, enabled = !vm.busy) { Text("Tải model giọng (~280 MB)") }
                Choice("Giọng nam", vm.voiceNames, draft.maleVoice) { draft = draft.copy(maleVoice = it) }
                Choice("Giọng nữ", vm.voiceNames, draft.femaleVoice) { draft = draft.copy(femaleVoice = it) }
                Choice("Tốc độ tạo", Speed.entries.map { it.label }, draft.speed) { draft = draft.copy(speed = it) }
                Choice("Nhịp đọc", PACES.keys.toList(), draft.pace) { draft = draft.copy(pace = it) }
                Text(
                    "Nếu bị lặp chữ: bấm Tạo lại ở câu đó, chọn tốc độ Kỹ hoặc nhịp Rất gọn. " +
                    "Siêu nhanh có thể kém tự nhiên hơn. Thêm thẻ [cười] [thở dài] [hắng giọng] vào lời thoại để có cảm xúc.",
                    style = MaterialTheme.typography.bodySmall,
                )
                CloneSection(vm)
                Text("Cho tự phân vai và chọn thẻ cảm xúc (không bắt buộc):", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value = draft.apiKey, onValueChange = { draft = draft.copy(apiKey = it) },
                    label = { Text("Gemini API Key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.visionModel, onValueChange = { draft = draft.copy(visionModel = it) },
                    label = { Text("Model phân vai (Vision)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveSettings(draft); open = false }, enabled = !vm.busy) { Text("Lưu") }
                    TextButton(onClick = vm::clearCache, enabled = !vm.busy) { Text("Xóa cache âm thanh") }
                }
            }
        }
    }
}

@Composable
private fun CloneSection(vm: MainViewModel) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pickCloneSource(uri)
    }
    var name by rememberSaveable { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }
    Text("Clone giọng từ file ghi âm", style = MaterialTheme.typography.titleMedium)
    Text(
        "Dùng đoạn 5–10 giây, một người nói rõ, không nhạc nền, không ồn.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(onClick = { pick.launch(arrayOf("audio/*", "video/*")) }, enabled = !vm.busy) {
        Text(vm.cloneSource?.second ?: "Chọn file âm thanh")
    }
    OutlinedTextField(
        value = name, onValueChange = { name = it }, label = { Text("Đặt tên giọng") },
        singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(agreed, { agreed = it })
        Text("Đây là giọng của tôi, hoặc người nói đã đồng ý", style = MaterialTheme.typography.bodySmall)
    }
    Button(
        onClick = { vm.cloneVoice(name) },
        enabled = !vm.busy && vm.offlineReady && vm.cloneSource != null && agreed,
    ) { Text("Tạo giọng clone") }
    vm.clonedNames.forEach { voice ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(voice, Modifier.weight(1f))
            TextButton(onClick = { vm.deleteClone(voice) }, enabled = !vm.busy) { Text("Xóa") }
        }
    }
}

@Composable
private fun Choice(label: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        OutlinedButton(onClick = { expanded = true }) { Text("$label: $selected ▾") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { onSelect(option); expanded = false })
            }
        }
    }
}

private fun time(ms: Long) = String.format(
    Locale.US, "%02d:%02d.%01d", ms / 60_000, ms / 1000 % 60, ms % 1000 / 100,
)

@Composable
private fun TurnCard(vm: MainViewModel, turn: Turn) {
    val ready = vm.isReady(turn)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "#${turn.id}  ${time(turn.startMs)} – ${time(turn.endMs)}" + if (ready) "  ✓ đã tạo" else "",
                style = MaterialTheme.typography.labelLarge,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Role.entries.forEach { role ->
                    FilterChip(
                        selected = turn.role == role,
                        onClick = { vm.setRole(turn, role) },
                        enabled = !vm.busy,
                        label = { Text(role.label) },
                    )
                }
            }
            turn.lines.forEach { LineEditor(vm, it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.playTurn(turn, false) }, enabled = !vm.busy) { Text("Nghe thử") }
                OutlinedButton(onClick = { vm.playTurn(turn, true) }, enabled = !vm.busy && ready) { Text("Tạo lại") }
            }
        }
    }
}

@Composable
private fun LineEditor(vm: MainViewModel, line: SrtLine) {
    var more by rememberSaveable(line.index) { mutableStateOf(false) }
    OutlinedTextField(
        value = line.text, onValueChange = { vm.update(line.copy(text = it)) },
        label = { Text("Dòng ${line.index}") }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth(),
    )
    Row {
        TextButton(onClick = { more = !more }) { Text(if (more) "Thu gọn" else "Thẻ / vai") }
        if (vm.videoUri != null) TextButton(onClick = { vm.showFrame(line) }, enabled = !vm.busy) { Text("Xem hình") }
    }
    vm.preview?.let { (index, bitmap) ->
        if (index == line.index) Image(bitmap.asImageBitmap(), "Khung hình", Modifier.fillMaxWidth())
    }
    if (!more) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("[cười]", "[thở dài]").forEach { tag ->
            OutlinedButton(
                onClick = { vm.update(line.copy(text = "${line.text.trimEnd()} $tag")) },
                enabled = !vm.busy,
            ) { Text(tag) }
        }
    }
    TextButton(
        onClick = {
            val other = if (line.role == Role.MALE) Role.FEMALE else Role.MALE
            vm.update(line.copy(role = other))
        },
        enabled = !vm.busy,
    ) { Text("Đổi vai riêng dòng này (đang là ${line.role.label})") }
}
