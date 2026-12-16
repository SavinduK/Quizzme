package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.SyncTombstoneEntity
import com.example.model.DriveFolderType
import com.example.model.RemoteDriveFileItem
import com.example.ui.theme.LocalQuizzMeColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PendingRemoteDeleteConfirm(
    val item: RemoteDriveFileItem,
    val alsoDeleteLocal: Boolean
)

@Composable
fun ManageDeletesDialog(
    isTablet: Boolean,
    pendingTombstones: List<SyncTombstoneEntity>,
    remoteFiles: List<RemoteDriveFileItem>,
    loadingRemoteFiles: Boolean,
    remoteError: String?,
    deletingId: String?,
    isSignedIn: Boolean,
    onRefreshRemote: () -> Unit,
    onApplyTombstoneNow: (SyncTombstoneEntity) -> Unit,
    onApplyAllTombstonesNow: () -> Unit,
    onDismissTombstone: (String) -> Unit,
    onClearAllTombstones: () -> Unit,
    onDeleteRemoteFile: (RemoteDriveFileItem, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalQuizzMeColors.current
    var activeTab by remember { mutableIntStateOf(if (pendingTombstones.isNotEmpty()) 0 else 1) }
    var selectedFolderFilter by remember { mutableStateOf<DriveFolderType?>(null) }
    var deleteConfirmation by remember { mutableStateOf<PendingRemoteDeleteConfirm?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = !isTablet)
    ) {
        Surface(
            modifier = if (isTablet) {
                Modifier
                    .widthIn(min = 620.dp, max = 860.dp)
                    .fillMaxWidth()
                    .heightIn(min = 520.dp, max = 760.dp)
            } else {
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            },
            shape = if (isTablet) RoundedCornerShape(24.dp) else RoundedCornerShape(0.dp),
            color = ext.background,
            border = if (isTablet) BorderStroke(1.dp, ext.border) else null
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Manage Deletes & Drive Files",
                            style = MaterialTheme.typography.titleLarge,
                            color = ext.title
                        )
                        Text(
                            text = "Control app deletions queued for Drive and clean up files in your 3 folders.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.subtext
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("manage_deletes_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close Manage Deletes",
                            tint = ext.text
                        )
                    }
                }

                HorizontalDivider(color = ext.border)

                // Tab Switcher
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = ext.accentSoft
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        DeleteManagerTabButton(
                            label = "Pending Deletes (${pendingTombstones.size})",
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            tag = "manage_deletes_tab_pending",
                            modifier = Modifier.weight(1f)
                        )
                        DeleteManagerTabButton(
                            label = "Drive Folders (${remoteFiles.size})",
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            tag = "manage_deletes_tab_remote",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (activeTab == 0) {
                    // Pending Deletes Queue
                    if (pendingTombstones.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onApplyAllTombstonesNow,
                                enabled = isSignedIn && deletingId == null,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ext.danger,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("manage_deletes_apply_all_button")
                            ) {
                                if (deletingId == "__all__") {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.DeleteForever,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Delete All on Drive",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = onClearAllTombstones,
                                enabled = deletingId == null,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, ext.border),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("manage_deletes_clear_queue_button")
                            ) {
                                Text(
                                    "Clear Queue",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ext.title
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    if (pendingTombstones.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDone,
                                    contentDescription = null,
                                    tint = ext.success,
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "No Pending App Deletes",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ext.title
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Deleting a note, past paper, or cached quiz in the app queues its Drive copy here so it stays deleted during sync.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.subtext
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(pendingTombstones, key = { it.syncKey }) { tombstone ->
                                val folderType = DriveFolderType.fromTypeKey(tombstone.entityType)
                                val isDeleting = deletingId == tombstone.syncKey || deletingId == "__all__"
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = ext.card,
                                    border = BorderStroke(1.dp, ext.border)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            FolderBadge(folderType = folderType)
                                            Text(
                                                text = "Deleted ${formatTimestamp(tombstone.deletedAt)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ext.subtext
                                            )
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = tombstone.title.ifBlank { tombstone.itemId },
                                            style = MaterialTheme.typography.titleSmall,
                                            color = ext.title,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = { onApplyTombstoneNow(tombstone) },
                                                enabled = isSignedIn && !isDeleting,
                                                shape = RoundedCornerShape(10.dp),
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = ext.danger,
                                                    contentColor = Color.White
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                                    .testTag("tombstone_delete_drive_${tombstone.itemId}")
                                            ) {
                                                if (isDeleting) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(16.dp),
                                                        strokeWidth = 2.dp,
                                                        color = Color.White
                                                    )
                                                } else {
                                                    Text(
                                                        "Delete on Drive Now",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { onDismissTombstone(tombstone.syncKey) },
                                                enabled = !isDeleting,
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(1.dp, ext.border),
                                                modifier = Modifier
                                                    .height(48.dp)
                                                    .testTag("tombstone_dismiss_${tombstone.itemId}")
                                            ) {
                                                Text(
                                                    "Keep on Drive",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = ext.title
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            item { Spacer(Modifier.height(16.dp)) }
                        }
                    }
                } else {
                    // Remote Drive Folder Files
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FolderFilterPill(
                                label = "All",
                                selected = selectedFolderFilter == null,
                                onClick = { selectedFolderFilter = null },
                                tag = "remote_filter_all"
                            )
                            DriveFolderType.entries.forEach { folder ->
                                FolderFilterPill(
                                    label = folder.folderName,
                                    selected = selectedFolderFilter == folder,
                                    onClick = { selectedFolderFilter = folder },
                                    tag = "remote_filter_${folder.entityTypeKey.lowercase()}"
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = onRefreshRemote,
                            enabled = !loadingRemoteFiles && isSignedIn,
                            modifier = Modifier.testTag("manage_deletes_refresh_remote")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh Drive files",
                                tint = ext.accent
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    val filteredFiles = remember(remoteFiles, selectedFolderFilter) {
                        if (selectedFolderFilter == null) remoteFiles
                        else remoteFiles.filter { it.folderType == selectedFolderFilter }
                    }

                    when {
                        loadingRemoteFiles -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = ext.accent)
                                    Spacer(Modifier.height(12.dp))
                                    Text("Listing QuizzMe Sync folders...", color = ext.subtext)
                                }
                            }
                        }
                        remoteError != null -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = remoteError,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ext.danger
                                    )
                                    if (isSignedIn) {
                                        Spacer(Modifier.height(12.dp))
                                        OutlinedButton(
                                            onClick = onRefreshRemote,
                                            modifier = Modifier.height(48.dp)
                                        ) {
                                            Text("Retry", color = ext.accent)
                                        }
                                    }
                                }
                            }
                        }
                        filteredFiles.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isSignedIn) {
                                        "No synced files found in this Drive folder yet."
                                    } else {
                                        "Sign in with Google to view and delete synced Drive files."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ext.subtext
                                )
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(filteredFiles, key = { it.fileId }) { item ->
                                    val isDeleting = deletingId == item.fileId
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = ext.card,
                                        border = BorderStroke(1.dp, ext.border)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                FolderBadge(folderType = item.folderType)
                                                if (item.modifiedAtMs > 0L) {
                                                    Text(
                                                        text = formatTimestamp(item.modifiedAtMs),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = ext.subtext
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.height(8.dp))
                                            Text(
                                                text = item.displayTitle,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = ext.title,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = item.fileName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = ext.subtext,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(Modifier.height(10.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                OutlinedButton(
                                                    onClick = {
                                                        deleteConfirmation = PendingRemoteDeleteConfirm(
                                                            item = item,
                                                            alsoDeleteLocal = false
                                                        )
                                                    },
                                                    enabled = !isDeleting,
                                                    shape = RoundedCornerShape(10.dp),
                                                    border = BorderStroke(1.dp, ext.border),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(48.dp)
                                                        .testTag("remote_delete_drive_only_${item.fileId}")
                                                ) {
                                                    Text(
                                                        "Delete Drive Only",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = ext.title,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Button(
                                                    onClick = {
                                                        deleteConfirmation = PendingRemoteDeleteConfirm(
                                                            item = item,
                                                            alsoDeleteLocal = true
                                                        )
                                                    },
                                                    enabled = !isDeleting,
                                                    shape = RoundedCornerShape(10.dp),
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = ext.danger,
                                                        contentColor = Color.White
                                                    ),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(48.dp)
                                                        .testTag("remote_delete_both_${item.fileId}")
                                                ) {
                                                    if (isDeleting) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(16.dp),
                                                            strokeWidth = 2.dp,
                                                            color = Color.White
                                                        )
                                                    } else {
                                                        Icon(
                                                            Icons.Rounded.DeleteOutline,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                        Spacer(Modifier.width(4.dp))
                                                        Text(
                                                            "Delete Both",
                                                            style = MaterialTheme.typography.labelMedium,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                item { Spacer(Modifier.height(16.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }

    deleteConfirmation?.let { pending ->
        DeleteConfirmDialog(
            title = if (pending.alsoDeleteLocal) "Delete from App & Drive?" else "Delete from Google Drive?",
            message = if (pending.alsoDeleteLocal) {
                "Permanently remove \"${pending.item.displayTitle}\" from both this device and your Google Drive ${pending.item.folderType.folderName} folder?"
            } else {
                "Remove \"${pending.item.displayTitle}\" from your Google Drive ${pending.item.folderType.folderName} folder? Your local copy on this device will remain."
            },
            onCancel = { deleteConfirmation = null },
            onConfirm = {
                val target = pending
                deleteConfirmation = null
                onDeleteRemoteFile(target.item, target.alsoDeleteLocal)
            }
        )
    }
}

@Composable
private fun DeleteManagerTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier
) {
    val ext = LocalQuizzMeColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) ext.card else Color.Transparent,
        shadowElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier
            .height(48.dp)
            .testTag(tag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold
                ),
                color = if (selected) ext.accent else ext.subtext,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FolderFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String
) {
    val ext = LocalQuizzMeColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) ext.accentSoft else ext.card,
        border = BorderStroke(1.dp, if (selected) ext.accent else ext.border),
        modifier = Modifier
            .height(48.dp)
            .testTag(tag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) ext.accent else ext.title
            )
        }
    }
}

@Composable
private fun FolderBadge(folderType: DriveFolderType) {
    val ext = LocalQuizzMeColors.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = ext.accentSoft,
        border = BorderStroke(1.dp, ext.accent.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Folder,
                contentDescription = null,
                tint = ext.accent,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = folderType.folderName,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = ext.accent
            )
        }
    }
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ms))
}
