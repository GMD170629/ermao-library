package com.ermao.library.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.ermao.library.ui.theme.WarmPageThemeValues

/** One visual owner for search and form fields; callers retain their own input behavior. */
internal object WarmPageTextFieldDefaults {
    val shape: RoundedCornerShape
        @Composable get() = RoundedCornerShape(WarmPageThemeValues.radii.control)

    @Composable
    fun colors(search: Boolean = false) = with(WarmPageThemeValues.colors) {
        OutlinedTextFieldDefaults.colors(
            focusedTextColor = textPrimary,
            unfocusedTextColor = textPrimary,
            disabledTextColor = textTertiary,
            focusedContainerColor = surface,
            unfocusedContainerColor = if (search) navigation else surface,
            disabledContainerColor = surface,
            cursorColor = actionAccent,
            focusedBorderColor = actionAccent,
            unfocusedBorderColor = if (search) navigation else divider,
            disabledBorderColor = divider,
            focusedLabelColor = actionAccent,
            unfocusedLabelColor = textSecondary,
            disabledLabelColor = textTertiary,
            focusedLeadingIconColor = textSecondary,
            unfocusedLeadingIconColor = textSecondary,
            disabledLeadingIconColor = textTertiary,
            focusedTrailingIconColor = textSecondary,
            unfocusedTrailingIconColor = textSecondary,
            disabledTrailingIconColor = textTertiary,
            focusedPlaceholderColor = textSecondary,
            unfocusedPlaceholderColor = textSecondary,
            disabledPlaceholderColor = textTertiary,
        )
    }
}

@Composable
fun WarmPageSearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onClear: () -> Unit,
    clearLabel: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val theme = WarmPageThemeValues
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val inputMode = LocalInputModeManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        textStyle = theme.typography.body,
        placeholder = {
            Text(
                text = placeholder,
                style = theme.typography.callout,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                modifier = Modifier.size(theme.components.controls.iconSize),
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(onClick = onClear, enabled = enabled) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = clearLabel,
                        modifier = Modifier.size(theme.components.controls.iconSize),
                    )
                }
            }
        } else {
            null
        },
        shape = RoundedCornerShape(theme.radii.pill),
        colors = WarmPageTextFieldDefaults.colors(search = true),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            keyboard?.hide()
            // In keyboard mode clearFocus alone can immediately refocus the first field.
            if (inputMode.inputMode != InputMode.Keyboard || !focus.moveFocus(FocusDirection.Down)) {
                focus.clearFocus()
            }
        }),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = theme.components.controls.searchMinimumHeight),
    )
}
