package com.wangzan101.mika.settings

import com.wangzan101.mika.core.agent.SpeedFlags
import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureFlagsSpeedTest {
    @Test fun freshInstallHasExperimentsOff() {
        assertEquals(SpeedFlags.OFF, FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs()).speedFlags())
    }

    /** 旧安装存着的已转正开关读到就略过,还在实验的那一项照旧读回、能改。 */
    @Test fun storedPromotedSwitchesAreSkippedAndDeepLinksStayAsTheyWere() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("speed_flags", "deepLinks,inlineScreen,replay=off").commit()
        val flags = FeatureFlags(prefs)
        assertEquals(SpeedFlags(deepLinks = true), flags.speedFlags())
        flags.setSpeed(SpeedFlags.OFF)
        assertEquals(SpeedFlags.OFF, FeatureFlags(prefs).speedFlags())
    }
}
