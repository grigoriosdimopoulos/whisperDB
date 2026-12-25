package com.whisperlm.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlinx.coroutines.launch

/**
 * A panel that comes up from below for one small job. [content] gets a function that
 * closes the sheet with its animation and then does what it is given.
 */
@Composable
fun InkSheet(onDismiss: () -> Unit, scrollable: Boolean = true, content: @Composable ColumnScope.(close: (after: () -> Unit) -> Unit) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val close: (() -> Unit) -> Unit = { after ->
        scope.launch { state.hide() }.invokeOnCompletion {
            onDismiss()
            after()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        containerColor = Ink.PanelStrong,
        contentColor = Ink.Text,
        scrimColor = Color(0xA605060F),
        dragHandle = {
            Box(Modifier.padding(top = 12.dp, bottom = 6.dp).size(width = 44.dp, height = 4.dp).clip(CircleShape).background(Ink.Gold.copy(alpha = 0.55f)))
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 22.dp)
                .padding(top = 8.dp, bottom = 22.dp)
                .navigationBarsPadding()
                .widthIn(max = 560.dp)
                .align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) { content(close) }
    }
}

@Composable
fun SheetTitle(text: String, caption: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(text, style = MaterialTheme.typography.titleLarge, color = Ink.PaleGold)
        if (caption != null) Text(caption, style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
    }
}

/** One thing that can be done. */
@Composable
fun SheetAction(icon: ImageVector, text: String, onClick: () -> Unit, caption: String? = null, color: Color = Ink.Text) {
    Row(
        Modifier.fillMaxWidth().touchable(RoundedCornerShape(18.dp), onClick = onClick).padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (color == Ink.Text) Ink.Gold else color)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(text, color = color, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (caption != null) Text(caption, color = Ink.Faint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Asks once more before something is gone for good. */
@Composable
fun ForgetSheet(what: String, consequences: String, onDismiss: () -> Unit, action: String = "Διαγραφή", onForget: () -> Unit) {
    InkSheet(onDismiss) { close ->
        Inscription("ΛΗΘΗ", 20.dp, color = Ink.Coral, description = "Λήθη")
        Text(what, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
        Text(consequences, style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InkButton("Άκυρο", { close {} }, Modifier.weight(1f), style = ButtonStyle.Quiet)
            InkButton(action, { close(onForget) }, Modifier.weight(1f), icon = Glyphs.Trash, style = ButtonStyle.Danger)
        }
    }
}
