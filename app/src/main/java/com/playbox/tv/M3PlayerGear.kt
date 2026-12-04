package com.playbox.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// ---------- ZEPH Player gear building blocks (M3 redesign) ----------
// The gear sheets (PlayerGear.kt, VlcGear.kt) keep all their settings
// logic — only the look changes. These blocks mirror the old
// GlassButton / GearSection signatures, so the restyle is a rename:
// GlassButton -> M3GearButton, GearSection -> M3GearSection.
// onClick is LAST here, so trailing-lambda syntax works (unlike the
// Zeph buttons, where onClick comes before modifier/icon).

/** An M3 gear button — same signature as the old GlassButton. */
@Composable
internal fun M3GearButton(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .zephFocus(interaction)
            .clip(RoundedCornerShape(28.dp))
            .background(
                when {
                    primary || active -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                },
                RoundedCornerShape(28.dp)
            )
            .border(
                1.dp,
                if (primary || active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(28.dp)
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 14.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = if (primary || active) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

/** An M3 gear section — title + content, M3 typography. */
@Composable
internal fun M3GearSection(title: String, content: @Composable () -> Unit) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        content()
    }
}

// ---------- 2.1.2: the settings panel is a single vertical list ----------
// The old gear sheets were a row of tabs over pill buttons — hard to
// drive with a remote and not Material 3 (the pills are a custom
// shape, not an M3 component). The 2.1.2 panel is one vertical list
// of proper M3 ListItem rows: headline + supporting text + a chevron
// for rows that open a sub-list. D-pad Up/Down moves through the
// list, OK opens a row, Back steps back out. This row is shared by
// both engines' gear sheets (PlayerGear.kt, VlcGear.kt).
/** One row in the 2.1.2 settings list — a proper M3 ListItem. */
@Composable
internal fun M3SettingsRow(
    headline: String,
    supporting: String,
    modifier: Modifier = Modifier,
    showChevron: Boolean = true,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    ListItem(
        headlineContent = {
            Text(
                headline,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        },
        supportingContent = if (supporting.isNotBlank()) {
            {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        } else null,
        trailingContent = if (showChevron) {
            {
                Text(
                    "›",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else null,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .zephFocus(interaction, focusScale = 1f, cornerRadius = 16.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    )
}
