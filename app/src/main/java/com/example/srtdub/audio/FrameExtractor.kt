package com.example.srtdub.audio

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.Closeable

/** Không thread-safe: mỗi công việc tạo một instance riêng và gọi trên Dispatchers.IO. */
class FrameExtractor(context: Context, uri: Uri) : Closeable {
    private val retriever = MediaMetadataRetriever().apply { setDataSource(context, uri) }

    val durationMs: Long =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L

    fun frame(atMs: Long): Bitmap? {
        val full = retriever.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
        val scale = 512f / maxOf(full.width, full.height)
        if (scale >= 1f) return full
        return Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
    }

    fun jpeg(atMs: Long): ByteArray? = frame(atMs)?.let { bmp ->
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
    }

    override fun close() = retriever.release()
}
