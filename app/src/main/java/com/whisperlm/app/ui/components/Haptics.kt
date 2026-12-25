package com.whisperlm.app.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

/** Small answers of the phone to the finger. Uses the system's own patterns and respects its settings. */
class Haptics(private val view: View?, private val enabled: Boolean) {
    /** Something was touched. */
    fun tick() = play(HapticFeedbackConstants.CLOCK_TICK)

    /** Something was chosen or moved into place. */
    fun click() = play(HapticFeedbackConstants.CONTEXT_CLICK)

    /** Something important began or ended. */
    fun confirm() = play(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)

    fun reject() = play(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)

    fun hold() = play(HapticFeedbackConstants.LONG_PRESS)

    private fun play(constant: Int) {
        if (enabled) view?.performHapticFeedback(constant)
    }
}

val LocalHaptics = staticCompositionLocalOf { Haptics(null, false) }
