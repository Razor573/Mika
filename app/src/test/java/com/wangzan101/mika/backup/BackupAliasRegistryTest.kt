package com.wangzan101.mika.backup

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 加密文件靠两张手工表登记（[BackupEngine.ENCRYPTED_FILES] 等、[BackupPrefs.encryptedKeys]）。
 * 新增一个加密存储却忘了登记，导出时它会以密文进包，换机后新 Keystore 解不开。
 *
 * 这里扫 app 主代码里所有 `KeystoreKeyCipher(...)` 的调用，把别名解析出来（字面量、本文件或 `类名.常量` 指向的
 * `const val`、不传参时的默认别名），核对每一个都已登记，或在 [NOT_BACKED_UP] 里写明不进备份的原因。
 * 解析不了的调用也算失败：别名必须能被这条测试看到。
 */
class BackupAliasRegistryTest {

    /** 有意不进备份的别名 -> 原因。 */
    private val NOT_BACKED_UP = mapOf(
        "mika-call-recordings" to "call-recordings/ 是排除目录（体积大，只服务本机）",
    )

    private val srcRoot = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private val sources: List<File> = srcRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val callRegex = Regex("""(?<!fun )\bKeystoreKeyCipher\(\s*([^()]*?)\s*\)""")
    private val defaultRegex = Regex("""fun\s+KeystoreKeyCipher\(\s*alias:\s*String\s*=\s*"([^"]+)"""")

    private fun constIn(file: File, name: String): String? =
        Regex("""const\s+val\s+$name\s*=\s*"([^"]+)"""").find(file.readText())?.groupValues?.get(1)

    private fun resolve(file: File, arg: String): String? {
        Regex("^\"([^\"]+)\"$").find(arg)?.let { return it.groupValues[1] }
        if (arg.isEmpty()) {
            return sources.firstNotNullOfOrNull { defaultRegex.find(it.readText())?.groupValues?.get(1) }
        }
        val parts = arg.split('.')
        val name = parts.last()
        if (!Regex("^[A-Z_][A-Z0-9_]*$").matches(name)) return null
        return if (parts.size == 1) {
            constIn(file, name)
        } else {
            val owner = parts[parts.size - 2]
            sources.filter { it.nameWithoutExtension == owner }.firstNotNullOfOrNull { constIn(it, name) }
        }
    }

    @Test fun everyKeystoreAliasIsRegisteredForBackupOrExplicitlyLeftOut() {
        val registered = BackupEngine.FILE_ALIASES + BackupPrefs.encryptedKeys.values.flatten().map { it.alias }
        val unresolved = mutableListOf<String>()
        val used = mutableMapOf<String, String>()
        // 备份引擎自己按表里的别名建 cipher，不算新的加密存储
        sources.filter { it.parentFile.name != "backup" }.forEach { file ->
            callRegex.findAll(file.readText()).forEach { m ->
                val arg = m.groupValues[1]
                val alias = resolve(file, arg)
                if (alias == null) unresolved += "${file.name}: KeystoreKeyCipher($arg)" else used[alias] = file.name
            }
        }
        assertTrue("found no KeystoreKeyCipher calls; the scan is broken", used.size > 10)
        assertTrue("cannot resolve the alias of: $unresolved — use a string literal or a const val", unresolved.isEmpty())
        val missing = used.filterKeys { it !in registered && it !in NOT_BACKED_UP }
        assertTrue(
            "Keystore aliases not registered in BackupEngine.ENCRYPTED_FILES / BackupPrefs.encryptedKeys " +
                "(they would be exported as ciphertext): $missing",
            missing.isEmpty(),
        )
    }
}
