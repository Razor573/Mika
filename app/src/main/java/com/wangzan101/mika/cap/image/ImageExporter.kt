package com.wangzan101.mika.cap.image

import android.content.Context
import com.wangzan101.mika.core.cap.image.SavedImage
import com.wangzan101.mika.core.workspace.FileNames
import com.wangzan101.mika.media.MediaStoreWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/** 把一张图片存到手机的「相册/Mika」(见 [MediaStoreWriter])。 */
class ImageExporter(private val context: Context) {
    /** [name] 是想要的文件名;系统重名时自动加序号。返回相册里的实际名字和 content URI。 */
    suspend fun save(bytes: ByteArray, mime: String, name: String): SavedImage = withContext(Dispatchers.IO) {
        val writer = MediaStoreWriter.pictures(context)
        val display = FileNames.withExtension(name, extensionOf(mime))
        val uri = writer.copy(ByteArrayInputStream(bytes), display, mime).uri
        val actual = writer.displayName(uri) ?: display
        SavedImage("${writer.directory}/$actual", uri.toString(), bytes.size.toLong())
    }

    private fun extensionOf(mime: String): String = when (mime.substringAfter('/', "").lowercase()) {
        "jpeg", "jpg" -> "jpg"
        "webp" -> "webp"
        "gif" -> "gif"
        else -> "png"
    }
}
