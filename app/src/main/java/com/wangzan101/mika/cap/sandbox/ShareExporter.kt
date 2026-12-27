package com.wangzan101.mika.cap.sandbox

import com.wangzan101.mika.core.workspace.FileNames
import android.content.Context
import android.net.Uri
import com.wangzan101.mika.media.MediaStoreWriter
import com.wangzan101.mika.media.Mimes
import com.wangzan101.mika.core.workspace.GatedFile
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.core.cap.sandbox.ShareRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

class FileTooLarge(val bytes: Long) : Exception("file is larger than ${ShareRules.MAX_BYTES shr 20} MB")

/** 把工作区里的文件存到手机的「下载/Mika」(MediaStore,不需要存储权限)。 */
class ShareExporter(private val context: Context) {
    /**
     * [file] 已过关口核实(不跟随链接打开一次,按句柄确认在它自己的工作区里、是普通文件、只有一个硬链接);
     * 这里再看大小不超过 100 MB,然后从这同一个句柄复制。检查之后被换成链接或别的文件也读不到外面的东西。
     * 返回导出的文件,其中 savedAs 是 "Download/Mika/<实际名字>"(重名时系统加序号);不会把 Mika 的私有路径交出去。
     */
    suspend fun export(file: GatedFile, requestedName: String): SharedFile = withContext(Dispatchers.IO) {
        if (!ShareRules.plainName(requestedName)) throw SandboxError("invalid_arguments", "name: must be a plain file name", recoverable = true)
        val name = FileNames.fit(requestedName)
        if (file.size > ShareRules.MAX_BYTES) throw FileTooLarge(file.size)
        copyOut(file.input(), name)
    }

    /** 用户点「存到手机」:把 Mika 里的一个文件(对话里放着的)复制进「下载/Mika」。 */
    suspend fun exportUri(uri: Uri, requestedName: String): SharedFile = withContext(Dispatchers.IO) {
        val name = FileNames.fit(requestedName.takeIf(ShareRules::plainName) ?: "file")
        val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("cannot open $uri")
        input.use { copyOut(it, name) }
    }

    private suspend fun copyOut(input: InputStream, name: String): SharedFile {
        val writer = MediaStoreWriter.downloads(context)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        // 会话关了(任务取消、命令结束)就不再写下去;检查之后文件又变大了:同样按上限算
        val uri = writer.copy(input, name, Mimes.ofName(name)) { buf, n ->
            size += n
            if (size > ShareRules.MAX_BYTES) throw FileTooLarge(size)
            digest.update(buf, 0, n)
        }.uri
        val actual = writer.displayName(uri) ?: name
        return SharedFile(actual, size, "${writer.directory}/$actual", uri.toString(), digest.digest().joinToString("") { "%02x".format(it) })
    }
}
