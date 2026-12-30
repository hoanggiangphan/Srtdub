package com.example.bilitm

import android.annotation.SuppressLint
import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.srtdub.core.SrtParser
import com.example.srtdub.data.PACES
import com.example.srtdub.data.Settings
import com.example.srtdub.data.SettingsStore
import com.example.srtdub.offline.OfflineTts
import com.example.srtdub.offline.Speed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val HOME = "https://m.bilibili.com/"
private const val LOGIN = "https://passport.bilibili.com/h5-app/passport/login"

class DubViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    val tts = OfflineTts(app)
    val dubbing = Dubbing(app, tts, viewModelScope)
    var settings by mutableStateOf(Settings()); private set
    var ready by mutableStateOf(tts.hasModel()); private set
    var working by mutableStateOf(false); private set
    var waitForVoice by mutableStateOf(true)
    var volume by mutableStateOf(0.15f)
    val voices: List<String> by lazy { runCatching { tts.voiceNames() }.getOrDefault(emptyList()) }

    init { viewModelScope.launch { settings = store.load() } }

    private fun task(block: suspend () -> Unit) {
        if (working) return
        working = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                dubbing.status = "Lỗi: ${e.message}"
            } finally {
                working = false
            }
        }
    }

    fun save(value: Settings) = task { store.save(value); settings = value; dubbing.status = "Đã lưu" }

    fun download() = task {
        tts.download { msg -> viewModelScope.launch { dubbing.status = msg } }
        ready = true
        dubbing.status = "Đã tải xong model giọng"
    }

    fun dubBilibili(web: WebView) {
        val id = Bili.videoId(web.url.orEmpty())
        if (!ready) dubbing.status = "Hãy bấm Cài đặt → Tải model giọng trước"
        else if (id == null) dubbing.status = "Hãy mở một video (địa chỉ có mã BV…) rồi bấm lại"
        else task {
            dubbing.stop()
            dubbing.status = "Đang lấy phụ đề…"
            val agent = web.settings.userAgentString
            val subtitles = Bili.subtitles(id.first, id.second, agent)
            // Người dùng đã chuyển video khác trong lúc chờ thì thôi
            if (Bili.videoId(web.url.orEmpty()) == id) {
                dubbing.start(web, subtitles.lines, subtitles.language, settings, waitForVoice, volume)
            }
        }
    }

    fun dubSrt(web: WebView, bytes: ByteArray) {
        val lines = SrtParser.parse(SrtParser.decode(bytes))
        if (!ready) dubbing.status = "Hãy tải model giọng trước"
        else if (lines.isEmpty()) dubbing.status = "File .srt không có câu nào"
        else {
            val chinese = lines.take(20).any { line -> line.text.any { it in '\u4e00'..'\u9fff' } }
            dubbing.start(web, lines, if (chinese) "zh" else null, settings, waitForVoice, volume)
        }
    }

    override fun onCleared() = dubbing.stop()
}

class MainActivity : ComponentActivity() {
    private val model: DubViewModel by viewModels()
    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var fullscreen: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Chữ trên thanh trạng thái màu tối để đọc được trên nền sáng
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            // Chặn các link bilibili:// đòi mở app ngoài
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.scheme !in listOf("http", "https")

            private var video: Pair<String, Int>? = null
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                val id = Bili.videoId(url)
                if (id != video) {
                    video = id
                    model.dubbing.stop()
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullscreen = view
                fullscreenCallback = callback
                root.addView(view, ViewGroup.LayoutParams(-1, -1))
                view.setBackgroundColor(android.graphics.Color.BLACK)
            }

            override fun onHideCustomView() {
                fullscreen?.let { root.removeView(it) }
                fullscreen = null
                fullscreenCallback = null
            }
        }
        web.loadUrl(HOME)

        root = FrameLayout(this)
        val compose = androidx.compose.ui.platform.ComposeView(this)
        compose.setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { Screen(model, web) } } }
        root.addView(compose, ViewGroup.LayoutParams(-1, -1))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreen != null -> fullscreenCallback?.onCustomViewHidden()
                    web.canGoBack() -> web.goBack()
                    else -> finish()
                }
            }
        })
    }

    override fun onStop() {
        model.dubbing.stop()
        web.onPause()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        web.onResume()
    }

    override fun onDestroy() {
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }
}

