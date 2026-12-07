package com.rajdeep.unidoc.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf

/** Lets a tab screen hide the floating navigation bar (e.g. while its own selection bar takes that slot). */
val LocalBottomBarHidden = staticCompositionLocalOf<MutableState<Boolean>> { mutableStateOf(false) }

/** Hides the app's floating navigation bar while [hidden] is true and this composable is on screen. */
@Composable
fun HideBottomBar(hidden: Boolean) {
    val state = LocalBottomBarHidden.current
    DisposableEffect(hidden, state) {
        state.value = hidden
        onDispose { if (hidden) state.value = false }
    }
}
