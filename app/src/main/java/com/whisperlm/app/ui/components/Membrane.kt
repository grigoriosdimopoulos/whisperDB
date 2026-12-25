package com.whisperlm.app.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.InscriptionFont
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAU = 2 * PI.toFloat()

/**
 * The outline of a living cell: a circle that never keeps still.
 *
 * @param time one full turn of its movement, 0 to 1; whole multiples only, so it closes without a jump
 */
internal fun Path.membrane(center: Offset, radius: Float, wobble: Float, time: Float, seed: Float, points: Int = 28): Path {
    rewind()
    val t = time * TAU
    fun at(i: Int): Offset {
        val a = i * TAU / points
        val r = radius * (1 + wobble * (0.5f * sin(3 * a + t + seed) + 0.32f * sin(5 * a - 2 * t + seed * 2.3f) + 0.18f * sin(8 * a + 3 * t + seed * 4.1f)))
        return Offset(center.x + r * cos(a), center.y + r * sin(a))
    }
    var from = at(0)
    var mid = (at(points - 1) + from) / 2f
    moveTo(mid.x, mid.y)
    for (i in 0 until points) {
        val next = at((i + 1) % points)
        mid = (from + next) / 2f
        quadraticTo(from.x, from.y, mid.x, mid.y)
        from = next
    }
    close()
    return this
}

/** Decoded photos of people; they are small and few. */
private val photos = LruCache<String, ImageBitmap>(48)

@Composable
fun rememberPhoto(path: String?): ImageBitmap? {
    val image by produceState(path?.let(photos::get), path) {
        value = path?.let { p ->
            photos[p] ?: withContext(Dispatchers.IO) { BitmapFactory.decodeFile(p)?.asImageBitmap() }?.also { photos.put(p, it) }
        }
    }
    return image
}

/** A person: their photo or first letter inside a living cell. */
@Composable
fun Face(
    name: String,
    photoPath: String?,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    alive: Boolean = false,
    /** How lively the cell is right now, 0 to 1. */
    level: () -> Float = { 0f },
) {
    val photo = rememberPhoto(photoPath)
    val pulse = if (alive) rememberPulse(9_000) else null
    val seed = remember(name) { (name.hashCode() and 0xFF) / 40f }
    val path = remember { Path() }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val time = pulse?.invoke() ?: 0f
            val lift = level()
            val r = this.size.minDimension / 2 * 0.86f
            val stroke = (r * 0.055f).coerceAtLeast(1.2.dp.toPx())
            if (alive) halo(center, r * (1.45f + 0.35f * lift), color.copy(alpha = 0.20f + 0.35f * lift))
            path.membrane(center, r, 0.035f + 0.10f * lift, time, seed)
            drawPath(path, Brush.radialGradient(listOf(color.copy(alpha = 0.34f), color.copy(alpha = 0.10f)), center, r * 1.1f))
            drawPath(path, Ink.Void.copy(alpha = 0.35f))
            drawPath(path, color.copy(alpha = 0.95f), style = Stroke(stroke))
            if (alive) {
                path.membrane(center, r * (1.10f + 0.06f * lift), 0.05f + 0.10f * lift, 1f - time, seed + 1.7f)
                drawPath(path, color.copy(alpha = 0.28f), style = Stroke(stroke * 0.55f))
            }
        }
        if (photo != null) {
            Image(photo, null, Modifier.fillMaxSize().padding(size * 0.12f).clip(CircleShape), contentScale = ContentScale.Crop)
        } else {
            Text(
                name.trim().firstOrNull()?.uppercase() ?: "·", color = lerpColor(color, Color.White, 0.45f), fontFamily = InscriptionFont, fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.40f).sp, lineHeight = (size.value * 0.44f).sp,
            )
        }
    }
}
