package dev.mobwriter.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveTest {
    @Test
    fun below840StaysSinglePane() {
        assertEquals(PaneSpec(false, 0f, 0f, 839f), paneSpec(839f, listCollapsed = false))
    }

    @Test
    fun from840TheListSitsBesideTheMainPane() {
        assertEquals(PaneSpec(true, 300f, 0f, 540f), paneSpec(840f, listCollapsed = false))
        assertEquals(PaneSpec(true, 300f, 0f, 899f), paneSpec(1199f, listCollapsed = false))
    }

    @Test
    fun from1200TheInfoPaneAppears() {
        assertEquals(PaneSpec(true, 300f, 260f, 640f), paneSpec(1200f, listCollapsed = false))
    }

    @Test
    fun collapsingTheListKeepsTheBreakpointsAndWidensTheMainPane() {
        assertEquals(PaneSpec(false, 0f, 0f, 839f), paneSpec(839f, listCollapsed = true))
        assertEquals(PaneSpec(true, 48f, 0f, 792f), paneSpec(840f, listCollapsed = true))
        assertEquals(PaneSpec(true, 48f, 0f, 1151f), paneSpec(1199f, listCollapsed = true))
        assertEquals(PaneSpec(true, 48f, 260f, 892f), paneSpec(1200f, listCollapsed = true))
    }

    @Test
    fun sourcePreviewNeedsTwoReadableColumns() {
        assertFalse(fitsSourcePreview(719f))
        assertTrue(fitsSourcePreview(720f))
    }

    @Test
    fun shortcutsUseCommandOnAppleAndControlElsewhere() {
        assertTrue(isShortcutModifier("Windows 11 10.0", ctrl = true, meta = false))
        assertFalse(isShortcutModifier("Windows 11 10.0", ctrl = false, meta = true))
        assertTrue(isShortcutModifier("Mac OS X 26.1", ctrl = false, meta = true))
        assertFalse(isShortcutModifier("Mac OS X 26.1", ctrl = true, meta = false))
        assertTrue(isShortcutModifier("Web", ctrl = true, meta = false))
        assertTrue(isShortcutModifier("Web", ctrl = false, meta = true))
    }
}
