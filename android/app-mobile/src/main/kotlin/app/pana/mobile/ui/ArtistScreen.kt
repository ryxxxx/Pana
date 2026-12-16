package app.pana.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pana.core.model.AcquisitionJob
import app.pana.core.model.AcquisitionState
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import app.pana.mobile.R
import app.pana.mobile.ui.components.PanaArtwork
import app.pana.mobile.ui.components.PanaCarouselCard
import app.pana.mobile.ui.components.PanaInteractiveRow
import app.pana.mobile.ui.components.PanaSectionHeader
import app.pana.mobile.ui.components.SwipeActionSpec
import app.pana.mobile.ui.theme.LocalPanaColors
import app.pana.mobile.viewmodel.ArtistDetailUiState

@Composable
fun ArtistScreen(
    detail: ArtistDetailUiState,
    activeJobs: List<AcquisitionJob>,
    panaConnectAvailable: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onPlayAll: (List<Track>) -> Unit,
    onStartRadio: (String, String) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onOpenOwnedAlbum: (String) -> Unit,
    onOpenRemoteAlbum: (MusicCollection) -> Unit,
    onRequestTrack: (Track) -> Unit,
    onLongPressAlbum: (MusicCollection) -> Unit,
    onLongPressTrack: (Track) -> Unit
) {
    val colors = LocalPanaColors.current
    val initial = detail.artistName.firstOrNull()?.uppercaseChar()?.toString() ?: "A"
    val requestBadge = stringResource(R.string.badge_request)
    val requestAction = stringResource(R.string.action_request)
    var bioExpanded by remember(detail.artistName) { mutableStateOf(false) }
    val radioSeedId = detail.profile?.id ?: detail.localTracks.firstOrNull()?.id

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg),
        contentPadding = PaddingValues(top = 10.dp, bottom = bottomPadding)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.offsetXCompact()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = colors.text,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    val imgUrl = detail.profile?.imageUrl
                    if (!imgUrl.isNullOrBlank()) {
                        PanaArtwork(coverUrl = imgUrl, size = 68.dp, cornerRadius = 34.dp)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(colors.accentSoft)
                                .border(1.dp, colors.accent.copy(alpha = 0.45f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(initial, color = colors.accent, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = detail.artistName,
                            color = colors.text,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val genres = detail.profile?.genres.orEmpty()
                        if (genres.isNotEmpty()) {
                            Text(
                                text = genres.take(3).joinToString(" • "),
                                color = colors.muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else if (detail.isLoadingRemote) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                CircularProgressIndicator(color = colors.accent, strokeWidth = 1.8.dp, modifier = Modifier.size(12.dp))
                                Text(stringResource(R.string.search_section_searching), color = colors.muted, fontSize = 12.sp)
                            }
                        }
                    }
                }

                val overview = detail.profile?.overview?.trim()
                if (!overview.isNullOrBlank()) {
                    Text(
                        text = overview,
                        color = colors.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = if (bioExpanded) 12 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { bioExpanded = !bioExpanded }
                    )
                }

                if (detail.localTracks.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onPlayAll(detail.localTracks) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.artist_play_all), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (!radioSeedId.isNullOrBlank()) {
                            Surface(
                                onClick = { onStartRadio(radioSeedId, detail.artistName) },
                                shape = RoundedCornerShape(12.dp),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Radio,
                                        contentDescription = stringResource(R.string.action_start_radio),
                                        tint = colors.text,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }

        if (detail.ownedAlbums.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PanaSectionHeader(stringResource(R.string.artist_owned_albums), modifier = Modifier.padding(horizontal = 20.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        itemsIndexed(detail.ownedAlbums, key = { idx, col -> "ao_${idx}_${col.id}" }) { _, col ->
                            PanaCarouselCard(
                                title = col.title,
                                subtitle = col.releaseYear?.toString() ?: col.subtitle,
                                coverUrl = col.coverUrl,
                                isDownloaded = col.isExplicitlyDownloaded,
                                onClick = { onOpenOwnedAlbum(col.id) },
                                onLongClick = { onLongPressAlbum(col) }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        if (panaConnectAvailable && detail.remoteAlbums.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PanaSectionHeader(stringResource(R.string.artist_more_albums), modifier = Modifier.padding(horizontal = 20.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        itemsIndexed(detail.remoteAlbums, key = { idx, col -> "ar_${idx}_${col.id}" }) { _, col ->
                            PanaCarouselCard(
                                title = col.title,
                                subtitle = col.releaseYear?.toString() ?: col.subtitle,
                                coverUrl = col.coverUrl,
                                badgeText = requestBadge,
                                onClick = { onOpenRemoteAlbum(col) },
                                onLongClick = { onLongPressAlbum(col) }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        if (detail.localTracks.isNotEmpty()) {
            item {
                PanaSectionHeader(
                    stringResource(R.string.artist_songs_in_library),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
            }
            itemsIndexed(detail.localTracks, key = { idx, t -> "alt_${idx}_${t.id}" }) { _, track ->
                PanaInteractiveRow(
                    onClick = { onPlayTrack(track) },
                    onLongClick = { onLongPressTrack(track) },
                    swipeRight = SwipeActionSpec(stringResource(R.string.action_play_next), Icons.Rounded.QueuePlayNext, true) { onPlayNext(track) },
                    swipeLeft = SwipeActionSpec(stringResource(R.string.action_queue_short), Icons.AutoMirrored.Rounded.PlaylistAdd, false) { onAddToQueue(track) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PanaArtwork(coverUrl = track.coverUrl, size = 44.dp, cornerRadius = 8.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(track.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.albumTitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onLongPressTrack(track) }, modifier = Modifier.size(34.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.cd_more_options),
                                tint = colors.muted.copy(alpha = 0.55f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
            }
            item { Spacer(Modifier.height(16.dp)) }
        }

        if (panaConnectAvailable && detail.remoteTracks.isNotEmpty()) {
            item {
                PanaSectionHeader(
                    stringResource(R.string.artist_songs_requestable),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
            }
            itemsIndexed(detail.remoteTracks, key = { idx, t -> "art_${idx}_${t.id}" }) { _, track ->
                val queued = track.acquisitionState != AcquisitionState.NOT_REQUESTED
                PanaInteractiveRow(
                    onClick = { if (!queued) onRequestTrack(track) },
                    onLongClick = { onLongPressTrack(track) },
                    swipeRight = if (!queued) SwipeActionSpec(requestAction, Icons.Rounded.Download, true) { onRequestTrack(track) } else null,
                    swipeLeft = if (!queued) SwipeActionSpec(requestAction, Icons.Rounded.Download, false) { onRequestTrack(track) } else null
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            PanaArtwork(coverUrl = track.coverUrl, size = 44.dp, cornerRadius = 8.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(track.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.albumTitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = acquisitionStateLabel(track, activeJobs, requestAction),
                            color = if (queued) colors.accent else colors.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
    }
}

private fun Modifier.offsetXCompact(): Modifier = this.size(36.dp)
