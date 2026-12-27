package com.wangzan101.mika.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 往 MediaStore 的一个集合 [collection]、一个相对目录(如 `Pictures/Mika`)里写文件,不需要存储权限。
 * 存相册、存音乐库、存影片库、存下载、分享前的副本、浏览器下载都走这里,流程只有这一份:
 * 先建一条待发布(IS_PENDING)的记录,写完才发布,别的 App 看不到半个文件;写入失败或被取消就删掉这条记录;
 * 重名由系统加序号,实际名字用 [displayName] 取;写到一半进程被杀留下的空壳由 [cleanPending] 在下次启动时删。
 */
internal class MediaStoreWriter(context: Context, val collection: Uri, directory: String) {
    /** 相对目录,不带首尾的「/」。 */
    val directory: String = directory.trim('/')
    val resolver: ContentResolver = context.contentResolver
    private val packageName: String = context.packageName

    class Written<T>(val uri: Uri, val result: T)

    /** 建一条待发布的记录;系统不给建时为 null。 */
    fun create(name: String, mime: String?): Uri? = resolver.insert(collection, ContentValues().apply {
        put(MediaColumns.DISPLAY_NAME, name)
        put(MediaColumns.RELATIVE_PATH, "$directory/")
        mime?.takeIf { it.isNotBlank() }?.let { put(MediaColumns.MIME_TYPE, it) }
        put(MediaColumns.IS_PENDING, 1)
    })

    /** 写完后发布;返回是否正好更新了这一条。 */
    fun publish(uri: Uri): Boolean =
        resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null) == 1

    /** 删掉一条没写成的记录。 */
    fun discard(uri: Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }

    /** 这一条的实际名字(系统可能因重名改过)。 */
    fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /**
     * 建记录、让 [body] 往里写、发布;任何一步抛异常都删掉这条记录再往上抛。
     * [requirePublished] 为 true 时发布没生效(记录已不在)也算失败。
     */
    inline fun <T> write(name: String, mime: String?, requirePublished: Boolean = false, body: (OutputStream) -> T): Written<T> {
        val uri = create(name, mime) ?: throw IllegalStateException("MediaStore insert failed")
        try {
            val result = (resolver.openOutputStream(uri) ?: throw IllegalStateException("MediaStore openOutputStream failed")).use(body)
            if (!publish(uri) && requirePublished) throw IOException("MediaStore publish failed")
            return Written(uri, result)
        } catch (e: Throwable) {
            discard(uri)
            throw e
        }
    }

    /**
     * 把 [input] 边读边写进去,不把整个文件读进内存;块与块之间检查协程取消,取消时不留半个文件。
     * 每读到一块先交给 [onChunk](限大小、算摘要),它抛异常同样中止并删掉记录。结果是写入的字节数。
     */
    suspend fun copy(
        input: InputStream,
        name: String,
        mime: String?,
        requirePublished: Boolean = false,
        onChunk: (ByteArray, Int) -> Unit = { _, _ -> },
    ): Written<Long> = write(name, mime, requirePublished) { out ->
        val buf = ByteArray(64 * 1024)
        var size = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            size += n
            onChunk(buf, n)
            out.write(buf, 0, n)
        }
        currentCoroutineContext().ensureActive()
        size
    }

    /** 删掉本 App 在这个目录(含子目录)里留下的、没写完的记录:写到一半进程被杀会留下 IS_PENDING 的空壳。 */
    fun cleanPending() {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaColumns.IS_PENDING} = 1 AND ${MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaColumns.OWNER_PACKAGE_NAME} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$directory/%", packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val ids = resolver.query(collection, arrayOf(MediaColumns._ID), args, null)?.use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }.orEmpty()
        for (id in ids) discard(ContentUris.withAppendedId(collection, id))
    }

    companion object {
        /** 「下载/Mika」:存到手机的文件。 */
        fun downloads(context: Context) = MediaStoreWriter(context, MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Mika")
        /** 「下载/Mika/share」:分享给别的 App 前复制出来的独立副本。 */
        fun shareCopies(context: Context) = MediaStoreWriter(context, MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Mika/share")
        /** 「相册/Mika」。 */
        fun pictures(context: Context) = MediaStoreWriter(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Mika")
        /** 「音乐/Mika」。 */
        fun music(context: Context) = MediaStoreWriter(context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "Music/Mika")
        /** 「影片/Mika」。 */
        fun movies(context: Context) = MediaStoreWriter(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Mika")

        /** 启动时清各个目录里上次没写完的空壳;「下载/Mika」连同它下面的分享副本一起清。一处失败不影响别处。 */
        fun cleanAllPending(context: Context) {
            for (target in listOf(downloads(context), pictures(context), music(context), movies(context))) {
                runCatching { target.cleanPending() }
            }
        }
    }
}
