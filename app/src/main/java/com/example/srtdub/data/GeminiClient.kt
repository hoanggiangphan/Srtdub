package com.example.srtdub.data

import android.util.Base64
import com.example.srtdub.core.Role
import com.example.srtdub.core.SrtLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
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

    private data class Reply(val code: Int, val body: String, val retryAfter: String?)

    private suspend fun Call.await(): Reply = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        Reply(it.code, it.body?.string().orEmpty(), it.header("Retry-After"))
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
