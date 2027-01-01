package com.ermao.library.features.reader.presentation

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.ermao.library.R
import com.ermao.library.ui.components.WarmPageActionButton
import com.ermao.library.ui.components.WarmPageActionRow
import com.ermao.library.ui.components.WarmPageActionSheet

@Composable
internal fun ReaderActionSheet(
    title: String,
    dismiss: () -> Unit,
    closeLabel: Int = R.string.reader_device_close,
    closeTag: String = "reader-action-close",
    canHide: () -> Boolean = { true },
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    WarmPageActionSheet(
        title = title, onDismiss = dismiss,
        closeLabel = stringResource(closeLabel), closeTag = closeTag,
        canHide = canHide, showSystemBars = false, actions = actions, content = content,
    )
}

@Composable
internal fun ReaderActionRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    WarmPageActionRow(modifier, content)
}

@Composable
internal fun RowScope.ReaderActionButton(
    label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true,
    destructive: Boolean = false, onClick: () -> Unit,
) {
    WarmPageActionButton(label, icon, modifier, enabled, destructive, onClick)
}

@Composable
internal fun ReaderConfirm(
    message: String, confirmLabel: Int, dismiss: () -> Unit, confirm: () -> Unit,
) {
    ReaderActionSheet(message, dismiss) {
        ReaderActionRow {
            ReaderActionButton(stringResource(R.string.reader_notes_cancel), Icons.Default.Close, onClick = dismiss)
            ReaderActionButton(stringResource(confirmLabel), Icons.Default.Check, destructive = true, onClick = confirm)
        }
    }
}
