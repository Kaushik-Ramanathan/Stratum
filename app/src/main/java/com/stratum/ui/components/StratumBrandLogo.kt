package com.stratum.ui.components

import androidx.compose.material3.Icon
import com.stratum.ui.theme.Action
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.stratum.R

@Composable
fun StratumBrandLogo() {
    Icon(painterResource(R.drawable.ic_stratum_logo), null, Modifier.padding(end = 10.dp).size(26.dp), tint = Action)
}
