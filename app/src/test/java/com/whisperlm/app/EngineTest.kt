package com.whisperlm.app

import com.whisperlm.app.ml.gpu.GpuProbeService.Companion.sameWords
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    private val right = "1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12"

    @Test fun rightAnswersMayDifferNearTheirEnd() {
        assertTrue(sameWords(right, right))
        assertTrue(sameWords(right, "1,2,3,4,5,6,7,8,9,10,11,12."))
        assertTrue(sameWords(right, "1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11"))
    }

    @Test fun brokenArithmeticIsNoticed() {
        assertFalse(sameWords(right, "!!!!!!!!!!!!"))
        assertFalse(sameWords(right, ""))
        assertFalse(sameWords("", ""))
        assertFalse(sameWords(right, "1, 2, 3 3 3 3 3 3 3 3 3"))
        assertFalse(sameWords("the the the the", right))
    }
}
