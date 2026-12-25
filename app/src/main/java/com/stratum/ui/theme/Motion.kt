package com.stratum.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

// Compose's animation clock respects the system animator duration scale.
object Motion {
    const val Quick = 135
    const val Shift = 230
}

@Composable
fun Modifier.pressScale(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed) .97f else 1f,
        tween(if (pressed) 80 else Motion.Quick), label = "Press feedback"
    )
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

@Composable
fun ExpandArrow(expanded: Boolean, modifier: Modifier = Modifier) {
    val turn = animateFloatAsState(if (expanded) 180f else 0f,
        tween(Motion.Shift), label = "Disclosure arrow")
    Icon(Icons.Outlined.ExpandMore, if (expanded) "Collapse" else "Expand",
        modifier.size(22.dp).graphicsLayer { rotationZ = turn.value }, tint = Steel)
}

@Composable
fun Reveal(
    expanded: Boolean,
    onRevealed: suspend () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val visibility = remember { MutableTransitionState(expanded) }
    visibility.targetState = expanded
    val afterOpen by rememberUpdatedState(onRevealed)
    LaunchedEffect(expanded) {
        if (expanded && !visibility.currentState) {
            // Wait for the real animation and measure pass, including slow and reduced-motion devices.
            snapshotFlow { visibility.isIdle && visibility.currentState }.first { it }
            withFrameNanos { }
            afterOpen()
        }
    }
    AnimatedVisibility(
        visibleState = visibility,
        enter = expandVertically(tween(Motion.Shift, easing = FastOutSlowInEasing), Alignment.Top) +
            fadeIn(tween(Motion.Quick)),
        exit = shrinkVertically(tween(Motion.Shift), Alignment.Top) + fadeOut(tween(Motion.Quick))
    ) {
        Column(content = content)
    }
}

// Retapping an active tab scrolls its current view without recreating the destination.
val LocalTabReselection = staticCompositionLocalOf { MutableSharedFlow<String>(extraBufferCapacity = 1) }

@Composable
fun OnTabReselected(route: String, scroll: suspend () -> Unit) {
    val events = LocalTabReselection.current
    val current by rememberUpdatedState(scroll)
    LaunchedEffect(events, route) {
        events.collectLatest { if (it == route) current() }
    }
}

// Keep native drag, nested scrolling and deceleration. Cap only unusually fast flicks so
// that short lists and form controls don't fly past the viewport on a high-density phone.
@Composable
fun smoothFling(): FlingBehavior {
    val platform = ScrollableDefaults.flingBehavior()
    val limit = with(LocalDensity.current) { 5800.dp.toPx() }
    return remember(platform, limit) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float =
                with(platform) { performFling(initialVelocity.coerceIn(-limit, limit)) }
        }
    }
}

@Composable
fun Modifier.smoothScroll(state: ScrollState = rememberScrollState()) =
    verticalScroll(state, flingBehavior = smoothFling())

// Settle the leading edge of an incoming row as it moves into view. Only the layer
// reads the scroll position, so scrolling never recomposes message or inspection data.
fun Modifier.scrollEntry(state: LazyListState, key: Any) = graphicsLayer {
    val layout = state.layoutInfo
    val entry = layout.visibleItemsInfo.firstOrNull { it.key == key }
    val visible = if (entry == null) 1f else {
        val distance = minOf(layout.viewportEndOffset - entry.offset,
            entry.offset + entry.size - layout.viewportStartOffset)
        (distance / minOf(entry.size.toFloat(), 48.dp.toPx()).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }
    val rest = (1f - visible) * (1f - visible)
    alpha = 1f - rest * .54f
    translationY = if ((entry?.offset ?: 0) < 0) -rest * 7.dp.toPx() else rest * 7.dp.toPx()
}

// Reveal the newly opened actions without jumping if the user has already scrolled.
suspend fun LazyListState.revealActions(key: Any) {
    if (isScrollInProgress) return
    val layout = layoutInfo
    val row = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    val clipped = row.offset + row.size - layout.viewportEndOffset
    if (clipped > 0 && row.offset > 0) {
        animateScrollBy(minOf(clipped, row.offset).toFloat(), tween(290))
    }
}
