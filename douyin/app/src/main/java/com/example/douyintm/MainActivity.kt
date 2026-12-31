package com.example.douyintm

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
import androidx.activity.compose.setContent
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
import com.example.srtdub.data.PACES
import com.example.srtdub.data.Settings
import com.example.srtdub.data.SettingsStore
import com.example.srtdub.offline.OfflineTts
import com.example.srtdub.offline.Speed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val HOME = "https://www.douyin.com/"

private val VIDEO_ID = Regex("""(?:/video/|modal_id=)(\d{15,})""")
private fun videoId(url: String?) = VIDEO_ID.find(url.orEmpty())?.groupValues?.get(1)

/** Link có mã video thì mở trang chia sẻ: trang này phát được trên điện thoại. */
private fun shareUrl(url: String) = videoId(url)?.let { "https://www.iesdouyin.com/share/video/$it/" } ?: url

private fun isMedia(url: String) = url.startsWith("https://") &&
    ("mime_type=video_mp4" in url || "/aweme/v1/play" in url || "media-audio" in url)

class DubViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    val tts = OfflineTts(app)
    val dubbing = Dubbing(app, tts, viewModelScope)
    var settings by mutableStateOf(Settings()); private set
    private val speech = Speech(app)
    var ready by mutableStateOf(tts.hasModel() && speech.hasModel()); private set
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
        val report: (String) -> Unit = { msg -> viewModelScope.launch { dubbing.status = msg } }
        tts.download(report)
        speech.download(report)
        ready = true
        dubbing.status = "Đã tải xong model"
    }

    /** Địa chỉ file video/âm thanh mà trang đã tải, dùng khi thẻ video chỉ cho địa chỉ blob. */
    val media = java.util.concurrent.CopyOnWriteArrayList<String>()

    fun dub(web: WebView) {
        if (!ready) {
            dubbing.status = "Hãy bấm ⚙ → Tải model trước"
            return
        }
        val page = web.url.orEmpty()
        web.evaluateJavascript(
            "(function(){var v=document.querySelector('video');if(!v)return '';v.pause();return v.currentSrc||''})()",
        ) { result ->
            val direct = runCatching { org.json.JSONArray("[$result]").getString(0) }.getOrDefault("")
                .replace("http://", "https://")
            val source = direct.takeIf { it.startsWith("https://") }
                ?: media.lastOrNull { "media-audio" in it } ?: media.lastOrNull()
            if (source == null) dubbing.status = "Chưa thấy video. Hãy bấm phát video rồi bấm lại."
            else prepare(web, page, source)
        }
    }

    private fun prepare(web: WebView, page: String, source: String) = task {
        dubbing.stop()
        val file = java.io.File(getApplication<Application>().cacheDir, "source.mp4")
        file.delete()
        val headers = buildMap {
            put("User-Agent", web.settings.userAgentString)
            put("Referer", page)
            CookieManager.getInstance().getCookie(source)?.let { put("Cookie", it) }
        }
        dubbing.status = "Đang tải video…"
        val report: (String) -> Unit = { msg -> viewModelScope.launch { if (working) dubbing.status = msg } }
        val lines = try {
            fetchFile(source, file, headers) { report("Đang tải video: $it MB") }
            report("Đang nghe tiếng Trung…")
            speech.recognize(file, report)
        } finally {
            file.delete()
        }
        check(lines.isNotEmpty()) { "Không nghe được lời nói tiếng Trung nào trong video" }
        // Người dùng đã chuyển video khác trong lúc chờ thì thôi
        if (videoId(web.url) == videoId(page)) {
            web.evaluateJavascript(
                "(function(){var v=document.querySelector('video');if(v){v.currentTime=0;v.play()}})()", null,
            )
            dubbing.start(web, lines, "zh", settings, waitForVoice, volume)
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
            // Chặn các link đòi mở app Douyin
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.scheme !in listOf("http", "https")

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                val url = request.url.toString()
                if (isMedia(url)) model.media.add(url)
                return null
            }

            private var video: String? = null
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                val id = videoId(url)
                if (id != video) {
                    video = id
                    model.media.clear()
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
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                address, { address = it }, placeholder = { Text("Dán link Douyin") },
                singleLine = true, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                // Nội dung "chia sẻ" của Douyin có lẫn chữ, chỉ lấy phần link
                val url = Regex("""https?://[A-Za-z0-9._~:/?#\[\]@!&'()*+,;=%-]+""").find(address)?.value
                if (url != null) {
                    model.media.clear()
                    web.loadUrl(shareUrl(url.replace("http://", "https://")))
                } else model.dubbing.status = "Link không hợp lệ"
            }) { Text("Mở") }
            OutlinedButton(onClick = { settingsOpen = true }) { Text("⚙") }
        }
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (model.dubbing.subtitle.isNotBlank()) Text(model.dubbing.subtitle, style = MaterialTheme.typography.titleMedium, maxLines = 3)
            if (model.dubbing.status.isNotBlank()) Text(model.dubbing.status, style = MaterialTheme.typography.bodySmall, maxLines = 3)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (model.dubbing.running) Button(onClick = { model.dubbing.stop() }) { Text("Dừng") }
                else Button(onClick = { model.dub(web) }, enabled = !model.working) { Text("Thuyết minh") }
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
                if (model.ready) Text("✓ Đã có đủ model")
                else Button(onClick = model::download, enabled = !model.working) { Text("Tải model giọng và nhận dạng (~520 MB)") }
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
                    "Có key: Gemini dịch hay hơn (gửi lời thoại lên Google). Không có: dịch ngay trên máy, câu chữ cứng hơn.",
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
