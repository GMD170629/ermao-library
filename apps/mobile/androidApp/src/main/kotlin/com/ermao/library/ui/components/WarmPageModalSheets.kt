package com.ermao.library.ui.components

import android.view.ViewTreeObserver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ermao.library.ui.theme.WarmPageThemeValues
import kotlinx.coroutines.launch

private const val MinSheetHeightFraction = 0.40f
private const val SheetTopClearanceFraction = 0.10f

@Composable
internal fun WarmPageSheetHandle(modifier: Modifier = Modifier) {
    val theme = WarmPageThemeValues
    Box(
        modifier.padding(top = theme.spacing.one)
            .size(theme.spacing.four, theme.spacing.half)
            .background(theme.colors.textSecondary, RoundedCornerShape(theme.radii.pill)),
    )
}

/**
 * Native Material sheet with the Warm Page surface and an explicit system-bar
 * contract. Material sheets own a separate window, so applying system bars to
 * the Activity alone is not sufficient on every Android implementation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WarmPageModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    skipPartiallyExpanded: Boolean = false,
    onDismissCompleted: (() -> Unit)? = null,
    canDismiss: () -> Boolean = { true },
    showSystemBars: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val theme = WarmPageThemeValues
    val useDarkSystemBarIcons = useDarkSystemBarForeground(theme.colors.surface)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentOnDismissCompleted by rememberUpdatedState(onDismissCompleted)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = skipPartiallyExpanded,
        confirmValueChange = { it != SheetValue.Hidden || currentCanDismiss() },
    )
    val coroutineScope = rememberCoroutineScope()
    var dismissRequested by remember { mutableStateOf(false) }
    var dismissCompleted by remember { mutableStateOf(false) }
    val completeDismiss: () -> Unit = {
        if (!dismissCompleted) {
            dismissCompleted = true
            currentOnDismiss()
            currentOnDismissCompleted?.invoke()
        }
    }
    val requestDismiss: () -> Unit = {
        if (currentCanDismiss() && !dismissRequested && !dismissCompleted) {
            dismissRequested = true
            coroutineScope.launch {
                try {
                    sheetState.hide()
                    if (!sheetState.isVisible) completeDismiss()
                } finally {
                    dismissRequested = false
                }
            }
        }
    }
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    // Material anchors the sheet to the bottom of its constraints. Reserve space above
    // those constraints so the height cap never moves the bottom edge up the screen.
    val topClearance = WindowInsets(top = windowHeight * SheetTopClearanceFraction)
        .union(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
    ModalBottomSheet(
        // Material has already finished its hide animation before this callback.
        // Starting another hide here races with a second back/scrim dismissal.
        onDismissRequest = { if (currentCanDismiss()) completeDismiss() },
        modifier = Modifier.windowInsetsPadding(topClearance)
            .heightIn(min = windowHeight * MinSheetHeightFraction)
            .then(modifier),
        sheetState = sheetState,
        dragHandle = { WarmPageSheetHandle() },
        containerColor = theme.colors.surface,
        contentColor = theme.colors.textPrimary,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = useDarkSystemBarIcons,
            isAppearanceLightNavigationBars = useDarkSystemBarIcons,
        ),
    ) {
        CompositionLocalProvider(LocalWarmPageModalSheetDismiss provides requestDismiss) {
            if (showSystemBars) KeepModalSystemBarsVisible(useDarkSystemBarIcons)
            content()
        }
    }
}

/**
 * Dismissal owned by the Material sheet. Consumers that need to chain work
 * after the close animation can invoke this instead of updating their own
 * visibility state synchronously.
 */
internal val LocalWarmPageModalSheetDismiss = compositionLocalOf<(() -> Unit)?> { null }

internal fun useDarkSystemBarForeground(surface: Color): Boolean =
    surface.luminance() >= SYSTEM_BAR_LIGHT_SURFACE_LUMINANCE

@Composable
private fun KeepModalSystemBarsVisible(useDarkForeground: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, useDarkForeground) {
        val dialogWindow = (view as? DialogWindowProvider)?.window
            ?: return@DisposableEffect onDispose {}
        val insetsController = WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView)
        val applySystemBars = {
            insetsController.isAppearanceLightStatusBars = useDarkForeground
            insetsController.isAppearanceLightNavigationBars = useDarkForeground
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        }
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) applySystemBars()
        }
        val observer = view.viewTreeObserver
        observer.addOnWindowFocusChangeListener(focusListener)
        view.post { applySystemBars() }
        onDispose {
            if (observer.isAlive) {
                observer.removeOnWindowFocusChangeListener(focusListener)
            }
        }
    }
}

private const val SYSTEM_BAR_LIGHT_SURFACE_LUMINANCE = 0.5f
