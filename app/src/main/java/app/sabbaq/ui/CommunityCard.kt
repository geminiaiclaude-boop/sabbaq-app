package app.sabbaq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.fleet.SocialLink
import app.sabbaq.fleet.SocialLinks

/** Each platform's colour and a neutral icon (no brand marks are drawn). */
internal object SocialStyle {
    fun color(kind: String): Color = when (kind) {
        "whatsapp_quick", "whatsapp_group", "whatsapp_channel" -> Color(0xFF25D366)
        "facebook" -> Color(0xFF1877F2)
        "tiktok" -> Color(0xFF111111)
        "instagram" -> Color(0xFFE1306C)
        "snapchat" -> Color(0xFFF7C600)
        "x" -> Color(0xFF14171A)
        "youtube" -> Color(0xFFFF0000)
        "telegram" -> Color(0xFF229ED9)
        else -> Color(0xFF607D8B)
    }

    fun icon(kind: String): ImageVector = when (kind) {
        "whatsapp_quick" -> Icons.Outlined.Forum
        "whatsapp_group" -> Icons.Outlined.Groups
        "whatsapp_channel" -> Icons.Outlined.Campaign
        "facebook" -> Icons.Outlined.ThumbUp
        "tiktok" -> Icons.Outlined.MusicNote
        "instagram" -> Icons.Outlined.PhotoCamera
        "youtube" -> Icons.Outlined.SmartDisplay
        "telegram" -> Icons.Outlined.Send
        "x" -> Icons.Outlined.Forum
        else -> Icons.Outlined.Public
    }
}

/**
 * «مجتمع سبّاق»: Sabbaq's accounts the administration switched on (0032), one row each, opening in
 * its own app. Nothing is drawn while there are none.
 */
@Composable
internal fun CommunityCard(modifier: Modifier = Modifier) {
    val links by SocialLinks.links.collectAsState()
    if (links.isEmpty()) return
    val ar = LocaleManager.isArabic()
    SabbaqCard(
        title = if (ar) "مجتمع سبّاق" else "Sabbaq community",
        subtitle = if (ar) "انضم إلى سائقي سبّاق وتابع الجديد والنصائح." else "Join Sabbaq drivers and follow the news and tips.",
        icon = Icons.Outlined.Groups,
        modifier = modifier.testTag("community-card"),
    ) {
        links.forEachIndexed { i, link ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SocialRow(link)
        }
    }
}

@Composable
private fun SocialRow(link: SocialLink) {
    val context = LocalContext.current
    val color = SocialStyle.color(link.kind)
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClickLabel = SocialLinks.label(link.kind)) { SocialLinks.open(context, link) }
            .heightIn(min = 56.dp).padding(vertical = 6.dp).testTag("social-${link.kind}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
            Icon(SocialStyle.icon(link.kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(SocialLinks.label(link.kind), style = MaterialTheme.typography.titleSmall)
            Text(SocialLinks.purpose(link.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** On the support page: the drivers' WhatsApp group, the quickest place to ask others, when it is set. */
@Composable
internal fun SupportGroupShortcut(modifier: Modifier = Modifier) {
    val links by SocialLinks.links.collectAsState()
    val group = links.firstOrNull { it.kind == "whatsapp_group" } ?: return
    val context = LocalContext.current
    val ar = LocaleManager.isArabic()
    Surface(
        shape = RoundedCornerShape(14.dp), color = SocialStyle.color(group.kind).copy(alpha = 0.12f),
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button) { SocialLinks.open(context, group) }.testTag("support-whatsapp-group"),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Groups, contentDescription = null, tint = SocialStyle.color(group.kind))
            Text(if (ar) "اسأل سائقي سبّاق في مجموعة واتساب" else "Ask Sabbaq drivers in the WhatsApp group",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

/** Above the bottom bar on every driver page (0069): Sabbaq's WhatsApp community in one tap; hidden until the administration sets it. */
@Composable
internal fun WhatsAppQuickButton(modifier: Modifier = Modifier) {
    val link by SocialLinks.quick.collectAsState()
    val target = link ?: return
    val context = LocalContext.current
    val ar = LocaleManager.isArabic()
    Surface(
        shape = CircleShape, color = SocialStyle.color(target.kind), shadowElevation = 6.dp,
        modifier = modifier.size(56.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = if (ar) "مجتمع سبّاق على واتساب" else "Sabbaq on WhatsApp") { SocialLinks.open(context, target) }
            .testTag("whatsapp-quick"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(SocialStyle.icon(target.kind), contentDescription = if (ar) "مجتمع سبّاق على واتساب" else "Sabbaq on WhatsApp",
                tint = Color.White, modifier = Modifier.size(28.dp))
        }
    }
}
