package com.whisperlm.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperlm.app.ui.theme.EpigraphStyle
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.InscriptionFont

/** Words about memory that are older than paper, each with the place where it can be read. */
enum class Epigraph(val text: String, val source: String, val meaning: String) {
    Aeschylus(
        "μνήμην ἁπάντων, μουσομήτορ᾽ ἐργάνην", "Αἰσχύλος, Προμηθεὺς Δεσμώτης 461",
        "τη μνήμη των πάντων, που γεννά τις Μούσες",
    ),
    Hippocrates(
        "διὸ φημὶ τὸν ἐγκέφαλον εἶναι τὸν ἑρμηνεύοντα τὴν ξύνεσιν", "Ἱπποκράτης, Περὶ ἱερῆς νούσου",
        "γι' αυτό λέω ότι ο εγκέφαλος είναι εκείνος που ερμηνεύει όσα καταλαβαίνουμε",
    ),
    Plato(
        "δῶρον τοίνυν αὐτὸ φῶμεν εἶναι τῆς τῶν Μουσῶν μητρὸς Μνημοσύνης", "Πλάτων, Θεαίτητος 191d",
        "ας πούμε λοιπόν ότι είναι δώρο της μητέρας των Μουσών, της Μνημοσύνης",
    ),
    Aristotle("ἡ δὲ μνήμη τοῦ γενομένου", "Ἀριστοτέλης, Περὶ μνήμης 449b", "η μνήμη είναι για ό,τι έχει γίνει"),
}

/** The words come out of the dark one after the other. */
@Composable
fun EpigraphView(epigraph: Epigraph, modifier: Modifier = Modifier, delayMillis: Int = 250, withMeaning: Boolean = true) {
    val words = remember(epigraph) { epigraph.text.split(' ') }
    val shown = remember(epigraph) { Animatable(0f) }
    LaunchedEffect(epigraph) { shown.animateTo(1f, tween(words.size * 130 + 600, delayMillis, LinearEasing)) }
    val visible = { index: Int, count: Int -> (shown.value * (count + 3) - index).div(3f).coerceIn(0f, 1f) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(
            buildAnnotatedString {
                append('«')
                words.forEachIndexed { i, word ->
                    withStyle(SpanStyle(color = lerpColor(Color.White, Ink.PaleGold, visible(i, words.size)).copy(alpha = visible(i, words.size)))) { append(word) }
                    if (i < words.lastIndex) append(' ')
                }
                append('»')
            },
            color = Ink.PaleGold.copy(alpha = shown.value), style = EpigraphStyle, textAlign = TextAlign.Center,
        )
        if (withMeaning) {
            Text(
                epigraph.meaning, color = Ink.Soft.copy(alpha = ((shown.value - 0.6f) * 2.5f).coerceIn(0f, 1f)),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            )
        }
        Text(
            epigraph.source, color = Ink.Faint.copy(alpha = ((shown.value - 0.7f) * 3.3f).coerceIn(0f, 1f)),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = InscriptionFont, fontSize = 13.sp), textAlign = TextAlign.Center,
        )
    }
}
