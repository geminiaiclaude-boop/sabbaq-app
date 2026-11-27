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
    fun lifetimeMs(notice: AdminNotice): Long? = if (notice.tone == SabbaqTone.Error) null else SHOW_MS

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
        SabbaqMessage(shown.text, tone = shown.tone, modifier = Modifier
            .widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
            .shadow(8.dp, androidx.compose.material3.MaterialTheme.shapes.medium)
            .clickable { AdminToast.dismiss() }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("admin-toast"))
    }
}
