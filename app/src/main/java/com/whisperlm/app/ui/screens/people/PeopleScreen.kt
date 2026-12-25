package com.whisperlm.app.ui.screens.people

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.domain.Person
import com.whisperlm.app.ui.LocalFrame
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.Face
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkField
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.halo
import com.whisperlm.app.ui.components.lerpColor
import com.whisperlm.app.ui.components.rememberPulse
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.navigation.fliesAs
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.screens.oracle.Arriving
import com.whisperlm.app.ui.screens.person.PersonSheet
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.InscriptionFont
import kotlin.math.sin

class PeopleActions(
    val open: (Long) -> Unit = {},
    val save: (Person) -> Unit = {},
    val openDialogues: () -> Unit = {},
)

@Composable
fun PeopleScreen(model: PeopleModel, open: (Long) -> Unit, openDialogues: () -> Unit) {
    val actions = remember(model, open) { PeopleActions(open, { model.save(it, open) }, openDialogues) }
    PeopleContent(model.circle.collectAsStateWithLifecycle().value, actions)
}

/** The colour of a person, the same everywhere. */
fun Person.color(): Color = if (isSelf) Ink.Gold else Ink.voice(id.toInt())

@Composable
fun PeopleContent(circle: Circle?, actions: PeopleActions) {
    BrainMood(Region.Fusiform, dim = 0.40f, activity = 0.10f)
    var adding by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().fadingAtBars(withBar = true).verticalScroll(rememberScrollState()).padding(screenPadding(withBar = true)), horizontalAlignment = Alignment.CenterHorizontally) {
        val others = circle?.people?.count { !it.isSelf } ?: 0
        SectionTitle("ΠΡΟΣΩΠΑ", if (others == 0) "Οι άνθρωποι που θυμάμαι" else "Θυμάμαι ${Format.count(others, "άνθρωπο", "ανθρώπους")}") {
            GlyphButton(Glyphs.Plus, "Νέο πρόσωπο", { adding = true }, tint = Ink.PaleGold, framed = true)
        }
        if (circle == null) return@Column
        if (others == 0) {
            Empty(circle) { adding = true }
        } else {
            if (circle.people.size > 12) {
                InkField(typed, { typed = it }, "Ψάξε ένα όνομα", Modifier.padding(top = 14.dp).widthIn(max = 640.dp), icon = Glyphs.Search)
            }
            val key = Phonetics.plain(typed.trim())
            val shown = if (key.isEmpty()) circle.people else circle.people.filter { key in Phonetics.plain(it.name) }
            Network(shown, circle.bonds, actions.open)
        }
        if (circle.unknownVoices > 0) {
            Glass(Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(top = 18.dp), accent = Ink.Violet) {
                Row(Modifier.touchable(RoundedCornerShape(24.dp), onClick = actions.openDialogues).padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Voice, null, Modifier.size(24.dp), tint = Ink.Violet)
                    Text(
                        "${Format.count(circle.unknownVoices, "φωνή", "φωνές")} χωρίς όνομα. Άνοιξε μια συνομιλία και άγγιξέ τις για να τις συστήσεις.",
                        Modifier.weight(1f).padding(horizontal = 13.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text,
                    )
                    Icon(Glyphs.Next, null, Modifier.size(18.dp), tint = Ink.Faint)
                }
            }
        }
    }
    if (adding) PersonSheet(null, { adding = false }, actions.save)
}

@Composable
private fun Empty(circle: Circle, add: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy((-14).dp), verticalAlignment = Alignment.CenterVertically) {
            Face("Α", null, Ink.Teal, 76.dp, alive = true)
            Face(circle.people.firstOrNull { it.isSelf }?.name ?: "Μ", circle.people.firstOrNull { it.isSelf }?.photoPath, Ink.Gold, 108.dp, alive = true)
            Face("Ω", null, Ink.Violet, 76.dp, alive = true)
        }
        Text("Κανένας ακόμα", style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
        Text(
            "Όταν δίνεις όνομα σε μια φωνή, μαθαίνω πώς ακούγεται και την αναγνωρίζω μόνη μου στην επόμενη συνομιλία.",
            Modifier.widthIn(max = 360.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft, textAlign = TextAlign.Center,
        )
        InkButton("Νέο πρόσωπο", add, icon = Glyphs.Plus)
    }
}

/** Where every face sits. Rows of different length make it look grown and not arranged. */
private class Seat(val person: Person, val x: Dp, val y: Dp, val size: Dp, val room: Dp)

private fun seats(people: List<Person>, width: Dp): Pair<List<Seat>, Dp> {
    val perRow = (width / 104.dp).toInt().coerceIn(2, 7)
    val out = ArrayList<Seat>()
    var y = 12.dp
    var i = 0
    var row = 0
    while (i < people.size) {
        // The owner alone at the top, then fewer and more in turn.
        val n = (if (row == 0 && people[0].isSelf) 1 else if (row % 2 == 1) perRow - 1 else perRow).coerceAtLeast(1).coerceAtMost(people.size - i)
        val cell = width / n.coerceAtLeast(if (row == 0) 1 else perRow - 1)
        val left = (width - cell * n) / 2
        for (k in 0 until n) {
            val person = people[i + k]
            val size = if (person.isSelf) 118.dp else (74 + 7 * person.dialogueCount.coerceAtMost(4)).dp
            // Always the same small shift for the same person.
            val seed = person.id.toInt() * 37 + 11
            val free = if (person.isSelf) 0f else ((cell - 100.dp) / 20.dp).coerceIn(0.3f, 1f)
            val dx = ((seed % 17) - 8).dp * free
            val dy = ((seed / 3 % 23) - 11).dp * if (person.isSelf) 0f else 1f
            out += Seat(person, left + cell * (k + 0.5f) + dx, y + size / 2 + dy + (if (person.isSelf) 0.dp else 8.dp), size, cell.coerceAtMost(124.dp))
        }
        y += if (row == 0 && n == 1) 172.dp else 150.dp
        i += n
        row++
    }
    return out to y
}

