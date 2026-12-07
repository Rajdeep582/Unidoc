package com.rajdeep.unidoc.core.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStateTest {
    private fun state() = ZoomState(CoroutineScope(Dispatchers.Unconfined)).apply {
        viewport = IntSize(1000, 2000)
        content = Rect(50f, 300f, 950f, 1573f) // fitted page, not centred vertically
    }

    @Test
    fun pinchKeepsThePointUnderTheFingers() {
        val z = state()
        val finger = Offset(300f, 600f)
        val before = z.toContent(finger)
        z.transform(finger, Offset.Zero, 2f)
        assertEquals(2f, z.scale, 1e-4f)
        val after = z.toContent(finger)
        assertEquals(before.x, after.x, 0.5f)
        assertEquals(before.y, after.y, 0.5f)
    }

    @Test
    fun zoomStaysWithinLimitsAndNeverShowsAGap() {
        val z = state()
        z.transform(Offset(500f, 900f), Offset.Zero, 50f)
        assertEquals(5f, z.scale, 1e-4f)
        z.pan(Offset(10_000f, 10_000f))
        // Scaled page's left/top edges may not come inside the viewport.
        val topLeft = z.toViewport(Offset.Zero)
        assertTrue("left ${topLeft.x}", topLeft.x <= 0.5f)
        assertTrue("top ${topLeft.y}", topLeft.y <= 0.5f)
        z.pan(Offset(-20_000f, -20_000f))
        val bottomRight = z.toViewport(Offset(900f, 1273f))
        assertTrue("right ${bottomRight.x}", bottomRight.x >= 999.5f)
        assertTrue("bottom ${bottomRight.y}", bottomRight.y >= 1999.5f)
        z.transform(Offset(500f, 900f), Offset.Zero, 0.01f)
        assertEquals(1f, z.scale, 1e-4f)
    }

    @Test
    fun atFitAPanDoesNothing() {
        val z = state()
        z.pan(Offset(200f, 200f))
        assertEquals(Offset.Zero, z.offset)
    }
}
