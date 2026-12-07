package com.rajdeep.unidoc.feature.scanner.home.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.rajdeep.unidoc.core.ui.components.IconButtonStyle
import com.rajdeep.unidoc.core.ui.components.IconButtonSurface
import com.rajdeep.unidoc.core.ui.theme.Dimens
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme

@Composable
fun SelectionTopBar(count: Int, onClose: () -> Unit, onSelectAll: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(64.dp)
            .padding(horizontal = Dimens.SpaceS),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButtonSurface(Icons.Rounded.Close, "Exit selection", onClose, style = IconButtonStyle.Ghost)
        Text(
            "$count selected",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).padding(start = Dimens.SpaceXs)
        )
        IconButtonSurface(Icons.Rounded.SelectAll, "Select all", onSelectAll, style = IconButtonStyle.Ghost)
    }
}

@Composable
fun SelectionActionBar(
    onShare: () -> Unit,
    onMerge: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    mergeEnabled: Boolean = true,
    /** One document selected: Rename takes Merge's place (merging needs two). */
    onRename: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val colors = UnidocTheme.colors
    val shape = RoundedCornerShape(28.dp)
    val glow = colors.gradientMid
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(72.dp)
            // Soft brand glow around the bar (same recipe as the primary buttons) instead of a dark drop shadow.
            .drawBehind {
                val r = 28.dp.toPx()
                for (i in 1..4) {
                    val grow = i * 3.dp.toPx()
                    drawRoundRect(
                        color = glow.copy(alpha = (if (colors.isDark) 0.11f else 0.08f) - i * 0.018f),
                        topLeft = Offset(-grow, -grow + 2.dp.toPx()),
                        size = Size(size.width + grow * 2, size.height + grow * 2),
                        cornerRadius = CornerRadius(r + grow)
                    )
                }
            }
            .clip(shape)
            .background(scheme.surfaceContainerHigh)
            .border(1.dp, glow.copy(alpha = if (colors.isDark) 0.45f else 0.35f), shape)
            .padding(horizontal = Dimens.SpaceS),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        BarAction(Icons.Rounded.Share, "Share", onShare)
        if (onRename != null) {
            BarAction(Icons.Rounded.DriveFileRenameOutline, "Rename", onRename)
        } else {
            BarAction(Icons.AutoMirrored.Rounded.MergeType, "Merge", onMerge, enabled = mergeEnabled)
        }
        BarAction(Icons.AutoMirrored.Rounded.DriveFileMove, "Move", onMove)
        BarAction(Icons.Rounded.DeleteOutline, "Delete", onDelete, tint = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun BarAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.primary
) {
    val color = if (enabled) tint else tint.copy(alpha = 0.35f)
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dimens.SpaceM, vertical = Dimens.SpaceS),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else color
        )
    }
}
