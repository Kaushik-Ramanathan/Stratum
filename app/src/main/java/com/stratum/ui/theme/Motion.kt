package com.stratum.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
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
fun Reveal(expanded: Boolean, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(tween(Motion.Shift, easing = FastOutSlowInEasing), Alignment.Top) +
            fadeIn(tween(Motion.Quick)),
        exit = shrinkVertically(tween(Motion.Shift), Alignment.Top) + fadeOut(tween(Motion.Quick))
    ) {
        Column(content = content)
    }
}
