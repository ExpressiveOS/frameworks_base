package com.android.systemui.axdynamicbar.ui.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.axdynamicbar.model.IslandEvent
import com.android.systemui.axdynamicbar.shared.*
import com.android.systemui.res.R

private val AppIconSize = 32.dp
private const val APPS_PER_ROW = 2

@Composable
internal fun AppHistoryExpanded(event: IslandEvent.AppSwitch, interactor: IslandActions) {
    if (event.recentApps.isEmpty()) return
    val tint = IslandTone.ACCENT.tint

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SpaceLg)) {
        // Plain header row rather than a tinted panel nested inside the frosted card.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpaceMd),
        ) {
            Box(
                modifier = Modifier.size(SizeIconBadge).clip(ShapeCompact)
                    .background(tint.copy(alpha = AlphaIconBg)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Apps, null, tint = tint, modifier = Modifier.size(16.dp))
            }
            Text(
                stringResource(R.string.ax_dynamic_bar_recent_apps),
                color = OnCardText,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.ax_dynamic_bar_count_running, event.recentApps.size),
                color = SubtleGray,
                style = MaterialTheme.typography.labelSmall,
            )
        }

        event.recentApps.chunked(APPS_PER_ROW).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SpaceSm),
            ) {
                row.forEach { app ->
                    AppGridItem(
                        app = app,
                        onClick = {
                            interactor.switchToApp(app.taskId)
                            interactor.collapseIsland()
                        },
                        onKill = { interactor.killApp(app.taskId) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(APPS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun AppGridItem(
    app: IslandEvent.RecentApp,
    onClick: () -> Unit,
    onKill: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(ShapeLg)
            .background(IslandTone.ACCENT.tint.copy(alpha = AlphaFaint), ShapeLg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = SizeButton)
                .clip(ShapeLg)
                .clickable(onClick = onClick)
                .padding(start = SpaceMd, top = SpaceXs, bottom = SpaceXs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpaceSm),
        ) {
            app.appIcon?.let { icon ->
                Image(
                    bitmap = icon.toScaledBitmap(AppIconSize),
                    contentDescription = app.appName,
                    modifier = Modifier.size(AppIconSize).clip(ShapeCompact),
                    contentScale = ContentScale.Crop,
                )
            }
                ?: Box(
                    modifier = Modifier.size(AppIconSize).clip(ShapeCompact).background(DarkCard),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Apps, null, tint = SubtleGray, modifier = Modifier.size(18.dp))
                }

            Text(
                app.appName,
                color = OnCardText,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        // Non-overlapping >=48dp accessible kill target separated from the app switch hit box.
        ActionIconButton(
            icon = Icons.Filled.Close,
            tint = OnDestructiveText,
            bg = DestructiveBg,
            contentDescription = stringResource(R.string.ax_dynamic_bar_kill_app),
            size = 28.dp,
            onClick = onKill,
        )
    }
}

@Composable
internal fun RowScope.CompactAppSwitchRow(event: IslandEvent.AppSwitch) {
    val lastApp = event.recentApps.firstOrNull() ?: return
    lastApp.appIcon?.let { icon ->
        Image(
            bitmap = icon.toScaledBitmap(SizeCompactIcon),
            null,
            modifier = Modifier.size(SizeCompactIcon).clip(ShapeCompact),
            contentScale = ContentScale.Crop,
        )
    }
        ?: Box(
            modifier = Modifier.size(SizeCompactIcon).clip(ShapeCompact).background(DarkCard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Apps, null, tint = SubtleGray, modifier = Modifier.size(20.dp))
        }
    Spacer(Modifier.width(SpaceLg))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpaceXxs)) {
        Text(stringResource(R.string.ax_dynamic_bar_recent_apps), color = OnCardText, style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.ax_dynamic_bar_count_running, event.recentApps.size), color = SubtleGray, style = MaterialTheme.typography.labelSmall)
    }
}
