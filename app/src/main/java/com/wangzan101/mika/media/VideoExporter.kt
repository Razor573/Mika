package com.wangzan101.mika.media

import android.content.Context
import com.wangzan101.mika.core.cap.video.SavedVideo
import com.wangzan101.mika.core.workspace.FileNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** 把一段视频存到手机的「影片/Mika」(见 [MediaStoreWriter])。 */
class VideoExporter(private val context: Context) {
    suspend fun save(input: InputStream, mime: String, name: String): SavedVideo = withContext(Dispatchers.IO) {
        val writer = MediaStoreWriter.movies(context)
        val display = FileNames.withExtension(name, extensionOf(mime))
        val written = writer.copy(input, display, mime)
        val actual = writer.displayName(written.uri) ?: display
        SavedVideo("${writer.directory}/$actual", written.uri.toString(), written.result)
    }

    private fun extensionOf(mime: String): String = when (mime.substringAfter('/', "").lowercase()) {
        "webm" -> "webm"
        "quicktime" -> "mov"
        "x-matroska" -> "mkv"
        "3gpp" -> "3gp"
        else -> "mp4"
    }
}
