package app.pana.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pana.core.model.OfflineAudioConfig
import app.pana.core.model.OfflineDownloadMode
import app.pana.core.model.ServerAudioSettings
import app.pana.mobile.R
import app.pana.mobile.ui.components.PanaTopHeader
import app.pana.mobile.ui.theme.LocalPanaColors
import app.pana.mobile.viewmodel.PanaUiState
import java.util.Locale

@Composable
fun SettingsScreen(
    state: PanaUiState,
    onBack: () -> Unit,
    onUpdateOfflineConfig: ((OfflineAudioConfig) -> OfflineAudioConfig) -> Unit,
    onCommitStorageLimitGb: (Int) -> Unit,
    onConfirmStorageLimitChange: () -> Unit,
    onDismissStorageLimitChange: () -> Unit,
    onUpdateServerAudioSettings: ((ServerAudioSettings) -> ServerAudioSettings) -> Unit,
    onTriggerOfflineSyncNow: () -> Unit,
    onOpenManualImport: () -> Unit,
    onRequestSignOut: () -> Unit
) {
    val colors = LocalPanaColors.current
    val session = state.session
    val initial = session?.username?.firstOrNull()?.uppercaseChar()?.toString() ?: "U"
    val selectedBitrate = state.offlineConfig.clientTranscodeBitrateKbps

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item {
            PanaTopHeader(
                title = stringResource(R.string.settings_title),
                onBack = onBack
            )
        }

        // 1. Compact Profile & HTTPS Server Card
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(colors.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(initial, color = colors.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = session?.username.orEmpty(),
                                color = colors.text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (session?.isAdmin == true) {
                                Surface(
                                    shape = CircleShape,
                                    color = colors.accentSoft
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_admin_badge),
                                        color = colors.accent,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = "${session?.serverName.orEmpty()} • ${session?.serverUrl.orEmpty()}".trim(' ', '•'),
                            color = colors.muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 2. Audio Quality Section (Unified Original + Opus Bitrate Selector)
        item {
            SettingsSectionGroup(title = stringResource(R.string.settings_section_audio)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.settings_audio_quality_title),
                            color = colors.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (selectedBitrate <= 0) {
                                stringResource(R.string.settings_audio_quality_original_desc)
                            } else {
                                stringResource(R.string.settings_audio_quality_opus_desc, selectedBitrate)
                            },
                            color = colors.muted,
                            fontSize = 12.sp
                        )
                    }

                    val qualityOptions = listOf(
                        0 to stringResource(R.string.settings_quality_original),
                        128 to "128k",
                        160 to "160k",
                        256 to "256k",
                        320 to "320k"
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        qualityOptions.forEach { (kbps, label) ->
                            val selected = if (kbps == 0) selectedBitrate <= 0 else selectedBitrate == kbps
                            Surface(
                                onClick = {
                                    onUpdateOfflineConfig { it.copy(clientTranscodeBitrateKbps = kbps) }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) colors.accentSoft else colors.bg,
                                border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
                                modifier = Modifier.weight(if (kbps == 0) 1.25f else 1f)
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) colors.accent else colors.muted,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Offline Library Section
        item {
            SettingsSectionGroup(title = stringResource(R.string.settings_section_offline)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.settings_download_mode_title),
                            color = colors.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(
                                OfflineDownloadMode.FAVOURITES_ONLY to stringResource(R.string.settings_mode_favourites),
                                OfflineDownloadMode.EVERYTHING to stringResource(R.string.settings_mode_everything)
                            ).forEach { (mode, label) ->
                                val selected = state.offlineConfig.downloadMode == mode
                                Surface(
                                    onClick = {
                                        onUpdateOfflineConfig {
                                            it.copy(
                                                downloadMode = mode,
                                                autoDownloadUnpinned = mode == OfflineDownloadMode.EVERYTHING
                                            )
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.accentSoft else colors.bg,
                                    border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) colors.accent else colors.muted,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = stringResource(
                                if (state.offlineConfig.downloadMode == OfflineDownloadMode.EVERYTHING) {
                                    R.string.settings_mode_everything_desc
                                } else {
                                    R.string.settings_mode_favourites_desc
                                }
                            ),
                            color = colors.muted,
                            fontSize = 12.sp
                        )
                    }

                    if (state.offlineConfig.downloadMode == OfflineDownloadMode.EVERYTHING) {
                        var draftStorageGb by remember(state.offlineConfig.maxUnpinnedStorageGb, state.pendingStorageLimitChange) {
                            mutableFloatStateOf(
                                (state.pendingStorageLimitChange?.targetGb ?: state.offlineConfig.maxUnpinnedStorageGb)
                                    .toFloat()
                                    .coerceIn(4f, 128f)
                            )
                        }
                        val displayGb = draftStorageGb.roundToInt().coerceIn(4, 128)

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(stringResource(R.string.settings_storage_limit), color = colors.muted, fontSize = 12.sp)
                                Text(
                                    stringResource(R.string.settings_storage_gb, displayGb),
                                    color = colors.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Slider(
                                value = draftStorageGb,
                                onValueChange = { gb ->
                                    draftStorageGb = gb.coerceIn(4f, 128f)
                                },
                                onValueChangeFinished = {
                                    val committed = draftStorageGb.roundToInt().coerceIn(4, 128)
                                    draftStorageGb = committed.toFloat()
                                    if (committed != state.offlineConfig.maxUnpinnedStorageGb) {
                                        onCommitStorageLimitGb(committed)
                                    }
                                },
                                valueRange = 4f..128f,
                                steps = 30,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.accent,
                                    activeTrackColor = colors.accent,
                                    inactiveTrackColor = colors.border
                                )
                            )
                        }
                    }

                    HorizontalDivider(color = colors.border, thickness = 1.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.settings_wifi_only_title),
                                color = colors.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.settings_wifi_only_subtitle),
                                color = colors.muted,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = state.offlineConfig.wifiOnly,
                            onCheckedChange = { wifi -> onUpdateOfflineConfig { it.copy(wifiOnly = wifi) } },
                            colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                        )
                    }

                    HorizontalDivider(color = colors.border, thickness = 1.dp)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val summaryText = if (state.isOfflineSyncRunning) {
                                if (state.offlineSyncTotal > 0) {
                                    stringResource(R.string.settings_syncing_progress, state.offlineSyncCompleted, state.offlineSyncTotal)
                                } else {
                                    stringResource(R.string.settings_syncing_generic)
                                }
                            } else {
                                stringResource(
                                    R.string.settings_offline_summary,
                                    state.offlineCachedTrackCount,
                                    formatByteSize(state.offlineCachedBytes)
                                )
                            }

                            Text(
                                text = summaryText,
                                color = if (state.isOfflineSyncRunning) colors.accent else colors.muted,
                                fontSize = 12.sp,
                                fontWeight = if (state.isOfflineSyncRunning) FontWeight.Medium else FontWeight.Normal,
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            )

                            Surface(
                                onClick = { if (!state.isOfflineSyncRunning) onTriggerOfflineSyncNow() },
                                shape = CircleShape,
                                color = colors.bg,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (state.isOfflineSyncRunning) {
                                        CircularProgressIndicator(
                                            color = colors.accent,
                                            strokeWidth = 1.8.dp,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Sync,
                                            contentDescription = null,
                                            tint = colors.text,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.settings_sync_now),
                                        color = colors.text,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }

                        if (state.isOfflineSyncRunning) {
                            if (state.offlineSyncTotal > 0) {
                                LinearProgressIndicator(
                                    progress = { (state.offlineSyncCompleted.toFloat() / state.offlineSyncTotal.toFloat()).coerceIn(0f, 1f) },
                                    color = colors.accent,
                                    trackColor = colors.border,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(CircleShape)
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = colors.accent,
                                    trackColor = colors.border,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(CircleShape)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Pana Connect Section (Playlist Import + Admin Soulseek Ingestion Format)
        if (session?.panaConnectAvailable == true) {
            item {
                val srv = state.serverAudioSettings
                val isFlacSelected = srv.targetCodec.equals("flac", ignoreCase = true) || srv.keepOriginalLossless

                SettingsSectionGroup(title = stringResource(R.string.settings_section_pana_connect)) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenManualImport)
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    contentDescription = null,
                                    tint = colors.muted,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.settings_import_url_title),
                                        color = colors.text,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_import_url_subtitle),
                                        color = colors.muted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = colors.muted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (session.isAdmin) {
                            HorizontalDivider(
                                color = colors.border,
                                thickness = 1.dp,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )

                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.settings_server_audio_title),
                                        color = colors.text,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_server_audio_subtitle),
                                        color = colors.muted,
                                        fontSize = 12.sp
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    listOf("opus", "flac", "mp3", "aac").forEach { codec ->
                                        val selected = if (codec == "flac") {
                                            isFlacSelected
                                        } else {
                                            !isFlacSelected && srv.targetCodec.equals(codec, ignoreCase = true)
                                        }
                                        Surface(
                                            onClick = {
                                                onUpdateServerAudioSettings {
                                                    it.copy(
                                                        targetCodec = codec,
                                                        keepOriginalLossless = codec == "flac"
                                                    )
                                                }
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (selected) colors.accentSoft else colors.bg,
                                            border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 8.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = codec.uppercase(Locale.US),
                                                    color = if (selected) colors.accent else colors.muted,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                }

                                if (!isFlacSelected) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        listOf(128, 160, 256, 320).forEach { kbps ->
                                            val selected = srv.targetBitrateKbps == kbps
                                            Surface(
                                                onClick = {
                                                    onUpdateServerAudioSettings { it.copy(targetBitrateKbps = kbps) }
                                                },
                                                shape = CircleShape,
                                                color = if (selected) colors.accentSoft else colors.bg,
                                                border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(
                                                    modifier = Modifier.padding(vertical = 7.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = "${kbps}k",
                                                        color = if (selected) colors.accent else colors.muted,
                                                        fontSize = 12.sp,
                                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Bottom Sign Out Button
        item {
            OutlinedButton(
                onClick = onRequestSignOut,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, colors.border),
                contentPadding = PaddingValues(vertical = 13.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.settings_sign_out),
                    color = colors.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    state.pendingStorageLimitChange?.let { pending ->
        AlertDialog(
            onDismissRequest = onDismissStorageLimitChange,
            containerColor = colors.chrome,
            titleContentColor = colors.text,
            textContentColor = colors.muted,
            title = {
                Text(
                    text = stringResource(R.string.storage_limit_confirm_title, pending.targetGb),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = stringResource(
                        R.string.storage_limit_confirm_message,
                        pending.tracksToRemove,
                        formatByteSize(pending.bytesToFree)
                    ),
                    fontSize = 13.sp
                )
            },
            dismissButton = {
                TextButton(onClick = onDismissStorageLimitChange) {
                    Text(stringResource(R.string.storage_limit_keep_current), color = colors.muted)
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmStorageLimitChange,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg)
                ) {
                    Text(stringResource(R.string.storage_limit_confirm_btn), fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun SettingsSectionGroup(
    title: String,
    content: @Composable () -> Unit
) {
    val colors = LocalPanaColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title.uppercase(Locale.US),
            color = colors.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.padding(start = 4.dp)
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            content()
        }
    }
}

private fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}
