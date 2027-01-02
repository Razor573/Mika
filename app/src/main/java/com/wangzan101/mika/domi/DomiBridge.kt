package com.wangzan101.mika.domi

import android.app.Activity
import android.content.*
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.ui.MainActivity
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal const val DOMI = "com.wangzan101.domi"
internal const val REPO = "https://github.com/wangzan101/Domi"
private const val LATEST = "https://api.github.com/repos/wangzan101/Domi/releases/latest"
internal const val WAKE = "com.wangzan101.mika.SHOW_DOMI"
private val component = ComponentName(DOMI, "$DOMI.ui.MikaLinkActivity")

internal enum class Installation { Missing, Untrusted, Outdated, Ready }

internal fun trustedSigner(packageName: String, cert: String, pin: String) =
    packageName == DOMI && pin.length == 64 && pin == cert

private fun PackageInfo.trusted(): Boolean {
    val signer = signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
    val cert = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
    return trustedSigner(packageName, cert, BuildConfig.DOMI_CERT)
}

internal fun Context.domiStatus(): Installation {
    val info = try {
        packageManager.getPackageInfo(DOMI, PackageManager.GET_SIGNING_CERTIFICATES)
    } catch (_: PackageManager.NameNotFoundException) { return Installation.Missing }
    if (!info.trusted()) return Installation.Untrusted
    return if (runCatching { packageManager.getActivityInfo(component, 0).exported }.getOrDefault(false))
        Installation.Ready else Installation.Outdated
}

// Explicit cold/warm entry. A public Intent cannot supply credentials, provider, URLs or model IDs.
class DomiEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (callingPackage == DOMI && domiStatus() == Installation.Ready) {
            DomiRequest.open()
            startActivity(Intent(this, MainActivity::class.java).setAction(WAKE))
        }
        finish()
    }
}

internal object DomiRequest {
    var disconnect: android.app.PendingIntent? = null
    var pending by mutableStateOf<Request?>(null)
    class Request(val product: String?, val detail: Boolean)
    fun open(product: String? = null, detail: Boolean = false) { pending = Request(product, detail) }
}

internal fun linkIntent(product: String?, operation: String) = Intent().setComponent(component)
    .putExtra("product", product).putExtra("operation", operation)

internal fun chooseApk(assets: List<String>, abis: List<String>): String? {
    val apks = assets.filter {
        it.startsWith("$REPO/releases/download/") && it.endsWith(".apk", true) &&
            !it.contains("unsigned", true) && !it.contains("debug", true)
    }
    val tags = listOf("arm64-v8a", "arm64", "armeabi-v7a", "x86_64", "x86")
    fun tag(url: String) = tags.firstOrNull { url.substringAfterLast('/').contains(it, true) }
    for (abi in abis) apks.firstOrNull {
        tag(it)?.let { t -> t == abi || t == "arm64" && abi == "arm64-v8a" } == true
    }?.let { return it }
    return apks.firstOrNull { tag(it) == null }
}

private val http by lazy { OkHttpClient.Builder().followSslRedirects(false).callTimeout(4, TimeUnit.MINUTES).build() }
private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute()

internal fun Context.domiFile(): File = File(requireNotNull(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)), "updates/domi.apk")

private fun Context.verify(file: File) {
    check(packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)?.trusted() == true)
}

// A draft repository or a release without an APK is not a download. Never guess a file name.
internal suspend fun Context.downloadDomi(): Boolean = withContext(Dispatchers.IO) {
    val url = get(LATEST).use { response ->
        if (response.code == 404) return@withContext false
        check(response.isSuccessful)
        val list = JSONObject(requireNotNull(response.body).string()).getJSONArray("assets")
        chooseApk(List(list.length()) { list.getJSONObject(it).getString("browser_download_url") },
            Build.SUPPORTED_ABIS.toList())
    } ?: return@withContext false
    val file = domiFile()
    file.parentFile?.mkdirs()
    val tmp = File.createTempFile("domi-", ".apk", file.parentFile)
    try {
        get(url).use { response ->
            check(response.isSuccessful)
            requireNotNull(response.body).byteStream().use { input ->
                tmp.outputStream().use { out ->
                    val bytes = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(bytes)
                        if (n < 0) break
                        size += n
                        check(size <= 512L * 1024 * 1024)
                        out.write(bytes, 0, n)
                    }
                }
            }
        }
        verify(tmp)
        check(tmp.renameTo(file))
    } finally { tmp.delete() }
    true
}

internal fun Context.installDomi(): Intent {
    if (!packageManager.canRequestPackageInstalls()) {
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
    }
    val file = domiFile()
    verify(file)
    val uri = FileProvider.getUriForFile(this, "$packageName.updatefiles", file)
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
