package com.wangzan101.mika.media

import android.content.Context
import com.wangzan101.mika.core.workspace.FileNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * 分享前把工作区里的一个文件(图片、视频)复制到「下载/Mika/share」:MediaStore 的 content URI 可以被对方 App 读取,
 * 不需要 FileProvider,也不需要存储权限。复制出来的是独立的一份,任务结束、工作区被清理后对方仍能读。
 */
class ShareFileExporter(private val context: Context) {
    suspend fun save(bytes: ByteArray, mime: String, name: String): ShareableFile =
        ByteArrayInputStream(bytes).use { save(it, mime, name) }

    /** 边读边写,不把整个文件读进内存(视频可以有几百 MB);协程取消时删掉写了一半的副本。 */
    suspend fun save(input: InputStream, mime: String, name: String): ShareableFile = withContext(Dispatchers.IO) {
        val display = FileNames.withExtension(name, shareExtension(mime))
        ShareableFile(MediaStoreWriter.shareCopies(context).copy(input, display, mime).uri, mime)
    }
}

/** 没有扩展名的分享文件按 MIME 补一个;认不出的图片按 png、视频按 mp4。 */
internal fun shareExtension(mime: String): String {
    val type = mime.substringBefore('/').lowercase()
    return when (mime.substringAfter('/', "").lowercase()) {
        "jpeg", "jpg" -> "jpg"
        "webp" -> "webp"
        "gif" -> "gif"
        "png" -> "png"
        "webm" -> "webm"
        "quicktime" -> "mov"
        "x-matroska" -> "mkv"
        "3gpp" -> "3gp"
        "mp4" -> "mp4"
        else -> if (type == "video") "mp4" else "png"
    }
}
