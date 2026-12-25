package com.whisperlm.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** All symbols of the app, drawn like its letters: one even line, with rings where nerves would end. */
object Glyphs {
    /** The tripod of Delphi. */
    val Oracle = glyph(
        "oracle", "M5,8.8 H19 C19,12.2 16.2,14.2 12,14.2 C7.8,14.2 5,12.2 5,8.8 Z", "M8,13.4 L6.2,20.6", "M16,13.4 L17.8,20.6", "M12,14.2 V20.6",
        "M12,6.2 C10.2,4.9 13.8,4.1 12,2.6",
    )
    val Dialogues = glyph(
        "dialogues",
        "M9.5,4 C5.7,4 3,6.3 3,9.2 C3,10.9 3.9,12.4 5.4,13.3 L5,16.2 L7.9,14.2 C8.4,14.35 8.9,14.4 9.5,14.4 C13.3,14.4 16,12.1 16,9.2 C16,6.3 13.3,4 9.5,4 Z",
        "M18.4,9.4 C20,10.3 21,11.9 21,13.7 C21,15.2 20.2,16.6 18.9,17.4 L19.3,20.2 L16.6,18.4 C16.1,18.5 15.6,18.55 15,18.55 C13.2,18.55 11.6,17.9 10.5,16.9",
    )
    val Ear = glyph(
        "ear",
        "M7,9.5 C7,6 9.3,3.4 12.3,3.4 C15.3,3.4 17.5,5.8 17.5,8.9 C17.5,12.7 14.2,13.3 14.2,16.7 C14.2,19 12.8,20.6 10.9,20.6 C9.2,20.6 8,19.3 8,17.7",
        "M9.8,9.6 C9.8,7.7 10.8,6.4 12.3,6.4 C13.8,6.4 14.7,7.5 14.7,9 C14.7,10.8 12.4,11 12.4,13.2",
    )
    val Mic = glyph("mic", "M12,3 A3,3 0 0 1 15,6 V11.2 A3,3 0 0 1 9,11.2 V6 A3,3 0 0 1 12,3 Z", "M6,11.2 A6,6 0 0 0 18,11.2", "M12,17.2 V20.6", "M9,20.6 H15")
    val People = glyph(
        "people", ring(9f, 8f, 3.5f), "M2.8,19.6 C2.8,16.2 5.4,14.2 9,14.2 C12.6,14.2 15.2,16.2 15.2,19.6", "M15.4,4.7 A3.4,3.4 0 0 1 15.4,11.3",
        "M17.6,14.7 C19.9,15.3 21.2,17.1 21.2,19.4",
    )
    val Self = glyph("self", ring(12f, 8f, 4f), "M4.6,20.2 C4.6,16.6 7.7,14.6 12,14.6 C16.3,14.6 19.4,16.6 19.4,20.2")
    val Workshop = glyph(
        "workshop", "M3.5,7 H13.2", "M18,7 H20.5", ring(15.6f, 7f, 2.3f), "M3.5,12.2 H6", "M10.8,12.2 H20.5", ring(8.4f, 12.2f, 2.3f), "M3.5,17.4 H11.6",
        "M16.4,17.4 H20.5", ring(14f, 17.4f, 2.3f),
    )
    val Mind = glyph(
        "mind",
        "M12,5.1 C11.2,3.2 8.2,3.2 7.5,5.3 C5.5,5.4 4.4,7.3 5.1,9 C3.4,10.1 3.4,12.6 5,13.7 C4.6,15.8 6.2,17.4 8,17.2 C8.7,19.6 11.3,20.1 12,18.3 Z",
        "M12,5.1 C12.8,3.2 15.8,3.2 16.5,5.3 C18.5,5.4 19.6,7.3 18.9,9 C20.6,10.1 20.6,12.6 19,13.7 C19.4,15.8 17.8,17.4 16,17.2 C15.3,19.6 12.7,20.1 12,18.3",
        "M7.9,9.3 C9.3,9.1 9.9,10 9.7,11.2", "M16.1,9.3 C14.7,9.1 14.1,10 14.3,11.2", "M8.3,14 C9.2,13.5 9.9,13.8 10.2,14.6", "M15.7,14 C14.8,13.5 14.1,13.8 13.8,14.6",
    )
    val Send = glyph("send", "M12,20 V4.6", "M5.6,10.6 L12,4.2 L18.4,10.6")
    val Stop = glyph("stop", fill = "M8.2,6.6 H15.8 A1.6,1.6 0 0 1 17.4,8.2 V15.8 A1.6,1.6 0 0 1 15.8,17.4 H8.2 A1.6,1.6 0 0 1 6.6,15.8 V8.2 A1.6,1.6 0 0 1 8.2,6.6 Z")
    val Play = glyph("play", "M8.5,5.6 V18.4 L18.6,12 Z", fill = "M8.5,5.6 V18.4 L18.6,12 Z")
    val Pause = glyph("pause", "M9,6.2 V17.8", "M15,6.2 V17.8", width = 2.9f)
    val Close = glyph("close", "M6,6 L18,18", "M18,6 L6,18")
    val Back = glyph("back", "M19.5,12 H5", "M11,5.6 L4.6,12 L11,18.4")
    val More = glyph("more", fill = dot(5.4f, 12f, 1.6f) + dot(12f, 12f, 1.6f) + dot(18.6f, 12f, 1.6f))
    val Search = glyph("search", ring(10.6f, 10.6f, 6.2f), "M15.2,15.2 L20.2,20.2")
    val Plus = glyph("plus", "M12,5 V19", "M5,12 H19")
    val Trash = glyph("trash", "M4.6,7 H19.4", "M9.4,7 V4.4 H14.6 V7", "M6.4,7 L7.3,20 H16.7 L17.6,7", "M10.3,11 V16.2", "M13.7,11 V16.2")
    val Edit = glyph(
        "edit", "M4.4,19.6 L5.5,15.3 L15.9,4.9 A1.9,1.9 0 0 1 18.6,4.9 L19.1,5.4 A1.9,1.9 0 0 1 19.1,8.1 L8.7,18.5 Z", "M14,6.8 L17.2,10",
    )
    val Check = glyph("check", "M4.8,12.6 L9.9,17.6 L19.4,6.8")
    val Copy = glyph(
        "copy", "M9.6,8 H18 A1.6,1.6 0 0 1 19.6,9.6 V19 A1.6,1.6 0 0 1 18,20.6 H9.6 A1.6,1.6 0 0 1 8,19 V9.6 A1.6,1.6 0 0 1 9.6,8 Z",
        "M4.4,15.6 V5 A1.6,1.6 0 0 1 6,3.4 H15",
    )
    val Again = glyph("again", "M19.6,12 A7.6,7.6 0 1 1 17.1,6.4", "M17.5,2.8 V6.8 H13.5")
    val Share = glyph("share", ring(17.6f, 5.6f, 2.4f), ring(6.2f, 12f, 2.4f), ring(17.6f, 18.4f, 2.4f), "M8.3,10.8 L15.5,6.8", "M8.3,13.2 L15.5,17.2")
    val Import = glyph("import", "M12,3.6 V14.6", "M7.2,10.2 L12,15 L16.8,10.2", "M4.4,15.6 V18.6 A1.8,1.8 0 0 0 6.2,20.4 H17.8 A1.8,1.8 0 0 0 19.6,18.6 V15.6")
    val Clock = glyph("clock", ring(12f, 12f, 8.3f), "M12,7.2 V12 L15.2,14.1")
    val Photo = glyph(
        "photo",
        "M5.6,7 H8 L9.5,4.8 H14.5 L16,7 H18.4 A1.7,1.7 0 0 1 20.1,8.7 V17.5 A1.7,1.7 0 0 1 18.4,19.2 H5.6 A1.7,1.7 0 0 1 3.9,17.5 V8.7 A1.7,1.7 0 0 1 5.6,7 Z",
        ring(12f, 12.9f, 3.4f),
    )
    val Link = glyph(
        "link", "M10,5 H6.2 A1.7,1.7 0 0 0 4.5,6.7 V17.8 A1.7,1.7 0 0 0 6.2,19.5 H17.3 A1.7,1.7 0 0 0 19,17.8 V14", "M14,4.4 H19.6 V10", "M19.6,4.4 L11,13",
    )
    val Back10 = glyph("back10", "M4.4,12.6 A7.6,7.6 0 1 0 6.9,7", "M6.5,3.2 V7.2 H10.5", "M9.3,10.8 L10.4,10 V15.4", TEN_ZERO, width = 1.5f)
    val Forward10 = glyph("forward10", "M19.6,12.6 A7.6,7.6 0 1 1 17.1,7", "M17.5,3.2 V7.2 H13.5", "M9.3,10.8 L10.4,10 V15.4", TEN_ZERO, width = 1.5f)
    val Bolt = glyph("bolt", "M13.2,3 L5.6,13.4 H11.2 L10.2,21 L18.4,10.2 H12.6 Z")
    val Spark = glyph("spark", "M12,3.6 C12.6,8.8 15.2,11.4 20.4,12 C15.2,12.6 12.6,15.2 12,20.4 C11.4,15.2 8.8,12.6 3.6,12 C8.8,11.4 11.4,8.8 12,3.6 Z")
    val Eye = glyph("eye", "M2.8,12 C5,7.9 8.2,5.8 12,5.8 C15.8,5.8 19,7.9 21.2,12 C19,16.1 15.8,18.2 12,18.2 C8.2,18.2 5,16.1 2.8,12 Z", ring(12f, 12f, 3f))
    val Info = glyph("info", ring(12f, 12f, 8.3f), "M12,11.2 V16.4", fill = dot(12f, 7.9f, 1.05f))
    val Next = glyph("next", "M9.2,5.6 L15.6,12 L9.2,18.4")
    val Down = glyph("down", "M5.6,9.2 L12,15.6 L18.4,9.2")
    val Warning = glyph("warning", "M12,4.2 L20.6,19.4 H3.4 Z", "M12,10 V14", fill = dot(12f, 16.7f, 1f))
    val Voice = glyph("voice", "M4,10.4 V13.6", "M8,7.4 V16.6", "M12,4 V20", "M16,7.4 V16.6", "M20,10.4 V13.6")
    val Text = glyph("text", "M4.6,6.4 H19.4", "M4.6,11.2 H19.4", "M4.6,16 H13.4")
    val Language = glyph("language", ring(12f, 12f, 8.3f), "M3.7,12 H20.3", "M12,3.7 C8,8 8,16 12,20.3", "M12,3.7 C16,8 16,16 12,20.3")

    private const val TEN_ZERO = "M14,10 C15.2,10 15.7,11.1 15.7,12.7 C15.7,14.3 15.2,15.4 14,15.4 C12.8,15.4 12.3,14.3 12.3,12.7 C12.3,11.1 12.8,10 14,10 Z"

    private fun ring(x: Float, y: Float, r: Float) = "M${x - r},$y a$r,$r 0 1 0 ${2 * r},0 a$r,$r 0 1 0 ${-2 * r},0 Z "

    private fun dot(x: Float, y: Float, r: Float) = ring(x, y, r)

    private fun glyph(name: String, vararg strokes: String, fill: String? = null, width: Float = 1.6f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            fill?.let { addPath(addPathNodes(it), fill = SolidColor(Color.White)) }
            for (stroke in strokes) {
                addPath(
                    addPathNodes(stroke), stroke = SolidColor(Color.White), strokeLineWidth = width,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}