@Composable
private fun Screen(model: DubViewModel, web: WebView) {
    var address by remember { mutableStateOf("") }
    var settingsOpen by remember { mutableStateOf(!model.ready) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val pickSrt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
            .onSuccess { model.dubSrt(web, it) }
            .onFailure { model.dubbing.status = "Không đọc được file" }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                address, { address = it }, placeholder = { Text("Dán link hoặc mã BV") },
                singleLine = true, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                val url = Regex("""https?://\S+""").find(address)?.value
                    ?: Bili.videoId(address)?.let { HOME + "video/" + it.first }
                if (url != null && url.startsWith("http")) web.loadUrl(url.replace("http://", "https://"))
                else model.dubbing.status = "Link không hợp lệ"
            }) { Text("Mở") }
            OutlinedButton(onClick = { settingsOpen = true }) { Text("⚙") }
        }
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (model.dubbing.subtitle.isNotBlank()) Text(model.dubbing.subtitle, style = MaterialTheme.typography.titleMedium, maxLines = 3)
            if (model.dubbing.status.isNotBlank()) Text(model.dubbing.status, style = MaterialTheme.typography.bodySmall, maxLines = 3)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (model.dubbing.running) Button(onClick = { model.dubbing.stop() }) { Text("Dừng") }
                else Button(onClick = { model.dubBilibili(web) }, enabled = !model.working) { Text("Thuyết minh") }
                OutlinedButton(onClick = { pickSrt.launch(arrayOf("*/*")) }) { Text(".srt") }
                OutlinedButton(onClick = { web.loadUrl(LOGIN) }) { Text("Đăng nhập", maxLines = 1) }
            }
        }
    }
    if (settingsOpen) SettingsDialog(model) { settingsOpen = false }
}

@Composable
private fun SettingsDialog(model: DubViewModel, close: () -> Unit) {
    var draft by remember(model.settings) { mutableStateOf(model.settings) }
    AlertDialog(
        onDismissRequest = close,
        confirmButton = { TextButton(onClick = { model.save(draft); close() }) { Text("Lưu") } },
        dismissButton = { TextButton(onClick = close) { Text("Đóng") } },
        title = { Text("Cài đặt") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (model.ready) Text("✓ Đã có model giọng")
                else Button(onClick = model::download, enabled = !model.working) { Text("Tải model giọng (~280 MB)") }
                if (model.dubbing.status.isNotBlank()) Text(model.dubbing.status, style = MaterialTheme.typography.bodySmall)
                Choice("Giọng", model.voices, draft.femaleVoice) { draft = draft.copy(femaleVoice = it) }
                Choice("Tốc độ tạo", Speed.entries.map { it.label }, draft.speed) { draft = draft.copy(speed = it) }
                Choice("Nhịp đọc", PACES.keys.toList(), draft.pace) { draft = draft.copy(pace = it) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(model.waitForVoice, { model.waitForVoice = it })
                    Text("Tạm dừng video khi giọng chưa kịp")
                }
                Text("Tiếng gốc: ${(model.volume * 100).toInt()}%")
                Slider(model.volume, { model.volume = it })
                OutlinedTextField(
                    draft.apiKey, { draft = draft.copy(apiKey = it) }, label = { Text("Gemini API Key (không bắt buộc)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
                Text(
                    "Có key: Gemini dịch hay hơn (gửi phụ đề lên Google). Không có: dịch ngay trên máy, câu chữ cứng hơn.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}

@Composable
private fun Choice(label: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: $selected ▾") }
        DropdownMenu(open, { open = false }) {
            options.forEach { DropdownMenuItem(text = { Text(it) }, onClick = { onSelect(it); open = false }) }
        }
    }
}
