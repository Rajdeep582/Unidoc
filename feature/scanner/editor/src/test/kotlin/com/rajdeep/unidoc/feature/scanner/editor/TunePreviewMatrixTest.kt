package com.rajdeep.unidoc.feature.scanner.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TunePreviewMatrixTest {
    /** Renderer formula for a grey level: contrast about mid-grey, then brightness. */
    private fun render(v: Float, b: Float, c: Float): Float {
        val a = 1f + c * 0.6f
        return a * v + b * 60f + (1 - a) * 128f
    }

    private fun apply(m: FloatArray, v: Float) = m[0] * v + m[1] * v + m[2] * v + m[4]

    @Test
    fun noChangeMeansNoMatrix() {
        val same = mapOf(Adjustment.BRIGHTNESS to 0.3f, Adjustment.CONTRAST to -0.2f)
        assertNull(tunePreviewMatrix(same, same))
    }

    @Test
    fun previewMatchesRendererForGreys() {
        val from = mapOf(Adjustment.BRIGHTNESS to 0.2f, Adjustment.CONTRAST to 0.1f)
        val to = mapOf(Adjustment.BRIGHTNESS to -0.4f, Adjustment.CONTRAST to 0.5f)
        val m = tunePreviewMatrix(from, to)!!
        for (v in listOf(20f, 90f, 128f, 200f)) {
            // The image on screen already has `from`; the preview must land where `to` would.
            val shown = render(v, 0.2f, 0.1f)
            assertEquals(render(v, -0.4f, 0.5f), apply(m, shown), 0.05f)
        }
    }
}
