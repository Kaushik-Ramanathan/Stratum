package com.stratum.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.stratum.R

/**
 * Stratum Official Brand Logo — Minimalist Geometric Hexagon.
 * Exact visual match of official brand hexagon mark.
 */
@Composable
fun StratumBrandLogo(
    modifier: Modifier = Modifier.size(32.dp),
    contentDescription: String = "Stratum Brand Logo"
) {
    Image(
        painter = painterResource(id = R.drawable.ic_stratum_logo),
        contentDescription = contentDescription,
        modifier = modifier
    )
}
