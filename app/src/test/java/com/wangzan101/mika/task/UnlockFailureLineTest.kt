package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.i18n.tr
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UnlockFailureLineTest {
    @get:Rule val texts = ChineseTexts()

    /** 这条分流的自动解锁已暂停:原句后补上去哪里重新保存凭据,本机和远程(电脑、渠道、定时走远程)各指各的设置入口。 */
    @Test
    fun pausedAppendsHowToResumeForEachRoute() {
        val local = tr(R.string.device_local_unlock_failed)
        assertEquals(local + " " + tr(R.string.device_local_unlock_paused), unlockFailureLine(local, paused = true, local = true))
        val remote = tr(R.string.trigger_unlock_failed)
        assertEquals(remote + " " + tr(R.string.device_remote_unlock_paused), unlockFailureLine(remote, paused = true, local = false))
    }

    /** 没暂停(占位没落或已清掉)时保持原句,不误导用户去重新保存凭据。 */
    @Test
    fun notPausedKeepsTheOriginalLine() {
        val original = tr(R.string.device_local_unlock_failed)
        assertEquals(original, unlockFailureLine(original, paused = false, local = true))
        assertEquals(original, unlockFailureLine(original, paused = false, local = false))
    }
}
