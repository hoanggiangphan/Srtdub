package com.example.srtdub.data

import android.util.Base64
import com.example.srtdub.core.Role
import com.example.srtdub.core.SrtLine
import com.example.srtdub.core.VideoScript
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class GeminiClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    private class Retryable(message: String, val waitMs: Long? = null) : IOException(message)

    /** Gửi một nhóm dòng thoại kèm khung hình (JPEG) để đoán vai. Trả về index -> vai. */
    suspend fun classify(
        key: String, model: String, items: List<Pair<SrtLine, ByteArray?>>,
        onWait: (String) -> Unit = {},
    ): Map<Int, Role> {
        val parts = JSONArray().put(
            JSONObject().put(
                "text",
                "Đây là các dòng phụ đề của một video, mỗi dòng kèm khung hình tại lúc đó. " +
                    "Đoán giọng người NÓI là nam hay nữ, dựa trên hình ảnh, cách xưng hô và mạch hội thoại " +
                    "(người trong hình chưa chắc là người đang nói). " +
                    "Trả về JSON: [{\"index\": số, \"gender\": \"male\" hoặc \"female\"}]."
            )
        )
        for ((line, jpeg) in items) {
            parts.put(JSONObject().put("text", "Dòng ${line.index}: ${line.text}"))
            if (jpeg != null) parts.put(
                JSONObject().put(
                    "inlineData", JSONObject().put("mimeType", "image/jpeg")
                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                )
            )
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))

        return withRetry(onWait) {
            val answer = post(key, model, body)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw Retryable("Gemini không trả lời")
            val text = (0 until answer.length())
                .map { answer.getJSONObject(it) }
                .filterNot { it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }
            val array = runCatching {
                JSONArray(text.substring(text.indexOf('['), text.lastIndexOf(']') + 1))
            }.getOrElse { throw Retryable("Kết quả phân vai không đúng định dạng") }
            (0 until array.length()).associate {
                val o = array.getJSONObject(it)
                o.getInt("index") to if (o.getString("gender").lowercase() == "male") Role.MALE else Role.FEMALE
            }
        }
    }

    /** Chỉ chọn thẻ cho từng dòng; lời thoại không bị Gemini sửa. Trả về index -> tên thẻ. */
    suspend fun tagEmotions(
        key: String, model: String, lines: List<SrtLine>,
        onWait: (String) -> Unit = {},
    ): Map<Int, String> {
        val prompt = "Đây là phụ đề của một video, theo thứ tự. Dựa vào mạch hội thoại, chọn dòng nào nên có " +
            "tiếng \"cười\", \"thở dài\" hoặc \"hắng giọng\" trước khi nói. Chỉ chọn khi thật sự hợp, " +
            "phần lớn các dòng không cần. Trả về JSON: [{\"index\": số, \"tag\": \"...\"}], chỉ gồm các dòng được chọn.\n\n" +
            lines.joinToString("\n") { "${it.index}: ${it.text}" }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        return withRetry(onWait) {
            val answer = post(key, model, body)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw Retryable("Gemini không trả lời")
            val text = (0 until answer.length())
                .map { answer.getJSONObject(it) }
                .filterNot { it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }
            val array = runCatching {
                JSONArray(text.substring(text.indexOf('['), text.lastIndexOf(']') + 1))
            }.getOrElse { throw Retryable("Kết quả không đúng định dạng") }
            (0 until array.length()).associate {
                val o = array.getJSONObject(it)
                o.getInt("index") to o.optString("tag")
            }
        }
    }

    /** Dịch phụ đề sang tiếng Việt để thuyết minh. Trả về index -> câu dịch. */
    suspend fun translate(
        key: String, model: String, lines: List<SrtLine>,
        onWait: (String) -> Unit = {},
    ): Map<Int, String> {
        val prompt = "Dịch phụ đề video sau sang tiếng Việt để đọc thuyết minh: tự nhiên, đúng mạch hội thoại, " +
            "ngắn gọn để đọc kịp thời gian ghi trong ngoặc. Trả về JSON: [{\"index\": số, \"vi\": \"...\"}].\n\n" +
            lines.joinToString("\n") { "${it.index} (${(it.endMs - it.startMs) / 1000.0}s): ${it.text}" }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        return withRetry(onWait) {
            val answer = post(key, model, body)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw Retryable("Gemini không trả lời")
            val text = (0 until answer.length())
                .map { answer.getJSONObject(it) }
                .filterNot { it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }
            val array = runCatching {
                JSONArray(text.substring(text.indexOf('['), text.lastIndexOf(']') + 1))
            }.getOrElse { throw Retryable("Kết quả dịch không đúng định dạng") }
            (0 until array.length()).associate {
                val o = array.getJSONObject(it)
                o.getInt("index") to o.optString("vi")
            }
        }
    }

    class Upload(val name: String, val uri: String, val mime: String)

    private fun builder(key: String, url: String) = Request.Builder().url(url).header("x-goog-api-key", key)

    private suspend fun send(request: Request): Pair<String, String?> =
        http.newCall(request).await().let { reply ->
            if (reply.code !in 200..299) {
                val message = runCatching { JSONObject(reply.body).getJSONObject("error").getString("message") }
                    .getOrDefault(reply.body.take(200))
                throw ApiError("HTTP ${reply.code}: $message")
            }
            reply.body to reply.uploadUrl
        }

    /** Tải video lên Files API (lưu tạm trên Google) và đợi xử lý xong. */
    suspend fun upload(key: String, file: File, mime: String, onStatus: (String) -> Unit): Upload {
        onStatus("Đang gửi video lên Google (${file.length() / 1_000_000} MB)…")
        val start = builder(key, "https://generativelanguage.googleapis.com/upload/v1beta/files")
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", file.length().toString())
            .header("X-Goog-Upload-Header-Content-Type", mime)
            .post("""{"file":{"display_name":"srtdub"}}""".toRequestBody("application/json".toMediaType()))
            .build()
        val url = send(start).second ?: throw ApiError("Google không cho địa chỉ tải lên")
        val body = send(
            Request.Builder().url(url)
                .header("X-Goog-Upload-Offset", "0")
                .header("X-Goog-Upload-Command", "upload, finalize")
                .post(file.asRequestBody(mime.toMediaType()))
                .build()
        ).first
        var info = JSONObject(body).getJSONObject("file")
        var waited = 0
        while (info.optString("state") == "PROCESSING") {
            check(waited < 600) { "Google xử lý video quá lâu" }
            onStatus("Google đang xử lý video… ${waited}s")
            delay(5000)
            waited += 5
            info = JSONObject(send(builder(key, "https://generativelanguage.googleapis.com/v1beta/${info.getString("name")}").build()).first)
        }
        check(info.optString("state") != "FAILED") { "Google không đọc được video này" }
        return Upload(info.getString("name"), info.getString("uri"), mime)
    }

    suspend fun delete(key: String, upload: Upload) {
        send(builder(key, "https://generativelanguage.googleapis.com/v1beta/${upload.name}").delete().build())
    }

    /** Lấy lời thoại trong khoảng [fromMs, toMs) và dịch sang tiếng Việt. clip = false thì xem cả video. */
    suspend fun script(
        key: String, model: String, upload: Upload, fromMs: Long, toMs: Long, clip: Boolean,
        onWait: (String) -> Unit = {},
    ): List<SrtLine> {
        val prompt = "Xem video và ghi lại TẤT CẢ lời thoại theo thứ tự, không bỏ sót. " +
            "Ưu tiên phụ đề in trên hình; chỗ không có phụ đề thì nghe tiếng nói. " +
            "Dịch mỗi câu sang tiếng Việt tự nhiên, đúng ngữ cảnh và xưng hô, đủ ngắn để đọc kịp. " +
            "Câu vốn là tiếng Việt thì giữ nguyên. Bỏ qua logo, tiêu đề, quảng cáo chữ. " +
            "Mốc thời gian tính từ đầu video, dạng mm:ss.s, khớp lúc người ta bắt đầu và ngừng nói. " +
            "Trả về JSON: [{\"start\": \"00:01.2\", \"end\": \"00:03.4\", \"vi\": \"...\", " +
            "\"gender\": \"male\" hoặc \"female\"}]. Không có lời thoại thì trả về []."
        val video = JSONObject().put("file_data", JSONObject().put("file_uri", upload.uri).put("mime_type", upload.mime))
        if (clip) video.put(
            "video_metadata",
            JSONObject().put("start_offset", "${fromMs / 1000}s").put("end_offset", "${(toMs + 999) / 1000}s"),
        )
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(video).put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        return withRetry(onWait) {
            val candidate = post(key, model, body).optJSONArray("candidates")?.optJSONObject(0)
            val answer = candidate?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw Retryable("Gemini không trả lời")
            val text = (0 until answer.length())
                .map { answer.getJSONObject(it) }
                .filterNot { it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }
            val array = runCatching {
                JSONArray(text.substring(text.indexOf('['), text.lastIndexOf(']') + 1))
            }.getOrElse { throw Retryable("Kết quả không đúng định dạng (${candidate.optString("finishReason")})") }
            (0 until array.length()).mapNotNull {
                val o = array.getJSONObject(it)
                val start = VideoScript.parseTime(o.optString("start")) ?: return@mapNotNull null
                val end = VideoScript.parseTime(o.optString("end")) ?: return@mapNotNull null
                val vi = o.optString("vi").trim()
                if (vi.isEmpty()) return@mapNotNull null
                val role = if (o.optString("gender").lowercase() == "male") Role.MALE else Role.FEMALE
                SrtLine(0, start, maxOf(end, start + 300), vi, role)
            }
        }
    }

    private suspend fun <T> withRetry(onWait: (String) -> Unit, block: suspend () -> T): T {
        var backoff = 4_000L
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: IOException) {
                val permanent = e is ApiError
                if (permanent || attempt >= MAX_ATTEMPTS) throw e
                val wait = (e as? Retryable)?.waitMs ?: backoff
                onWait("${e.message?.take(80)} — thử lại lần $attempt sau ${wait / 1000}s")
                delay(wait)
                backoff = minOf(backoff * 2, 60_000L)
                attempt++
            }
        }
    }

    /** Lỗi không nên thử lại (sai key, sai model, request sai). */
    class ApiError(message: String) : IOException(message)

    private suspend fun post(key: String, model: String, body: JSONObject): JSONObject {
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val (code, text, retryAfter) = http.newCall(request).await()
        if (code in 200..299) return JSONObject(text)
        val message = runCatching { JSONObject(text).getJSONObject("error").getString("message") }
            .getOrDefault(text.take(200))
        if (code == 429 || code == 408 || code >= 500) {
            val seconds = retryAfter?.toDoubleOrNull()
                ?: Regex("\"retryDelay\"\\s*:\\s*\"([\\d.]+)s\"").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
            throw Retryable("HTTP $code: $message", seconds?.let { (it * 1000).toLong() + 1000 })
        }
        throw ApiError("HTTP $code: $message")
    }

    private data class Reply(val code: Int, val body: String, val retryAfter: String?, val uploadUrl: String? = null)

    private suspend fun Call.await(): Reply = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        Reply(it.code, it.body?.string().orEmpty(), it.header("Retry-After"), it.header("x-goog-upload-url"))
                    }
                    if (cont.isActive) cont.resume(reply)
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    private companion object { const val MAX_ATTEMPTS = 6 }
}
