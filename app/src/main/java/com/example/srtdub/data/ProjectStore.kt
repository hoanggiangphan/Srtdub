package com.example.srtdub.data

import android.content.Context
import com.example.srtdub.core.Role
import com.example.srtdub.core.SrtLine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** Tự lưu chỉnh sửa; mở lại đúng file .srt đó sẽ khôi phục. */
class ProjectStore(context: Context) {
    private val dir = File(context.filesDir, "projects").apply { mkdirs() }

    fun save(id: String, lines: List<SrtLine>) {
        val array = JSONArray()
        lines.forEach {
            array.put(
                JSONObject().put("i", it.index).put("s", it.startMs).put("e", it.endMs)
                    .put("t", it.text).put("r", it.role.name).put("y", it.style).put("n", it.noMerge)
            )
        }
        File(dir, "$id.json").writeText(array.toString())
    }

    fun load(id: String): List<SrtLine>? = runCatching {
        val array = JSONArray(File(dir, "$id.json").readText())
        (0 until array.length()).map {
            val o = array.getJSONObject(it)
            SrtLine(
                o.getInt("i"), o.getLong("s"), o.getLong("e"), o.getString("t"),
                Role.valueOf(o.getString("r")), o.getString("y"), o.getBoolean("n"),
            )
        }
    }.getOrNull()
}
