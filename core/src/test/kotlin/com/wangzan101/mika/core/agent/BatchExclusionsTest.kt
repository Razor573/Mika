package com.wangzan101.mika.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BatchExclusionsTest {
    @Test fun excludedStepInvalidatesWholeBatch() {
        val all = listOf("phone_back", "phone_scroll")
        val allowed = allowedBatchTools(all) { it == "phone_scroll" }
        assertEquals(listOf("phone_back"), allowed)
        val args = """{"steps":[{"tool":"phone_back"},{"tool":"phone_scroll"}]}"""
        assertNotNull(BatchRunner.parse(args, all.toSet(), all).first)
        assertNull(BatchRunner.parse(args, all.toSet(), allowed).first)
    }
}
