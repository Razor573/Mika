package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.core.screen.uistate.UiTreeNode
import com.wangzan101.mika.core.screen.uistate.UiWindowTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusedWindowTest {
    private val title = UiTreeNode("TextView", emptyList(), ref = "@title", text = "Moments")
    private val button = UiTreeNode("Button", emptyList(), ref = "@ok", clickable = true)
    private val app = UiWindowTree(4, "application", 3, null, "current.app", true, true, listOf(title))
    private val names = setOf("@title", "@ok")

    @Test fun systemBarsAndUnderlyingWindowsCannotMakeATitleOnlyAppUsable() {
        val lower = app.copy(id = 3, focused = false, nodes = listOf(button))
        val system = app.copy(id = 5, type = "system", nodes = listOf(button))
        assertEquals(0, focusedControlCount(listOf(system, app, lower), names))
        assertEquals(0, focusedControlCount(listOf(system, lower), names))
        assertEquals(0, focusedControlCount(listOf(app, lower.copy(focused = true)), names))
    }

    @Test fun onlyIdentifiableEnabledControlsInTheFocusedWindowCount() {
        val nested = title.copy(children = listOf(button, button.copy(enabled = false),
            button.copy(secret = true), button.copy(ref = "@unknown")))
        val focused = app.copy(nodes = listOf(nested))
        assertEquals(1, focusedControlCount(listOf(focused), names))
        assertEquals(0, focusedControlCount(listOf(focused.copy(packageName = null)), names))
        assertEquals(0, focusedControlCount(listOf(focused), emptySet()))
    }

    @Test fun discardCountsIfAnyOwnerChangedOrCouldNotBeRechecked() {
        val owner = WindowProbe.Owner(11, 15, 12, 5)
        val counts = WindowProbe.Counts(40, 3)
        for (after in listOf(null, owner.copy(display = 12), owner.copy(task = 16), owner.copy(user = 0), owner.copy(window = 6))) {
            val report = WindowProbe.report(owner, after, "ok", counts)
            assertTrue("stable=false" in report)
            assertFalse("visible=" in report || "interactive=" in report)
        }
        val stable = WindowProbe.report(owner, owner, "ok", counts)
        assertTrue("stable=true status=ok visible=40 interactive=3" in stable)
        val missing = WindowProbe.Owner(11, 15, null, null)
        val unknown = WindowProbe.report(missing, missing, "window_unmatched", null)
        assertFalse("user=" in unknown || "focusedWindow=" in unknown || "visible=" in unknown)
    }
}
