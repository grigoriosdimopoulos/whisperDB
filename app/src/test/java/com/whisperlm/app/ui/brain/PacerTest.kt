package com.whisperlm.app.ui.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PacerTest {
    private val wanted = 1 / 60f

    /** Draws for some time on a phone that needs [cost] seconds for a million pixels, and says how often the effort changed. */
    private fun Pacer.draw(seconds: Float, cost: Float): Int {
        var passed = 0f
        var changes = 0
        while (passed < seconds) {
            val real = maxOf(wanted, effort.pause, cost * effort.pixels / 1e6f)
            if (measure(real, wanted)) changes++
            passed += real
        }
        return changes
    }

    @Test fun aFastPhoneDrawsEverythingAllTheTime() {
        val pacer = Pacer(calm = false)
        assertEquals(0, pacer.draw(300f, cost = 0.010f))
        assertEquals(1_050_000f, pacer.effort.pixels)
        assertTrue(pacer.effort.fine)
    }

    @Test fun aSlowPhoneFindsItsMeasureWithinSeconds() {
        val pacer = Pacer(calm = false)
        pacer.draw(5f, cost = 0.060f)
        // At least 40 pictures a second, and no worse a picture than that needs.
        assertEquals(400_000f, pacer.effort.pixels)
    }

    @Test fun itDoesNotKeepSwitchingBackAndForth() {
        val pacer = Pacer(calm = false)
        pacer.draw(5f, cost = 0.060f)
        assertTrue(pacer.draw(1_200f, cost = 0.060f) <= 12)
    }

    @Test fun withoutAGraphicsProcessorItLeavesTimeForTheRest() {
        val pacer = Pacer(calm = false)
        pacer.draw(20f, cost = 3f)
        val onePicture = 3f * pacer.effort.pixels / 1e6f
        assertTrue(pacer.effort.pause >= 1.5f * onePicture)
        assertFalse(pacer.effort.fine)
    }

    @Test fun aHardMomentDoesNotSpoilThePictureForGood() {
        val pacer = Pacer(calm = false)
        pacer.draw(4f, cost = 0.100f)
        assertTrue(pacer.effort.pixels < 500_000f)
        pacer.draw(120f, cost = 0.010f)
        assertEquals(1_050_000f, pacer.effort.pixels)
    }

    @Test fun calmMeansFewerPixels() {
        val pacer = Pacer(calm = true)
        pacer.draw(200f, cost = 0.001f)
        assertEquals(400_000f, pacer.effort.pixels)
    }

    @Test fun aPauseIsNotSlowness() {
        val pacer = Pacer(calm = false)
        repeat(40) { assertFalse(pacer.measure(60f, wanted)) }
        assertEquals(1_050_000f, pacer.effort.pixels)
    }
}
