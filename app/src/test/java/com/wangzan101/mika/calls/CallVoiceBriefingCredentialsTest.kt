package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.VoiceModelError
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 语音交代任务到哪儿取凭据:只按电话选用的目录模型取,不拿档案编号去旧档案库里查。 */
class CallVoiceBriefingCredentialsTest {
    private val credentials = RealtimeCredentials(apiKey = "sk-test")

    @Test fun readsTheCatalog() {
        assertSame(credentials, briefingCredentials { credentials })
    }

    @Test fun noRealtimeModelSelectedMeansNotConfigured() {
        assertNull(briefingCredentials { throw VoiceModelError.IncompleteConfig("nothing selected") })
    }
}
