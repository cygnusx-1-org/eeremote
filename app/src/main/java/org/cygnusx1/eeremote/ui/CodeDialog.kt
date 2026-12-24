package org.cygnusx1.eeremote.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.protocol.Pairing
import org.cygnusx1.eeremote.protocol.Pairing.Companion.isHexDigit
import org.cygnusx1.eeremote.remote.Link

@Composable
fun CodeDialog(link: Link.NeedsCode, onCode: (String) -> Unit, onCancel: () -> Unit) {
    val typed = rememberTextFieldState()
    val code = typed.text.toString()
    // The TV shows another code after a wrong one
    LaunchedEffect(link.wrongCode, link.checking) { if (link.wrongCode && !link.checking) typed.clearText() }
    val focus = remember { FocusRequester() }
    val complete = code.length == Pairing.CODE_LENGTH && !link.checking

    AlertDialog(
        onDismissRequest = onCancel,
        // A tap next to it would take the code from the TV
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.code_title)) },
        text = {
            Column {
                val label = stringResource(R.string.code_field)
                BasicTextField(
                    typed, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label },
                    readOnly = link.checking,
                    inputTransformation = {
                        val cleaned = asCharSequence().filter { it.isHexDigit() }.toString().uppercase().take(Pairing.CODE_LENGTH)
                        if (!asCharSequence().contentEquals(cleaned)) replace(0, length, cleaned)
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = { if (complete) onCode(code) }, lineLimits = TextFieldLineLimits.SingleLine,
                    decorator = { inner ->
                        // The boxes show the text, and the field itself only takes it
                        Box(Modifier.alpha(0f)) { inner() }
                        CodeBoxes(code, wrong = link.wrongCode && code.isEmpty())
                    },
                )
                LaunchedEffect(Unit) { focus.requestFocus() }
                Spacer(Modifier.height(12.dp))
                // Its place is kept, so the dialog doesn't change its size
                Text(
                    if (link.wrongCode) stringResource(R.string.code_wrong) else "", minLines = 1, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onCode(code) }, enabled = complete) { Text(stringResource(R.string.pair)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/** @param wrong also shown here, because on a turned phone the keyboard covers the text that says so */
@Composable
private fun CodeBoxes(code: String, wrong: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        repeat(Pairing.CODE_LENGTH) { index ->
            val color = if (wrong) colors.error else if (index == code.length) colors.primary else colors.outline
            Box(Modifier.weight(1f).height(56.dp).border(2.dp, color, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                Text(code.getOrNull(index)?.toString().orEmpty(), style = MaterialTheme.typography.headlineSmall)
            }
        }
    }
}
