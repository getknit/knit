package app.getknit.knit.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.getknit.knit.R
import app.getknit.knit.TextLimits
import app.getknit.knit.clampToUtf16
import app.getknit.knit.identity.NameKey
import app.getknit.knit.normalizeSingleLine
import app.getknit.knit.ui.components.CharCounter
import app.getknit.knit.ui.components.noAutofillMenu
import app.getknit.knit.ui.preview.KnitPreview

/**
 * Sets, changes or removes the user's nickname for a person (ADR 2026-12.ak69). [current] prefills the field; [ownName] is
 * the person's own label, named in the explanation (only this phone sees the nickname) and as the placeholder. Save with
 * the field emptied clears it, as Remove does; Remove is offered only while a nickname is set. The keyboard's Done key
 * saves as Save does: on a small phone at a large font the keyboard covers the dialog's buttons. With nothing to save it
 * only closes the keyboard, which uncovers them. The field's text is held here, never bound to the database
 * (`rules/coding.md`).
 */
@Composable
internal fun NicknameDialog(
    current: String?,
    ownName: String,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    // A TextFieldValue so the prefilled nickname opens with the cursor after it, not before it.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(current.orEmpty(), TextRange(current.orEmpty().length)))
    }
    val text = field.text
    val focus = remember { FocusRequester() }
    val cleared = NameKey.isBlankName(text)
    // Nothing to save: the same nickname, or an empty field with none set.
    val unchanged = normalizeSingleLine(text) == current.orEmpty() || (cleared && current == null)
    val save = { if (cleared) onRemove() else onSave(text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profile_details_nickname_title)) },
        text = {
            // Asked in the dialog's own composition, once the field is in it: asked outside, it came before the field
            // and the dialog opened without the keyboard.
            LaunchedEffect(Unit) { focus.requestFocus() }
            // Scrolls: with the keyboard up on a small phone at a large font, the slot is shorter than its content,
            // and the field the user is typing in must stay reachable (a focused field scrolls itself into view).
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.profile_details_nickname_body, ownName))
                OutlinedTextField(
                    value = field,
                    onValueChange = { edited ->
                        val clamped = edited.text.clampToUtf16(TextLimits.DISPLAY_NAME)
                        field =
                            if (clamped == edited.text) {
                                edited
                            } else {
                                edited.copy(text = clamped, selection = TextRange(clamped.length))
                            }
                    },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .noAutofillMenu()
                            .focusRequester(focus)
                            .testTag("profile_details_nickname_field"),
                    label = { Text(stringResource(R.string.profile_details_nickname_label)) },
                    placeholder = { Text(ownName, maxLines = 1) },
                    keyboardOptions =
                        KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions =
                        KeyboardActions(onDone = { if (unchanged) defaultKeyboardAction(ImeAction.Done) else save() }),
                    supportingText = { CharCounter(text.length, TextLimits.DISPLAY_NAME) },
                )
                if (current != null) {
                    TextButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag("profile_details_nickname_remove"),
                    ) {
                        Text(
                            text = stringResource(R.string.profile_details_nickname_remove),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = save,
                enabled = !unchanged,
                modifier = Modifier.testTag("profile_details_nickname_save"),
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Preview(showBackground = true)
@Composable
fun NicknameDialogPreview() =
    KnitPreview {
        NicknameDialog(current = null, ownName = "Alice", onSave = {}, onRemove = {}, onDismiss = {})
    }

@Preview(showBackground = true)
@Composable
fun NicknameDialogSetPreview() =
    KnitPreview {
        NicknameDialog(current = "Mom", ownName = "Alice (JoyfulFerret)", onSave = {}, onRemove = {}, onDismiss = {})
    }
