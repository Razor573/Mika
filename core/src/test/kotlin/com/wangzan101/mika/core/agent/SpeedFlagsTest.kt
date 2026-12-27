package com.wangzan101.mika.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SpeedFlagsTest {
    @Test fun parseNoneIsOff() {
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse("none"))
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse(""))
        assertEquals("none", SpeedFlags.OFF.describe())
    }

    @Test fun parseRoundTripsDescribe() {
        val f = SpeedFlags.parse("deepLinks=on")
        assertEquals(SpeedFlags(deepLinks = true), f)
        assertEquals("deepLinks", f.describe())
        assertEquals(f, SpeedFlags.parse(f.describe()))
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse("deepLinks=off"))
    }

    @Test fun unknownKeyRejected() {
        assertThrows(IllegalArgumentException::class.java) { SpeedFlags.parse("warpSpeed=on") }
        assertThrows(IllegalArgumentException::class.java) { SpeedFlags.parse("deepLinks=maybe") }
    }

    /** 已转正或撤掉的开关:旧设置、评测参数里还写着的读到就略过,其余开关照样读得出。 */
    @Test fun retiredKeysIgnored() {
        assertEquals(SpeedFlags(deepLinks = true), SpeedFlags.parse("cacheFriendlyPrune,parallelTasks=on,deepLinks"))
        assertEquals(
            SpeedFlags(deepLinks = true),
            SpeedFlags.parse("adaptiveVision,batchSteps,deepLinks,inlineScreen,lightSteps=off,replay,tablesAtBirth"),
        )
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse("inlineScreen,replay=off"))
    }
}
