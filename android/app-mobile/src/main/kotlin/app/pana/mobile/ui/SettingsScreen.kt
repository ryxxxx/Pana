package app.pana.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Equalizer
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
import androidx.compose.runtime.Composable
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
    onToggleDynamicAccent: () -> Unit,
    onToggleRequireHttps: (Boolean) -> Unit,
    onUpdateOfflineConfig: ((OfflineAudioConfig) -> OfflineAudioConfig) -> Unit,
    onUpdateServerAudioSettings: ((ServerAudioSettings) -> ServerAudioSettings) -> Unit,
    onOpenEqualizer: () -> Unit,
    onTriggerOfflineSyncNow: () -> Unit,
    onOpenActivitySheet: () -> Unit,
    onOpenManualImport: () -> Unit,
    onRequestSignOut: () -> Unit
) {
    val colors = LocalPanaColors.current
    val session = state.session
    val initial = session?.username?.firstOrNull()?.uppercaseChar()?.toString() ?: "U"

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg),
        contentPadding = PaddingValues(bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            PanaTopHeader(
                title = stringResource(R.string.settings_title),
                onBack = onBack
            )
        }

        // Account & Server Card
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(colors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(initial, color = colors.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(session?.username.orEmpty(), color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${session?.serverName.orEmpty()} • ${session?.serverUrl.orEmpty()}",
                                color = colors.muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
                            Text(stringResource(R.string.settings_require_https_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.settings_require_https_subtitle), color = colors.muted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = state.requireHttpsEverywhere,
                            onCheckedChange = onToggleRequireHttps,
                            colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                        )
                    }

                    HorizontalDivider(color = colors.border, thickness = 1.dp)

                    OutlinedButton(
                        onClick = onRequestSignOut,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_sign_out), color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // Soulseek Activity & Manual Playlist Import (when Pana Connect is active)
        if (session?.panaConnectAvailable == true) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenActivitySheet)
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
                                    Icons.Rounded.CloudDownload,
                                    contentDescription = null,
                                    tint = if (state.activeJobs.isNotEmpty()) colors.accent else colors.muted,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(stringResource(R.string.settings_activity_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = if (state.activeJobs.isNotEmpty()) {
                                            stringResource(R.string.settings_activity_subtitle_active, state.activeJobs.size)
                                        } else {
                                            stringResource(R.string.settings_activity_subtitle_idle)
                                        },
                                        color = if (state.activeJobs.isNotEmpty()) colors.accent else colors.muted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
                        }

                        HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 16.dp))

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
                                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
                                Column {
                                    Text(stringResource(R.string.settings_import_url_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text(stringResource(R.string.settings_import_url_subtitle), color = colors.muted, fontSize = 12.sp)
                                }
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        // Appearance & Playback DSP
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_album_accent_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.settings_album_accent_subtitle), color = colors.muted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = state.dynamicAlbumAccentEnabled,
                            onCheckedChange = { onToggleDynamicAccent() },
                            colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                        )
                    }

                    HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 16.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_soft_transitions_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.settings_soft_transitions_subtitle), color = colors.muted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = state.offlineConfig.softTransitions,
                            onCheckedChange = { enabled -> onUpdateOfflineConfig { it.copy(softTransitions = enabled) } },
                            colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                        )
                    }

                    HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 16.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenEqualizer)
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Equalizer, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
                            Column {
                                Text(stringResource(R.string.settings_equalizer_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(stringResource(R.string.settings_equalizer_subtitle), color = colors.muted, fontSize = 12.sp)
                            }
                        }
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        // Offline Storage & Audio
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.settings_download_mode_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = stringResource(
                                if (state.offlineConfig.downloadMode == OfflineDownloadMode.EVERYTHING) R.string.settings_mode_everything_desc
                                else R.string.settings_mode_favourites_desc
                            ),
                            color = colors.muted,
                            fontSize = 12.sp
                        )
                    }

                    if (state.offlineConfig.downloadMode == OfflineDownloadMode.EVERYTHING) {
                        HorizontalDivider(color = colors.border, thickness = 1.dp)

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.settings_storage_limit), color = colors.muted, fontSize = 12.sp)
                            Text(
                                stringResource(R.string.settings_storage_gb, state.offlineConfig.maxUnpinnedStorageGb),
                                color = colors.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Slider(
                            value = state.offlineConfig.maxUnpinnedStorageGb.toFloat(),
                            onValueChange = { gb -> onUpdateOfflineConfig { it.copy(maxUnpinnedStorageGb = gb.toInt()) } },
                            valueRange = 4f..128f,
                            steps = 30,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent,
                                inactiveTrackColor = colors.border
                            )
                        )
                    }

                    Text(
                        text = stringResource(
                            R.string.settings_offline_summary,
                            state.offlineCachedTrackCount,
                            formatByteSize(state.offlineCachedBytes)
                        ),
                        color = colors.muted,
                        fontSize = 12.sp
                    )

                    if (state.isOfflineSyncRunning) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val statusText = if (state.offlineSyncTotal > 0) {
                                stringResource(R.string.settings_syncing_progress, state.offlineSyncCompleted, state.offlineSyncTotal)
                            } else {
                                stringResource(R.string.settings_syncing_generic)
                            }
                            Text(statusText, color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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

                    HorizontalDivider(color = colors.border, thickness = 1.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_direct_opus_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.settings_direct_opus_subtitle), color = colors.muted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = state.offlineConfig.preferDirectPlayServerOpus,
                            onCheckedChange = { direct -> onUpdateOfflineConfig { it.copy(preferDirectPlayServerOpus = direct) } },
                            colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.settings_bitrate_label), color = colors.muted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(128, 160, 256, 320).forEach { kbps ->
                                val selected = state.offlineConfig.clientTranscodeBitrateKbps == kbps
                                Surface(
                                    onClick = { onUpdateOfflineConfig { it.copy(clientTranscodeBitrateKbps = kbps) } },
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
                                            text = "$kbps",
                                            color = if (selected) colors.accent else colors.muted,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border, thickness = 1.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_wifi_only_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                stringResource(R.string.settings_wifi_only_subtitle, state.offlineConfig.clientTranscodeBitrateKbps),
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

                    OutlinedButton(
                        onClick = onTriggerOfflineSyncNow,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_sync_now), color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // Admin-Only Server Ingestion Settings Card
        if (session?.isAdmin == true && session.panaConnectAvailable) {
            item {
                val srv = state.serverAudioSettings
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column {
                            Text(stringResource(R.string.settings_server_audio_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.settings_server_audio_subtitle), color = colors.muted, fontSize = 12.sp)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf("opus", "flac", "mp3", "aac").forEach { codec ->
                                val selected = srv.targetCodec.equals(codec, ignoreCase = true)
                                Surface(
                                    onClick = { onUpdateServerAudioSettings { it.copy(targetCodec = codec) } },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.accentSoft else colors.bg,
                                    border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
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

                        if (!srv.targetCodec.equals("flac", ignoreCase = true) && !srv.keepOriginalLossless) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf(128, 160, 256, 320).forEach { kbps ->
                                    val selected = srv.targetBitrateKbps == kbps
                                    Surface(
                                        onClick = { onUpdateServerAudioSettings { it.copy(targetBitrateKbps = kbps) } },
                                        shape = CircleShape,
                                        color = if (selected) colors.accentSoft else colors.bg,
                                        border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(modifier = Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                            Text(
                                                text = "$kbps",
                                                color = if (selected) colors.accent else colors.muted,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.settings_server_keep_lossless), color = colors.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Switch(
                                checked = srv.keepOriginalLossless,
                                onCheckedChange = { keep -> onUpdateServerAudioSettings { it.copy(keepOriginalLossless = keep) } },
                                colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                            )
                        }
                    }
                }
            }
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
