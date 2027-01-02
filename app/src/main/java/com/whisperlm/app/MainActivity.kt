package com.whisperlm.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.animation.AccelerateInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.ui.MnemeRoot
import com.whisperlm.app.ui.RootModel
import com.whisperlm.app.ui.navigation.Places
import com.whisperlm.app.ui.navigation.Tab
import com.whisperlm.app.ui.theme.MnemeTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var notifications: Notifications
    private val root: RootModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { root.preferences.value == null }
        // Straight through the letter and into the brain.
        splash.setOnExitAnimationListener { screen ->
            // There is no icon when the system decided to show none, and asking for it then fails.
            runCatching { screen.iconView }.getOrNull()
                ?.animate()?.scaleX(2.2f)?.scaleY(2.2f)?.alpha(0f)?.setDuration(420)?.setInterpolator(AccelerateInterpolator())?.start()
            screen.view.animate().alpha(0f).setStartDelay(120).setDuration(380).withEndAction(screen::remove).start()
        }
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // What came with this intent was taken in when it came. Android hands the same one over once more when somebody finds the app
        // in the list of recent ones, and then gigabytes would be copied again that nobody has asked for.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) receive(intent)
        setContent { MnemeTheme { MnemeRoot(root) } }
    }

    override fun onStart() {
        super.onStart()
        notifications.seen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    /** Recordings that another app shares with us, models that somebody has touched where they were downloaded, and taps on our notifications. */
    private fun receive(intent: Intent) {
        val given = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        // An app that shares recordings says so. One that shares several kinds of files does not, but whoever keeps a file knows what it is.
        val (sounds, models) = given.partition { isSound(intent.type) || isSound(runCatching { contentResolver.getType(it) }.getOrNull()) }
        if (models.isNotEmpty()) {
            root.bring(models)
            root.goTo(Places.WORKSHOP)
        }
        if (sounds.isNotEmpty()) {
            root.import(sounds)
            root.goTo(Tab.Hearing.route)
        }
        intent.getStringExtra(EXTRA_PLACE)?.let(root::goTo)
    }

    private fun isSound(type: String?) = type != null && (type.startsWith("audio/") || type.startsWith("video/") || type == "application/ogg")

    companion object {
        const val EXTRA_PLACE = "place"
    }
}
