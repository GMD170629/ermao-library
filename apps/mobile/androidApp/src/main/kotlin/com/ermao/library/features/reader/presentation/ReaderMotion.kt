package com.ermao.library.features.reader.presentation

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import com.ermao.library.features.reader.application.readerAnimationsEnabled
import com.ermao.library.shared.modules.reader.ReaderPreferences

internal data class ReaderControlMotionSpec(
    val enterDurationMillis: Int,
    val exitDurationMillis: Int,
)

internal fun readerControlMotionSpec(systemAnimationsEnabled: Boolean): ReaderControlMotionSpec =
    if (systemAnimationsEnabled) {
        ReaderControlMotionSpec(
            enterDurationMillis = 180,
            exitDurationMillis = 150,
        )
    } else {
        ReaderControlMotionSpec(
            enterDurationMillis = 0,
            exitDurationMillis = 0,
        )
    }

@Composable
internal fun ReaderControlsVisibility(
    visible: Boolean,
    preferences: ReaderPreferences,
    content: @Composable () -> Unit,
) {
    val motion = readerControlMotionSpec(preferences.readerAnimationsEnabled(ValueAnimator.areAnimatorsEnabled()))
    val enter = if (motion.enterDurationMillis == 0) {
        EnterTransition.None
    } else {
        fadeIn(
            animationSpec = tween(motion.enterDurationMillis, easing = LinearOutSlowInEasing),
        )
    }
    val exit = if (motion.exitDurationMillis == 0) {
        ExitTransition.None
    } else {
        fadeOut(
            animationSpec = tween(motion.exitDurationMillis, easing = FastOutLinearInEasing),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = enter,
        exit = exit,
        content = { content() },
    )
}
