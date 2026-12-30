package com.wangzan101.mika.localmodel

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.core.model.local.LocalModelCatalog
import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.diag.MikaLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/**
 * Manages user-downloaded and imported on-device models (STT & LiteRT-LM Gemma)
 * in a user-selectable shared folder.
 */
class LocalModelStore(
    private val defaultDir: File,
    private val prefs: SharedPreferences? = null,
    private val freeBytesProvider: (File) -> Long = { dir ->
        val target = if (dir.exists()) dir else dir.parentFile ?: dir
        target.usableSpace
    },
) {
    private val _installed = MutableStateFlow(scanInstalledIds())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _folderDisplay = MutableStateFlow(readFolderDisplay())
    val folderDisplay: StateFlow<String> = _folderDisplay.asStateFlow()

    fun folder(): File {
        val customPath = prefs?.getString(KEY_FOLDER_PATH, null)?.trim()?.takeIf { it.isNotEmpty() }
        val dir = if (customPath != null) File(customPath) else defaultDir
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun folderUri(): String? = prefs?.getString(KEY_FOLDER_URI, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun folderPath(): String = prefs?.getString(KEY_FOLDER_PATH, null)?.trim()?.takeIf { it.isNotEmpty() }
        ?: defaultDir.absolutePath

    fun setFolderPath(path: String?) {
        val clean = path?.trim()?.takeIf { it.isNotEmpty() }
        prefs?.edit()?.apply {
            if (clean == null) remove(KEY_FOLDER_PATH) else putString(KEY_FOLDER_PATH, clean)
            apply()
        }
        _folderDisplay.value = readFolderDisplay()
        refresh()
    }

    fun setFolderUri(uri: String?, displayPath: String? = null) {
        val cleanUri = uri?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPath = displayPath?.trim()?.takeIf { it.isNotEmpty() }
        prefs?.edit()?.apply {
            if (cleanUri == null) remove(KEY_FOLDER_URI) else putString(KEY_FOLDER_URI, cleanUri)
            if (cleanPath != null) putString(KEY_FOLDER_PATH, cleanPath)
            apply()
        }
        _folderDisplay.value = readFolderDisplay()
        refresh()
    }

    fun hasEnoughFreeSpace(sizeMb: Int, marginMb: Int = DEFAULT_MARGIN_MB): Boolean {
        val requiredBytes = (sizeMb.coerceAtLeast(0).toLong() + marginMb.coerceAtLeast(0).toLong()) * BYTES_PER_MB
        val freeBytes = runCatching { freeBytesProvider(folder()) }.getOrDefault(0L)
        return freeBytes >= requiredBytes
    }

    /**
     * Imports a user-supplied model file (.litertlm, .onnx, .gguf) into the managed folder.
     */
    fun importModel(entryId: String, sourceFile: File): File {
        require(entryId.isNotBlank() && !entryId.contains('/') && !entryId.contains('\\')) {
            "Invalid model entry id: $entryId"
        }
        require(sourceFile.isFile) { "Source model file does not exist: ${sourceFile.absolutePath}" }
        val ext = extractSupportedExtension(sourceFile.name)
            ?: throw IllegalArgumentException(
                "Unsupported model file extension '${sourceFile.name}'. Allowed: ${SUPPORTED_EXTENSIONS.joinToString(", ")}",
            )

        val dir = folder()
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Could not create local models folder: ${dir.absolutePath}")
        }
        val target = File(dir, "$entryId$ext")
        val tmp = File(dir, "$entryId$ext.tmp")
        try {
            sourceFile.inputStream().use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        refresh()
        return target
    }

    fun targetFileFor(entry: LocalModelEntry): File {
        val ext = when {
            entry.format.startsWith(".") -> entry.format.lowercase(Locale.ROOT)
            entry.downloadUrl.lowercase(Locale.ROOT).endsWith(".tar.bz2") -> ".tar.bz2"
            entry.format.equals("tar.bz2", ignoreCase = true) -> ".tar.bz2"
            entry.format.equals("onnx", ignoreCase = true) -> ".onnx"
            entry.format.equals("gguf", ignoreCase = true) -> ".gguf"
            else -> ".${entry.format.lowercase(Locale.ROOT)}"
        }
        return File(folder(), "${entry.id}$ext")
    }

    fun deleteModel(entryId: String): Boolean {
        if (!isValidEntryId(entryId)) return false
        val root = folder()
        val existingFile = fileFor(entryId)
        val modelDir = File(root, entryId).takeIf { it.isDirectory }
        val extractingDir = File(root, "$entryId.extracting").takeIf { it.isDirectory }
        val partFiles = root.listFiles { f ->
            f.isFile && f.name.startsWith("$entryId.") && (f.name.endsWith(".part") || f.name.endsWith(".tmp"))
        }.orEmpty()
        partFiles.forEach { it.delete() }
        extractingDir?.let { deleteTreeNoFollow(it) }
        val fileDeleted = existingFile?.delete() == true
        val dirDeleted = modelDir?.let { deleteTreeNoFollow(it) } == true
        refresh()
        return fileDeleted || dirDeleted
    }

    fun installedIds(): Set<String> = scanInstalledIds()

    fun dirFor(entryId: String): File? {
        if (!isValidEntryId(entryId)) return null
        val dir = File(folder(), entryId)
        if (!dir.isDirectory) return null
        val files = dir.walkTopDown().maxDepth(3).filter { it.isFile }.toList()
        val hasOnnx = files.any { it.name.endsWith(".onnx", ignoreCase = true) }
        val hasTokens = files.any { it.name.endsWith("tokens.txt", ignoreCase = true) }
        return if (hasOnnx && hasTokens) dir else null
    }

    fun fileFor(entryId: String): File? {
        val dir = folder()
        if (!dir.isDirectory) return null
        val files = dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") && !f.name.endsWith(".tmp") }.orEmpty()
        return files.firstOrNull { f ->
            f.name == entryId || SUPPORTED_FILE_SUFFIXES.any { suffix -> f.name == "$entryId$suffix" }
        }
    }

    fun refresh() {
        _installed.value = scanInstalledIds()
    }

    private fun scanInstalledIds(): Set<String> {
        val dir = folder()
        if (!dir.isDirectory) return emptySet()
        val ids = mutableSetOf<String>()
        dir.listFiles().orEmpty().forEach { entry ->
            when {
                entry.isFile && !entry.name.endsWith(".part") && !entry.name.endsWith(".tmp") -> {
                    val matchedSuffix = SUPPORTED_FILE_SUFFIXES.firstOrNull {
                        entry.name.endsWith(it, ignoreCase = true)
                    }
                    if (matchedSuffix != null) {
                        val id = entry.name.removeSuffix(matchedSuffix)
                        if (id.isNotBlank()) ids += id
                    }
                }
                entry.isDirectory && !entry.name.endsWith(".extracting") -> {
                    if (dirFor(entry.name) != null) ids += entry.name
                }
            }
        }
        return ids
    }

    private fun readFolderDisplay(): String =
        prefs?.getString(KEY_FOLDER_PATH, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: prefs?.getString(KEY_FOLDER_URI, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultDir.absolutePath

    companion object {
        private const val TAG = "LocalModelStore"
        private const val PREFS_NAME = "mika_local_models"
        private const val KEY_FOLDER_URI = "folder_uri"
        private const val KEY_FOLDER_PATH = "folder_path"
        private const val CATALOG_ASSET_PATH = "local-models/catalog.json"
        private const val BYTES_PER_MB = 1024L * 1024L
        const val DEFAULT_MARGIN_MB = 100

        val SUPPORTED_EXTENSIONS = listOf(".litertlm", ".onnx", ".gguf")
        private val SUPPORTED_FILE_SUFFIXES = listOf(".litertlm", ".onnx", ".gguf", ".tar.bz2")

        @Volatile private var instance: LocalModelStore? = null

        fun get(context: Context): LocalModelStore = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: LocalModelStore(
                defaultDir = File(app.getExternalFilesDir(null) ?: app.filesDir, "local-models"),
                prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            ).also { instance = it }
        }

        fun loadCatalog(context: Context): List<LocalModelEntry> = runCatching {
            context.assets.open(CATALOG_ASSET_PATH).bufferedReader().use { reader ->
                LocalModelCatalog.parse(reader.readText())
            }
        }.getOrElse { error ->
            MikaLog.w(TAG, "Falling back to bundled local model catalog: ${error.message}")
            LocalModelCatalog.bundledDefaults()
        }

        internal fun isValidEntryId(entryId: String): Boolean =
            entryId.isNotBlank() &&
                !entryId.contains('/') &&
                !entryId.contains('\\') &&
                entryId != "." &&
                entryId != ".."

        internal fun deleteTreeNoFollow(dest: File): Boolean {
            val root = dest.toPath()
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return false
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            })
            return true
        }

        internal fun extractSupportedExtension(fileName: String): String? {
            val lower = fileName.lowercase(Locale.ROOT)
            return SUPPORTED_EXTENSIONS.firstOrNull { lower.endsWith(it) }
        }
    }
}
