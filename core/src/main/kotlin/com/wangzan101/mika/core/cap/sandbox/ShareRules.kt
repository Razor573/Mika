package com.wangzan101.mika.core.cap.sandbox

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import com.wangzan101.mika.core.workspace.FileNames
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.core.workspace.SandboxPaths

/** 存到「下载/Mika」的规则;share_file 工具和沙箱里的 `mika share` 共用,两条路一样严。 */
object ShareRules {
    const val MAX_BYTES = 100L shl 20

    /**
     * [path] 是沙箱路径(相对路径以 /workspace 为基),必须在工作区里、经 [SandboxPort.hostPath] 解析(链接逃逸为 null),
     * 是普通文件(不跟随链接)、不超过 100 MB;[name] 默认用文件自己的名字,必须是不含控制字符的单个文件名。
     * 返回宿主文件与保存名;不合规则抛 [SandboxError]。
     */
    fun check(sandbox: SandboxPort, workspace: String, path: String, name: String?): Pair<File, String> {
        val p = SandboxPaths.normalize(path)?.takeIf(SandboxPaths::isWritable)
            ?: throw SandboxError("path_outside_workspace", "Only files inside /workspace can be shared.", recoverable = true)
        val f = sandbox.hostPath(workspace, p, forWrite = true)
            ?: throw SandboxError("path_outside_workspace", "Only files inside /workspace can be shared; links that lead outside are refused.", recoverable = true)
        val given = name?.trim() ?: f.name
        if (!plainName(given)) throw SandboxError("invalid_arguments", "name: must be a plain file name without control characters", recoverable = true)
        val saveAs = FileNames.fit(given)
        val hp = f.toPath()
        if (!Files.exists(hp, LinkOption.NOFOLLOW_LINKS)) throw SandboxError("file_not_found", "$p does not exist.", recoverable = true)
        if (!Files.isRegularFile(hp, LinkOption.NOFOLLOW_LINKS)) throw SandboxError("not_a_file", "$p is not a regular file.", recoverable = true)
        val size = Files.size(hp)
        if (size > MAX_BYTES) throw SandboxError("file_too_large", "$p is ${size shr 20} MB; at most 100 MB can be shared.", recoverable = true)
        return f to saveAs
    }

    fun plainName(n: String): Boolean = SandboxPaths.plainName(n)
}
