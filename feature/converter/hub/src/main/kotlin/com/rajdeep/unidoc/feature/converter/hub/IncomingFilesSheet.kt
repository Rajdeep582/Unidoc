package com.rajdeep.unidoc.feature.converter.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.rajdeep.unidoc.core.common.handoff.FileHandoff
import com.rajdeep.unidoc.core.model.ToolId
import com.rajdeep.unidoc.core.model.ToolInput
import com.rajdeep.unidoc.core.ui.catalog.presentation
import com.rajdeep.unidoc.core.ui.components.IconBadge
import com.rajdeep.unidoc.core.ui.components.UnidocBottomSheet
import com.rajdeep.unidoc.core.ui.theme.Dimens
import com.rajdeep.unidoc.core.ui.theme.UnidocTheme

/** The kind of every file, or null when they differ / aren't supported. */
fun inputOf(mimeTypes: List<String>): ToolInput? {
    val kinds = mimeTypes.map { mime ->
        ToolInput.entries.firstOrNull {
            it != ToolInput.NONE &&
                (mime in it.mimeTypes || (it == ToolInput.IMAGE && mime.startsWith("image/")))
        }
    }
    return kinds.distinct().singleOrNull()
}

/** Tools that can take these files, most-used first. */
fun toolsFor(incoming: FileHandoff.Incoming): List<ToolId> {
    val input = inputOf(incoming.mimeTypes) ?: return emptyList()
    val n = incoming.uris.size
    val tools = ToolId.entries.filter { it.input == input && n <= it.maxFiles && (n >= it.minFiles || it == ToolId.MERGE_PDF) }
    val first = listOf(ToolId.COMPRESS_PDF, ToolId.MERGE_PDF, ToolId.SIGN_PDF, ToolId.IMAGE_TO_PDF, ToolId.PDF_TO_WORD)
    return tools.sortedBy { t -> first.indexOf(t).let { if (it < 0) 99 else it } }
}

/**
 * Shown when another app shares files to Unidoc (or opens a PDF with it): pick what to do with
 * them — a converter tool, or (photos / PDFs) a new scan document to edit.
 */
@Composable
fun IncomingFilesSheet(incoming: FileHandoff.Incoming, onTool: (ToolId) -> Unit, onScanner: (() -> Unit)?, onDismiss: () -> Unit) {
    val tools = toolsFor(incoming)
    val count = incoming.uris.size
    UnidocBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .padding(horizontal = Dimens.Gutter)
                .padding(bottom = 28.dp)
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceS)
        ) {
            Text("Open with Unidoc", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (count == 1) "1 file received — what would you like to do?" else "$count files received — what would you like to do?",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.size(Dimens.SpaceS))
            if (onScanner != null) {
                ActionRow(
                    Icons.Rounded.DocumentScanner,
                    "Edit as a scan",
                    "Crop, filters, markup and OCR in the scanner",
                    UnidocTheme.colors.brandColors.take(2),
                    onScanner
                )
            }
            tools.forEach { tool ->
                val p = tool.presentation()
                ActionRow(p.icon, p.title, p.description, tool.category.presentation().accent) { onTool(tool) }
            }
            if (tools.isEmpty() && onScanner == null) {
                Text(
                    "These files can't be used together. Share files of one kind (PDFs, photos, Word, Excel…).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun ActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    accent: List<androidx.compose.ui.graphics.Color>,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = Dimens.SpaceS, horizontal = Dimens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceM)
    ) {
        IconBadge(icon, accent = accent, size = 40.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
