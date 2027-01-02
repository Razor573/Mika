package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.voice.HoldToTalk

/** Captured only by the composer that actually appended the transcript. */
internal class DictationDraftUndo(prefix: String, cleaned: String, raw: String) {
    private val appended = HoldToTalk.join(prefix, cleaned)
    private val original = HoldToTalk.join(prefix, raw)

    fun restore(current: String): String? = original.takeIf { current == appended }
}
