package com.ermao.library.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.ui.theme.SharedLightColors
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.ui.theme.colorOf

private val toolbarInk = colorOf(GeneratedDesignTokens.AndroidAppColors.ToolbarIcon)

enum class WarmPageTopBarRole {
    Root,
    Detail,
}

data class WarmPageNavigationAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
)

data class WarmPageTopBarAction(
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WarmPageScaffold(
    role: WarmPageTopBarRole,
    title: String,
    modifier: Modifier = Modifier,
    navigation: WarmPageNavigationAction? = null,
    actions: List<WarmPageTopBarAction> = emptyList(),
    actionContent: @Composable RowScope.() -> Unit = {},
    topBarBottom: (@Composable () -> Unit)? = null,
    snackbarHost: @Composable () -> Unit = {},
    containerColor: Color? = null,
    topBarContainerColor: Color? = null,
    titleMark: (@Composable () -> Unit)? = null,
    titleSummary: String? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val theme = WarmPageThemeValues
    val resolvedContainerColor = containerColor ?: theme.colors.canvas
    val resolvedTopBarContainerColor = topBarContainerColor ?: theme.colors.canvas
    Scaffold(
        modifier = modifier,
        containerColor = resolvedContainerColor,
        contentColor = theme.colors.textPrimary,
        topBar = {
            val titleContent: @Composable () -> Unit = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(theme.spacing.one),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    titleMark?.invoke()
                    Text(
                        text = title,
                        style = if (role == WarmPageTopBarRole.Root) theme.typography.title else theme.typography.sectionTitle,
                        color = theme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("warm-page-title"),
                    )
                    titleSummary?.let { summary ->
                        Text(
                            text = summary,
                            style = theme.typography.label,
                            color = theme.colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val navigationContent: @Composable () -> Unit = {
                navigation?.let { action ->
                    WarmPageToolbarIcon(
                        action.icon,
                        action.label,
                        action.onClick,
                        Modifier.testTag("warm-page-navigation"),
                    )
                }
            }
            val actionsContent: @Composable RowScope.() -> Unit = {
                WarmPageTopBarActions(actions)
                actionContent()
            }
            val topBarModifier = Modifier.heightIn(
                min = if (role == WarmPageTopBarRole.Root) {
                    theme.components.topBar.rootHeight
                } else {
                    theme.components.topBar.detailHeight
                },
            )
            val topBarColors = TopAppBarDefaults.topAppBarColors(
                containerColor = resolvedTopBarContainerColor,
                scrolledContainerColor = theme.colors.surface,
                navigationIconContentColor = toolbarInk,
                titleContentColor = theme.colors.textPrimary,
                actionIconContentColor = toolbarInk,
            )
            Column(Modifier.fillMaxWidth()) {
                if (role == WarmPageTopBarRole.Detail) {
                    CenterAlignedTopAppBar(
                        title = titleContent,
                        modifier = topBarModifier,
                        navigationIcon = navigationContent,
                        actions = actionsContent,
                        colors = topBarColors,
                    )
                } else {
                    TopAppBar(
                        title = titleContent,
                        modifier = topBarModifier,
                        navigationIcon = navigationContent,
                        actions = actionsContent,
                        colors = topBarColors,
                    )
                }
                topBarBottom?.invoke()
            }
        },
        snackbarHost = snackbarHost,
        content = content,
    )
}

@Composable
private fun RowScope.WarmPageTopBarActions(actions: List<WarmPageTopBarAction>) {
    actions.forEach { action ->
        WarmPageToolbarIcon(action.icon, action.label, action.onClick, enabled = action.enabled)
    }
}

@Composable
private fun toolbarBackground(selected: Boolean, overImage: Boolean): Color = when {
    selected -> SharedLightColors.divider
    overImage || WarmPageThemeValues.colors.surfaceRaised.luminance() < 0.179f -> SharedLightColors.surfaceRaised
    else -> Color.Transparent
}

@Composable
internal fun WarmPageSearchIcon() {
    val theme = WarmPageThemeValues
    Icon(
        Icons.Outlined.Search, contentDescription = null,
        modifier = Modifier.size(theme.components.controls.toolbarIconSize)
            .background(toolbarBackground(selected = false, overImage = false), CircleShape),
        tint = toolbarInk,
    )
}

@Composable
internal fun WarmPageToolbarIcon(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    overImage: Boolean = false,
) {
    val theme = WarmPageThemeValues
    val background = toolbarBackground(selected, overImage)
    CompositionLocalProvider(LocalContentColor provides toolbarInk) {
        WarmPageInsetAction(
            onClick = onClick, enabled = enabled, shape = CircleShape,
            modifier = modifier.size(theme.components.controls.minimumTouchTarget),
            contentPadding = PaddingValues(theme.spacing.half),
        ) { feedback ->
            Box(feedback.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon, contentDescription = label,
                    modifier = Modifier.size(theme.components.controls.toolbarIconSize),
                    tint = if (enabled) toolbarInk else toolbarInk.copy(alpha = 0.38f),
                )
            }
        }
    }
}
