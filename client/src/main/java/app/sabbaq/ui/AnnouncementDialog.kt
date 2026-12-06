package app.sabbaq.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.sabbaq.R
import app.sabbaq.notifications.Announcement
import app.sabbaq.notifications.Announcements

/** The icon an announcement names (Announcements.ICONS). */
fun announcementIcon(name: String): ImageVector = when (name) {
    "celebration" -> Icons.Outlined.Celebration
    "gift" -> Icons.Outlined.CardGiftcard
    "star" -> Icons.Outlined.StarOutline
    "info" -> Icons.Outlined.Info
    "warning" -> Icons.Outlined.WarningAmber
    "update" -> Icons.Outlined.SystemUpdate
    "discount" -> Icons.Outlined.LocalOffer
    else -> Icons.Outlined.Campaign
}

/** The page an «app:» button opens, or null for a web link. */
internal fun announcementPage(url: String): DriverDestination? = when (url) {
    "app:account" -> DriverDestination.Account
    "app:support" -> DriverDestination.Support
    "app:referrals" -> DriverDestination.Referrals
    "app:zones" -> DriverDestination.Zones
    "app:settings" -> DriverDestination.Settings
    else -> null
}

/** Opens a web button in its app or the browser; false when it is not an allowed link or nothing opens it. */
fun openAnnouncementLink(context: Context, url: String): Boolean {
    if (announcementPage(url) != null || !Announcements.validUrl(url)) return false
    return runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    }.getOrDefault(false)
}

/** The announcement card itself; the popup and the administration's preview draw the same one. */
@Composable
fun AnnouncementCard(item: Announcement, onButton: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp, shadowElevation = 12.dp) {
        // The whole card scrolls, so «إغلاق» and every button stay reachable on a small screen however long the text is.
        // Its height is bounded by the screen: the administration draws the same card as a preview inside a scrolling list,
        // where an unbounded vertical scroll throws and closed the app (2026-12-05: «الإعلانات» and one driver's announcement).
        Column(Modifier.heightIn(max = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp)
            .verticalScroll(rememberScrollState()).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Icon(announcementIcon(item.icon), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(34.dp))
            }
            Text(item.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (item.body.isNotBlank()) LinkifiedText(item.body, MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center), Modifier.fillMaxWidth())
            item.buttons.forEachIndexed { i, b ->
                SabbaqButton(b.label, onClick = { onButton(b.url) }, style = if (i == 0) SabbaqButtonStyle.Primary else SabbaqButtonStyle.Secondary,
                    modifier = Modifier.testTag("announcement-button-$i"))
            }
            SabbaqButton(stringResource(R.string.sv_close), onClick = onClose, style = SabbaqButtonStyle.Text, modifier = Modifier.testTag("announcement-close"))
        }
    }
}

/** The popup in the middle of the app; a tap outside or Back closes it like «إغلاق». */
@Composable
internal fun AnnouncementDialog(item: Announcement, onButton: (String) -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AnnouncementCard(item, onButton, onClose, Modifier.padding(horizontal = 16.dp, vertical = 24.dp).testTag("announcement-popup"))
    }
}
