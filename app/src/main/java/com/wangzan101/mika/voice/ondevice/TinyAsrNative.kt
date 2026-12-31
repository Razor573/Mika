package com.wangzan101.mika.voice.ondevice

import com.wangzan101.mika.diag.MikaLog

/**
 * Low-level JNI bridge to `libtinyasr_jni.so` (Apache-2.0, wrapping `dkaraush/tinyasr`).
 * Probes the native library once so builds without the `.so` (such as JVM unit tests)
 * degrade cleanly to sherpa-onnx without crashing.
 */
object TinyAsrNative {
    private const val TAG = "TinyAsrNative"

    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("tinyasr_jni")
            nativeVersion() >= 10
        } catch (t: Throwable) {
            MikaLog.i(TAG, "libtinyasr_jni not loaded: ${t.message}")
            false
        }
    }

    @JvmStatic external fun nativeVersion(): Int
    @JvmStatic external fun nativeLoadModel(asrPath: String, vadPath: String, threads: Int): Long
    @JvmStatic external fun nativeModelLanguages(handle: Long): Array<String>
    @JvmStatic external fun nativeTranscribeFile(handle: Long, pcm: FloatArray, lang: String, beam: Int): String
    @JvmStatic external fun nativeFreeModel(handle: Long)
    @JvmStatic external fun nativeLoadLid(lidPath: String, threads: Int): Long
    @JvmStatic external fun nativeDetectLanguage(lidHandle: Long, pcm: FloatArray, candidates: String): String
    @JvmStatic external fun nativeFreeLid(lidHandle: Long)
}
