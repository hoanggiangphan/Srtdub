package com.example.bilitm

import android.webkit.CookieManager
import com.example.srtdub.core.SrtLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class Subtitles(val language: String, val lines: List<SrtLine>)

/** Lấy phụ đề CC của video qua API web của Bilibili (dùng cookie đăng nhập trong WebView). */
object Bili {
    private val video = Regex("""BV[0-9A-Za-z]{10}""")

    fun videoId(url: String): Pair<String, Int>? {
        val id = video.find(url)?.value ?: return null
        val page = Regex("""[?&]p=(\d+)""").find(url)?.groupValues?.get(1)?.toInt() ?: 1
        return id to page
    }

    private fun get(url: String, userAgent: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Referer", "https://www.bilibili.com/")
        // Chỉ gửi cookie cho đúng máy chủ API
        if (connection.url.host == "api.bilibili.com") {
            CookieManager.getInstance().getCookie("https://api.bilibili.com")
                ?.let { connection.setRequestProperty("Cookie", it) }
        }
        return try {
            check(connection.responseCode == 200) { "Bilibili trả lỗi HTTP ${connection.responseCode}" }
            JSONObject(connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private fun data(json: JSONObject): JSONObject {
        check(json.optInt("code", -1) == 0) { "Bilibili: ${json.optString("message")} (${json.optInt("code")})" }
        return json.getJSONObject("data")
    }

    suspend fun subtitles(id: String, page: Int, userAgent: String): Subtitles = withContext(Dispatchers.IO) {
        val info = data(get("https://api.bilibili.com/x/web-interface/view?bvid=$id", userAgent))
        val cid = info.optJSONArray("pages")?.optJSONObject(page - 1)?.optLong("cid") ?: info.getLong("cid")
        val player = data(get("https://api.bilibili.com/x/player/wbi/v2?bvid=$id&cid=$cid", userAgent))
        val list = player.optJSONObject("subtitle")?.optJSONArray("subtitles")
        val all = (0 until (list?.length() ?: 0)).map { list!!.getJSONObject(it) }
            .filter { it.optString("subtitle_url").isNotBlank() }
        if (all.isEmpty()) {
            error(
                if (player.optBoolean("need_login_subtitle")) "Video này cần đăng nhập mới lấy được phụ đề. Bấm Đăng nhập rồi thử lại."
                else "Video này không có phụ đề CC (chữ in sẵn trên hình thì chưa đọc được)."
            )
        }
        val chosen = all.firstOrNull { "zh" in it.optString("lan") }
            ?: all.firstOrNull { "en" in it.optString("lan") } ?: all.first()
        var url = chosen.getString("subtitle_url")
        if (url.startsWith("//")) url = "https:$url"
        url = url.replace("http://", "https://")
        val body = get(url, userAgent).getJSONArray("body")
        val lines = (0 until body.length()).mapNotNull {
            val o = body.getJSONObject(it)
            val text = o.optString("content").replace('\n', ' ').trim()
            if (text.isEmpty()) null
            else SrtLine(0, (o.getDouble("from") * 1000).toLong(), (o.getDouble("to") * 1000).toLong(), text)
        }.sortedBy { it.startMs }.mapIndexed { i, line -> line.copy(index = i + 1) }
        check(lines.isNotEmpty()) { "Phụ đề trống" }
        Subtitles(chosen.optString("lan"), lines)
    }
}
