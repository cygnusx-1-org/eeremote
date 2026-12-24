package org.cygnusx1.eeremote.ui

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import org.cygnusx1.eeremote.R
import org.cygnusx1.eeremote.remote.TvField

/** What's typed here appears in the TV's field as it's typed. */
@Composable
fun TypingPane(field: TvField, onText: (String) -> Unit, onAction: () -> Unit, onClose: () -> Unit) {
    val text = remember(field.number) { TextFieldState(field.text) }
    val send by rememberUpdatedState(onText)
    // Without the first one, which is the TV's own text and may be an old one by now
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.drop(1).collect { send(it) } }
    LaunchedEffect(text, field.tvEdits) { if (text.text.toString() != field.text) text.setTextAndPlaceCursorAtEnd(field.text) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(text) {
        focus.requestFocus()
        keyboard?.show()
    }
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.headlineSmall.copy(color = colors.onBackground)
    val hint = field.hint.ifEmpty { stringResource(R.string.typing_hint) }

    val input = @Composable { modifier: Modifier ->
        val focusable = modifier.focusRequester(focus)
        val options = KeyboardOptions(autoCorrectEnabled = !field.isExact(), keyboardType = field.keyboardType(), imeAction = field.imeAction())
        val cursor = SolidColor(colors.primary)
        val decorator = TextFieldDecorator { inner ->
            Box {
                if (text.text.isEmpty()) Text(hint, style = style, color = colors.onSurfaceVariant)
                inner()
            }
        }
        if (field.isPassword()) {
            BasicSecureTextField(
                text, focusable, textStyle = style, cursorBrush = cursor, keyboardOptions = options, onKeyboardAction = { onAction() }, decorator = decorator,
            )
        } else {
            BasicTextField(
                text, focusable, textStyle = style, cursorBrush = cursor, keyboardOptions = options, decorator = decorator,
                onKeyboardAction = { default -> if (field.takesLines()) default() else onAction() },
                lineLimits = if (field.takesLines()) TextFieldLineLimits.Default else TextFieldLineLimits.SingleLine,
            )
        }
    }
    val close = @Composable { OutlinedButton(onClose) { Text(stringResource(R.string.back_to_remote)) } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            // The keyboard leaves about one line
            Row(Modifier.fillMaxSize().imePadding().padding(horizontal = 24.dp), Arrangement.spacedBy(16.dp)) {
                input(Modifier.weight(1f).fillMaxHeight())
                close()
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                input(Modifier.weight(1f).fillMaxWidth())
                close()
            }
        }
    }
}

private fun TvField.inputClass() = inputType and InputType.TYPE_MASK_CLASS

private fun TvField.variation() = inputType and InputType.TYPE_MASK_VARIATION

private fun TvField.takesLines() = inputClass() == InputType.TYPE_CLASS_TEXT && inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0

private fun TvField.isExact() = inputClass() == InputType.TYPE_CLASS_TEXT && inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0

private fun TvField.isPassword(): Boolean = when (inputClass()) {
    InputType.TYPE_CLASS_TEXT -> variation() in setOf(
        InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
    )
    InputType.TYPE_CLASS_NUMBER -> variation() == InputType.TYPE_NUMBER_VARIATION_PASSWORD
    else -> false
}

private fun TvField.keyboardType(): KeyboardType = when (inputClass()) {
    InputType.TYPE_CLASS_NUMBER -> when {
        isPassword() -> KeyboardType.NumberPassword
        inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0 -> KeyboardType.Decimal
        else -> KeyboardType.Number
    }
    InputType.TYPE_CLASS_PHONE -> KeyboardType.Phone
    InputType.TYPE_CLASS_TEXT -> when {
        isPassword() -> KeyboardType.Password
        variation() == InputType.TYPE_TEXT_VARIATION_URI -> KeyboardType.Uri
        variation() == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation() == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> KeyboardType.Email
        else -> KeyboardType.Text
    }
    else -> KeyboardType.Text
}

private fun TvField.imeAction(): ImeAction {
    if (takesLines() || imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return ImeAction.Default
    return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
        EditorInfo.IME_ACTION_GO -> ImeAction.Go
        EditorInfo.IME_ACTION_SEARCH -> ImeAction.Search
        EditorInfo.IME_ACTION_SEND -> ImeAction.Send
        EditorInfo.IME_ACTION_NEXT -> ImeAction.Next
        EditorInfo.IME_ACTION_PREVIOUS -> ImeAction.Previous
        else -> ImeAction.Done
    }
}
