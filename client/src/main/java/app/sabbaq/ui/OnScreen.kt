package app.sabbaq.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope

/**
 * [block] while Sabbaq is on screen, started again each time it comes back: the page's polling stops in the background,
 * where the driver spends the day in the ride app (audit A5-11: these loops ran there for nothing).
 */
@Composable
internal fun WhileOnScreen(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, *keys) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED, block) }
}
