package com.wangzan101.mika.localmodel

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.core.model.local.LocalModelCatalog
import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.settings.MikaPause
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

data class IncompleteModelDownload(
    val id: String,
    val bytes: Long,
    val hasPartFile: Boolean,
    val hasExtractingDir: Boolean,
    val hasTempFile: Boolean = false,
)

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
    private val isPaused: () -> Boolean = { false },
) {
    private val _installed = MutableStateFlow(scanInstalledIds())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _folderDisplay = MutableStateFlow(readFolderDisplay())
    val folderDisplay: StateFlow<String> = _folderDisplay.asStateFlow()

    fun folder(): File {
        val customPath = prefs?.getString(KEY_FOLDER_PATH, null)?.trim()?.takeIf { it.isNotEmpty() }
        if (customPath != null) {
            val customDir = File(customPath)
            if ((customDir.isDirectory || customDir.mkdirs()) && customDir.canWrite()) {
                return customDir
            }
            MikaLog.w(TAG, "Custom local model folder is not writable, falling back to default: $customPath")
        }
        if (!defaultDir.exists()) defaultDir.mkdirs()
        return defaultDir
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

    fun hasEnoughFreeSpaceFor(
        entry: LocalModelEntry,
        existingPartBytes: Long = 0L,
        marginMb: Int = DEFAULT_MARGIN_MB,
    ): Boolean {
        val archiveBytes = entry.sizeMb.coerceAtLeast(0).toLong() * BYTES_PER_MB
        val alreadyOnDisk = existingPartBytes.coerceIn(0L, archiveBytes)
        val remainingDownloadBytes = archiveBytes - alreadyOnDisk
        val isArchive = entry.downloadUrl.lowercase(Locale.ROOT).endsWith(".tar.bz2") ||
            entry.format.equals("tar.bz2", ignoreCase = true)
        val extractionBytes = if (isArchive) archiveBytes * 2L else 0L
        val requiredBytes = remainingDownloadBytes + extractionBytes + marginMb.coerceAtLeast(0).toLong() * BYTES_PER_MB
        val freeBytes = runCatching { freeBytesProvider(folder()) }.getOrDefault(0L)
        return freeBytes >= requiredBytes
    }

    /**
     * Imports a user-supplied model file (.litertlm, .onnx, .gguf) into the managed folder.
     */
    fun importModel(entryId: String, sourceFile: File): File {
        require(sourceFile.isFile) { "Source model file does not exist: ${sourceFile.absolutePath}" }
        return sourceFile.inputStream().use { input ->
            importModelStream(entryId, sourceFile.name, input)
        }
    }

    /**
     * Streams a user-supplied model directly into the managed folder without an extra staging copy.
     */
    fun importModelStream(entryId: String, fileName: String, input: java.io.InputStream): File {
        if (isPaused()) {
            throw IllegalStateException(PAUSED_ERROR)
        }
        require(isValidEntryId(entryId)) {
            "Invalid model entry id: $entryId"
        }
        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val ext = extractSupportedExtension(safeName)
            ?: throw IllegalArgumentException(
                "Unsupported model file extension '$safeName'. Allowed: ${SUPPORTED_EXTENSIONS.joinToString(", ")}",
            )

        val dir = folder()
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Could not create local models folder: ${dir.absolutePath}")
        }
        val target = File(dir, "$entryId$ext")
        val tmp = File(dir, "$entryId$ext.tmp")
        try {
            tmp.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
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
        if (isPaused()) {
            throw IllegalStateException(PAUSED_ERROR)
        }
        if (!isValidEntryId(entryId)) return false
        val root = folder()
        val existingFile = fileFor(entryId)
        val modelDir = File(root, entryId).takeIf { it.isDirectory }
        val extractingDir = File(root, "$entryId.extracting").takeIf { it.isDirectory }
        val partFiles = root.listFiles { f ->
            f.isFile && (
                incompleteIdForFile(f.name) == entryId ||
                    tempImportIdForFile(f.name) == entryId
                )
        }.orEmpty()
        partFiles.forEach { it.delete() }
        extractingDir?.let { deleteTreeNoFollow(it) }
        val fileDeleted = existingFile?.delete() == true
        val dirDeleted = modelDir?.let { deleteTreeNoFollow(it) } == true
        refresh()
        return fileDeleted || dirDeleted
    }

    fun incompleteDownloads(): List<IncompleteModelDownload> {
        val root = folder()
        if (!root.isDirectory) return emptyList()
        val bytesById = linkedMapOf<String, Long>()
        val hasPartById = mutableSetOf<String>()
        val hasTmpById = mutableSetOf<String>()
        val hasExtractingById = mutableSetOf<String>()
        root.listFiles().orEmpty().forEach { entry ->
            when {
                entry.isFile -> {
                    val partId = incompleteIdForFile(entry.name)
                    if (partId != null) {
                        bytesById[partId] = (bytesById[partId] ?: 0L) + entry.length().coerceAtLeast(0L)
                        hasPartById += partId
                        return@forEach
                    }
                    val tmpId = tempImportIdForFile(entry.name)
                    if (tmpId != null) {
                        bytesById[tmpId] = (bytesById[tmpId] ?: 0L) + entry.length().coerceAtLeast(0L)
                        hasTmpById += tmpId
                    }
                }
                entry.isDirectory && entry.name.endsWith(".extracting") -> {
                    val id = entry.name.removeSuffix(".extracting")
                    if (!isValidEntryId(id)) return@forEach
                    val size = entry.walkTopDown().filter { it.isFile }.sumOf { it.length().coerceAtLeast(0L) }
                    bytesById[id] = (bytesById[id] ?: 0L) + size
                    hasExtractingById += id
                }
            }
        }
        return bytesById.entries
            .map { (id, bytes) ->
                IncompleteModelDownload(
                    id = id,
                    bytes = bytes,
                    hasPartFile = id in hasPartById,
                    hasExtractingDir = id in hasExtractingById,
                    hasTempFile = id in hasTmpById,
                )
            }
            .sortedWith(compareByDescending<IncompleteModelDownload> { it.bytes }.thenBy { it.id })
    }

    fun leftoverBytes(): Long = incompleteDownloads().sumOf { it.bytes }

    fun clearIncomplete(entryId: String): Long {
        if (isPaused()) {
            throw IllegalStateException(PAUSED_ERROR)
        }
        if (!isValidEntryId(entryId)) return 0L
        val root = folder()
        if (!root.isDirectory) return 0L
        var freed = 0L
        root.listFiles { f ->
            f.isFile && (incompleteIdForFile(f.name) == entryId || tempImportIdForFile(f.name) == entryId)
        }
            .orEmpty()
            .forEach { file ->
                val len = file.length().coerceAtLeast(0L)
                if (file.delete()) freed += len
            }
        val extractingDir = File(root, "$entryId.extracting")
        if (extractingDir.exists()) {
            val size = extractingDir.walkTopDown().filter { it.isFile }.sumOf { it.length().coerceAtLeast(0L) }
            if (deleteTreeNoFollow(extractingDir)) freed += size
        }
        return freed
    }

    fun clearAllIncomplete(): Long {
        if (isPaused()) {
            throw IllegalStateException(PAUSED_ERROR)
        }
        return incompleteDownloads().sumOf { clearIncomplete(it.id) }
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
        const val PAUSED_ERROR = "Mika is paused. Resume Mika before modifying local models."

        val SUPPORTED_EXTENSIONS = listOf(".litertlm", ".onnx", ".gguf")
        private val SUPPORTED_FILE_SUFFIXES = listOf(".litertlm", ".onnx", ".gguf", ".tar.bz2")

        @Volatile private var instance: LocalModelStore? = null

        fun get(context: Context): LocalModelStore = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: LocalModelStore(
                defaultDir = File(app.getExternalFilesDir(null) ?: app.filesDir, "local-models"),
                prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                isPaused = { runCatching { MikaPause.get(app).paused() }.getOrDefault(false) },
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

        internal fun incompleteIdForFile(fileName: String): String? {
            if (!fileName.endsWith(".part", ignoreCase = true)) return null
            val withoutPart = fileName.substring(0, fileName.length - ".part".length)
            return entryIdFromBaseName(withoutPart)
        }

        internal fun tempImportIdForFile(fileName: String): String? {
            if (!fileName.endsWith(".tmp", ignoreCase = true)) return null
            val withoutTmp = fileName.substring(0, fileName.length - ".tmp".length)
            return entryIdFromBaseName(withoutTmp)
        }

        private fun entryIdFromBaseName(withoutSuffix: String): String? {
            val matchedSuffix = SUPPORTED_FILE_SUFFIXES.firstOrNull {
                withoutSuffix.endsWith(it, ignoreCase = true)
            }
            val id = if (matchedSuffix != null) {
                withoutSuffix.substring(0, withoutSuffix.length - matchedSuffix.length)
            } else {
                withoutSuffix.substringBeforeLast('.', withoutSuffix)
            }
            return id.takeIf(::isValidEntryId)
        }

        internal fun extractSupportedExtension(fileName: String): String? {
            val lower = fileName.lowercase(Locale.ROOT)
            return SUPPORTED_EXTENSIONS.firstOrNull { lower.endsWith(it) }
        }
    }
}
