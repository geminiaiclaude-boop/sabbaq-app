package app.sabbaq.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sabbaq.ui.theme.LocalSabbaqBrand

/** Idle bar text and icons on navy: white at 72% (the design lab's `--color-nav-idle`). */
internal val SabbaqNavIdle = Color.White.copy(alpha = 0.72f)

/** The top bar's shape: navy with its lower corners rounded. */
internal val SabbaqTopBarShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)

/** The menu button of the top bar: a small square with a faint white rim. */
@Composable
internal fun SabbaqMenuButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    val rim = RoundedCornerShape(8.dp)
    IconButton(onClick = onClick, modifier = Modifier.padding(start = 8.dp, end = 4.dp).size(48.dp)
        .border(1.dp, Color.White.copy(alpha = 0.25f), rim)) {
        Icon(icon, contentDescription = contentDescription)
    }
}

/**
 * The bottom bar of the design lab (owner, 2026-11-10): navy with rounded upper corners; idle
 * items in soft white, the current page lifted on a white pill with navy ink. The navy runs on
 * under the system navigation bar so no strip of page shows below it.
 */
@Composable
internal fun <T> SabbaqBottomBar(
    items: List<T>,
    isSelected: (T) -> Boolean,
    label: @Composable (T) -> String,
    icon: @Composable (item: T, selected: Boolean) -> Unit,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val brand = LocalSabbaqBrand.current
    val navInset = WindowInsets.navigationBars.getBottom(LocalDensity.current).toFloat()
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    Box(
        modifier
            .fillMaxWidth()
            .drawBehind {
                if (navInset > 0f) drawRect(brand.heroStart, topLeft = Offset(0f, size.height / 2f), size = Size(size.width, size.height / 2f + navInset))
            },
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().shadow(16.dp, shape, ambientColor = brand.heroStart.copy(alpha = 0.3f), spotColor = brand.heroStart.copy(alpha = 0.4f)),
            shape = shape,
            color = brand.heroStart,
            contentColor = SabbaqNavIdle,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp).selectableGroup().testTag("bottom-bar"),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { item ->
                    val selected = isSelected(item)
                    SabbaqBarItem(selected = selected, label = label(item), onClick = { onSelect(item) }, modifier = Modifier.weight(1f)) {
                        icon(item, selected)
                    }
                }
            }
        }
    }
}

/** One bar item; also used by the side rail on wide screens. */
@Composable
internal fun SabbaqBarItem(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    val brand = LocalSabbaqBrand.current
    val pill = MaterialTheme.shapes.medium
    Box(modifier.padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier
                .graphicsLayer { translationY = if (selected) -2.dp.toPx() else 0f }
                .then(if (selected) Modifier.shadow(8.dp, pill, spotColor = Color.Black.copy(alpha = 0.3f)) else Modifier)
                .selectable(selected = selected, role = Role.Tab, onClick = onClick),
            shape = pill,
            color = if (selected) Color.White else Color.Transparent,
            contentColor = if (selected) brand.heroStart else SabbaqNavIdle,
        ) {
            Column(
                Modifier.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalContentColor provides if (selected) brand.heroStart else SabbaqNavIdle) { icon() }
                }
                Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Bold,
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
