package app.sabbaq.ui.admin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs

/** How far the bar is swiped sideways before it goes. */
private const val SWIPE_DP = 96

/**
 * The result of an administration action where the administrator looks (owner, 2026-11-16): a bar floating at the top
 * of the panel, whatever is scrolled. Shown inside its card, a result above or under a long page sat off the screen and
 * was missed. A success or a line of information goes after [SHOW_MS]; an error stays until tapped or replaced.
 */
internal object AdminToast {
    const val SHOW_MS = 5_000L

    var current by mutableStateOf<AdminNotice?>(null)
        private set
    /** Bumped by every new notice, so two equal texts in a row each show and each get their own time. */
    var shownCount by mutableIntStateOf(0)
        private set
    /** The notices shown lately, by identity: a card composing its old notice again (two cards on screen) never shows it
     * again (audit 18 M4: only the last one was remembered). */
    private val shown = ArrayDeque<AdminNotice>()

    /** Shows [notice] once: the same notice composed again (its card scrolled back into view) is not shown twice. */
    fun show(notice: AdminNotice) {
        if (shown.any { it === notice }) return
        shown.addLast(notice)
        while (shown.size > 32) shown.removeFirst()
        current = notice
        shownCount++
    }

    fun dismiss() { current = null }

    /** How long [notice] stays on screen; null until the administrator taps it (an error must be read). */
    fun lifetimeMs(notice: AdminNotice): Long? = if (notice.tone == SabbaqTone.Error || notice.action != null) null else SHOW_MS

    /** Leaving the panel forgets what was shown. */
    fun reset() { current = null; shown.clear() }
}

/** Hands a section's result to the floating bar instead of drawing it inside the card. */
@Composable
internal fun AdminNoticeLine(notice: AdminNotice?) {
    if (notice != null) SideEffect { AdminToast.show(notice) }
}

/** The floating bar itself, drawn once over the whole panel. */
@Composable
internal fun AdminToastHost(modifier: Modifier = Modifier) {
    val notice = AdminToast.current
    val count = AdminToast.shownCount
    LaunchedEffect(count) {
        val shown = AdminToast.current ?: return@LaunchedEffect
        val life = AdminToast.lifetimeMs(shown) ?: return@LaunchedEffect
        delay(life)
        if (AdminToast.shownCount == count) AdminToast.dismiss()
    }
    AnimatedVisibility(visible = notice != null, modifier = modifier,
        enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
        val shown = notice ?: return@AnimatedVisibility
        // Swiped sideways past [SWIPE_DP] it goes, as a tap does (Gemini 279 #184); a shorter swipe springs back.
        var dragged by remember(shown) { mutableFloatStateOf(0f) }
        val limit = with(LocalDensity.current) { SWIPE_DP.dp.toPx() }
        Column(Modifier
            .widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
            .graphicsLayer { translationX = dragged; alpha = 1f - (abs(dragged) / (limit * 2)).coerceIn(0f, 0.6f) }
            .draggable(rememberDraggableState { dragged += it }, Orientation.Horizontal,
                onDragStopped = { if (abs(dragged) > limit) AdminToast.dismiss() else dragged = 0f })
            .shadow(8.dp, MaterialTheme.shapes.medium)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surface)
            .clickable { AdminToast.dismiss() }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("admin-toast")) {
            SabbaqMessage(shown.text, tone = shown.tone)
            shown.action?.let { action ->
                TextButton(onClick = { AdminToast.dismiss(); action.run() },
                    modifier = Modifier.align(Alignment.End).testTag("admin-toast-action")) { Text(action.label) }
            }
        }
    }
}
