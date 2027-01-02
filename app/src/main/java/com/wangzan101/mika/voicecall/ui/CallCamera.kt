package com.wangzan101.mika.voicecall.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CAMERA_FRAME_BYTES
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.voicecall.VoiceCallSession
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 只由可见通话页持有。收起、静音、离开前台或通话结束后必须重新点按,不随通话服务在后台采集。 */
@Composable
internal fun CallCamera(session: VoiceCallSession) {
    val context = LocalContext.current
    val paused by remember(context) {
        runCatching { MikaPause.get(context).state }.getOrElse { kotlinx.coroutines.flow.MutableStateFlow(false) }
    }.collectAsState()
    var sharing by remember(session) { mutableStateOf(false) }
    LaunchedEffect(paused) {
        if (paused) sharing = false
    }
    fun stopWithMessage() {
        sharing = false
        Toast.makeText(context, R.string.voicecall_camera_unavailable, Toast.LENGTH_SHORT).show()
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && !paused) sharing = true else stopWithMessage()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { sharing = false }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (sharing && !paused) {
            CameraPreview(session, { sharing && !paused }, ::stopWithMessage)
        }
        MikaButton(
            text = stringResource(if (sharing) R.string.voicecall_camera_stop else R.string.voicecall_camera_share),
            kind = if (sharing) ButtonKind.Primary else ButtonKind.Tonal,
            size = ButtonSize.Medium,
            enabled = !paused || sharing,
            modifier = Modifier.testTag("voicecall-camera"),
            onClick = {
                when {
                    sharing -> sharing = false
                    paused -> Unit
                    context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> sharing = true
                    else -> request.launch(Manifest.permission.CAMERA)
                }
            },
        )
    }
}

@Composable
private fun CameraPreview(session: VoiceCallSession, sharing: () -> Boolean, onFailure: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    AndroidView(factory = { view }, modifier = Modifier.size(120.dp, 96.dp).testTag("voicecall-camera-preview"))
    DisposableEffect(view, owner) {
        var disposed = false
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build()
        val ready = ProcessCameraProvider.getInstance(context)
        ready.addListener({
            if (!disposed && sharing()) {
                try {
                    val camera = ready.get()
                    provider = camera
                    preview.setSurfaceProvider(view.surfaceProvider)
                    camera.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                } catch (_: Exception) {
                    onFailure()
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            provider?.unbind(preview)
        }
    }
    DisposableEffect(view, owner, session) {
        // PreviewView 不能从编码线程读取。相机节奏使用主线程的真实时钟,不跟随界面动画。
        val job = CoroutineScope(Dispatchers.Main.immediate).launch {
            // CameraX 初次探测设备可能需要数秒。按实际时钟留启动时间,避免预览尚未绑定就判定失败。
            var deadline = android.os.SystemClock.elapsedRealtime() + 12_000L
            fun visible() = sharing() && owner.lifecycle.currentState == Lifecycle.State.RESUMED && view.isShown
            while (sharing()) {
                val bitmap = if (visible() && view.previewStreamState.value == PreviewView.StreamState.STREAMING)
                    try { view.bitmap } catch (_: IllegalStateException) { null } else null
                val jpeg = bitmap?.let { withContext(Dispatchers.Default) { encodeCameraFrame(it) } }
                // 编码期间可能已经离开通话页。只发这一帧,不缓存、不落盘、不补发。
                val sent = jpeg != null && visible() && session.shareCameraFrame(jpeg)
                val now = android.os.SystemClock.elapsedRealtime()
                if (sent) deadline = now + 6_000L
                if (now >= deadline) {
                    onFailure()
                    break
                }
                delay(1_000)
            }
        }
        onDispose { job.cancel() }
    }
}

internal fun encodeCameraFrame(bitmap: Bitmap): ByteArray? {
    val scale = minOf(1f, 512f / maxOf(bitmap.width, bitmap.height))
    val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
        (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
    return try {
        val out = ByteArrayOutputStream()
        for (quality in listOf(76, 54, 32)) {
            out.reset()
            if (small.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= CAMERA_FRAME_BYTES) return out.toByteArray()
        }
        null
    } finally {
        if (small !== bitmap) small.recycle()
        bitmap.recycle()
    }
}
