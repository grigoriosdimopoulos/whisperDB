package com.whisperlm.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.MnemeTheme
import java.io.File

/**
 * Pictures of screens without a phone. They are only written when MNEME_SHOTS names
 * a folder; a picture brain-<name>.png in it takes the place of the living background.
 */
internal object Shots {
    val folder: File? = System.getenv("MNEME_SHOTS")?.let(::File)?.apply { mkdirs() }

    @Composable
    fun Stage(background: String = "b0", dim: Float = 0.35f, content: @Composable () -> Unit) {
        MnemeTheme {
            Box(Modifier.fillMaxSize().background(Ink.Void)) {
                folder?.resolve("brain-$background.png")?.takeIf { it.exists() }?.let {
                    Image(BitmapFactory.decodeFile(it.path).asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Color(0xFF05060F).copy(alpha = dim)))
                }
                content()
            }
        }
    }

    fun take(rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>, name: String) {
        val target = folder ?: return
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        target.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