@Composable
private fun Network(people: List<Person>, bonds: List<Bond>, open: (Long) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().widthIn(max = 760.dp).padding(top = 10.dp)) {
        val (seats, height) = remember(people, maxWidth) { seats(people, maxWidth) }
        Box(Modifier.fillMaxWidth().height(height)) {
            Fibres(seats, bonds)
            seats.forEachIndexed { i, seat ->
                key(seat.person.id) {
                    Box(Modifier.offset(seat.x - seat.room / 2, seat.y - seat.size / 2)) {
                        Arriving(delayMillis = 60 + (i * 45).coerceAtMost(900)) {
                            Column(
                                Modifier.width(seat.room).touchable(RoundedCornerShape(28.dp), "Άνοιγμα", glow = seat.person.color()) { open(seat.person.id) }.padding(bottom = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Face(seat.person.name, seat.person.photoPath, seat.person.color(), seat.size, Modifier.fliesAs("face ${seat.person.id}"), alive = seats.size <= 24)
                                Text(
                                    seat.person.name, Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp), color = Ink.Text, fontFamily = InscriptionFont, fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    when {
                                        seat.person.isSelf -> "εσύ"
                                        seat.person.relation.isNotBlank() -> seat.person.relation
                                        seat.person.dialogueCount > 0 -> Format.count(seat.person.dialogueCount, "συνομιλία", "συνομιλίες")
                                        else -> "δεν έχει ακουστεί"
                                    },
                                    Modifier.padding(horizontal = 4.dp), color = Ink.Soft, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One nerve fibre between two faces. */
private class Fibre(val path: Path, val from: Color, val to: Color, val strength: Float, val seed: Float) {
    val measure = PathMeasure().apply { setPath(path, false) }
}

/** Faces are joined by nerves: faintly to their neighbours, strongly to those they were heard with. */
@Composable
private fun Fibres(seats: List<Seat>, bonds: List<Bond>) {
    val density = LocalDensity.current
    val pulse = rememberPulse(9_000)
    val fibres = remember(seats, bonds, density) {
        with(density) {
            val byId = seats.associateBy { it.person.id }
            val out = ArrayList<Fibre>()
            fun join(a: Seat, b: Seat, strength: Float) {
                val p = Offset(a.x.toPx(), a.y.toPx())
                val q = Offset(b.x.toPx(), b.y.toPx())
                val d = q - p
                val seed = ((a.person.id * 31 + b.person.id * 17) % 100) / 100f
                val bend = (seed - 0.5f) * 0.42f
                val normal = Offset(-d.y, d.x) * bend
                val path = Path().apply {
                    moveTo(p.x, p.y)
                    cubicTo(p.x + d.x * 0.3f + normal.x, p.y + d.y * 0.3f + normal.y, p.x + d.x * 0.7f + normal.x * 0.6f, p.y + d.y * 0.7f + normal.y * 0.6f, q.x, q.y)
                }
                out += Fibre(path, a.person.color(), b.person.color(), strength, seed)
            }
            val strong = HashSet<Pair<Long, Long>>()
            for (bond in bonds) {
                val a = byId[bond.a] ?: continue
                val b = byId[bond.b] ?: continue
                strong += bond.a to bond.b
                join(a, b, (0.45f + 0.18f * bond.times).coerceAtMost(1f))
            }
            seats.forEachIndexed { i, seat ->
                // The nearest one that came before: everybody hangs together.
                val near = seats.take(i).minByOrNull { (it.x - seat.x).value.let { d -> d * d } + (it.y - seat.y).value.let { d -> d * d } } ?: return@forEachIndexed
                val pair = minOf(near.person.id, seat.person.id) to maxOf(near.person.id, seat.person.id)
                if (pair !in strong) join(near, seat, 0.16f)
            }
            out
        }
    }
    // Nerves end at the skin of a cell and pass behind all others.
    val cells = remember(seats, density) {
        with(density) { Path().apply { for (seat in seats) addOval(Rect(Offset(seat.x.toPx(), seat.y.toPx()), seat.size.toPx() / 2 * 0.87f)) } }
    }
    Canvas(Modifier.fillMaxSize()) {
        val time = pulse()
        clipPath(cells, ClipOp.Difference) {
            for (fibre in fibres) {
                val color = lerpColor(fibre.from, fibre.to, 0.5f)
                drawPath(fibre.path, color.copy(alpha = 0.10f * fibre.strength), style = Stroke(7.dp.toPx(), cap = StrokeCap.Round), blendMode = BlendMode.Plus)
                drawPath(fibre.path, color.copy(alpha = 0.55f * fibre.strength), style = Stroke((0.8f + 1.1f * fibre.strength).dp.toPx(), cap = StrokeCap.Round))
                if (fibre.strength < 0.3f) continue
                // Signals run both ways between people who talk to each other.
                for (k in 0..1) {
                    val t = (time * 3 + fibre.seed + k * 0.5f) % 1f
                    val at = fibre.measure.getPosition(fibre.measure.length * if (k == 0) t else 1 - t)
                    val fade = sin(t * Math.PI.toFloat())
                    halo(at, 9.dp.toPx(), (if (k == 0) fibre.from else fibre.to).copy(alpha = 0.8f * fade * fibre.strength))
                    drawCircle(Color.White.copy(alpha = fade), 1.5.dp.toPx(), at)
                }
            }
        }
    }
}
