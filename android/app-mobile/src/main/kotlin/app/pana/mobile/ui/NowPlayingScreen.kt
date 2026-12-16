package app.pana.mobile.ui

import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.pana.core.model.Track
import app.pana.core.model.TrackLyrics
import app.pana.mobile.R
import app.pana.mobile.ui.components.PanaArtwork
import app.pana.mobile.ui.components.PanaInteractiveRow
import app.pana.mobile.ui.components.PanaSectionHeader
import app.pana.mobile.ui.components.SwipeActionSpec
import app.pana.mobile.ui.theme.LocalPanaColors
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class NowPlayingPane {
    ARTWORK,
    LYRICS,
    QUEUE
}

@Composable
fun NowPlayingOverlay(
    track: Track,
    queue: List<Track>,
    currentIndex: Int,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    sleepTimerActive: Boolean,
    lyrics: TrackLyrics?,
    isLoadingLyrics: Boolean,
    positionMs: Long,
    durationMs: Long,
    onDismiss: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onPlayNext: (Track) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onClearUpcomingQueue: () -> Unit,
    onLongPressTrack: (Track) -> Unit
) {
    val colors = LocalPanaColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var pane by remember { mutableStateOf(NowPlayingPane.ARTWORK) }
    val isSubPane = pane != NowPlayingPane.ARTWORK

    // System back inside Lyrics or Queue morphs smoothly back to Artwork first
    BackHandler(enabled = isSubPane) {
        pane = NowPlayingPane.ARTWORK
    }

    val morph by animateFloatAsState(
        targetValue = if (isSubPane) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "player_subpane_morph"
    )

    // Swipe-down-to-dismiss gesture on artwork/header
    val dragOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val dismissDragState = rememberDraggableState { delta ->
        scope.launch {
            dragOffsetY.snapTo((dragOffsetY.value + delta).coerceAtLeast(0f))
        }
    }

    // Horizontal swipe on expanded artwork to skip tracks
    val artSwipeX = remember { Animatable(0f) }
    val artSkipThresholdPx = with(density) { 68.dp.toPx() }
    val artSwipeState = rememberDraggableState { delta ->
        scope.launch {
            artSwipeX.snapTo((artSwipeX.value + delta * 0.7f).coerceIn(-artSkipThresholdPx * 1.35f, artSkipThresholdPx * 1.35f))
        }
    }

    val highResCoverUrl = remember(track.coverUrl) {
        track.coverUrl?.replace("maxWidth=500", "maxWidth=1000")
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val upcomingStartIndex = (currentIndex + 1).coerceAtLeast(0)
    val upcomingTracks = remember(queue, upcomingStartIndex) {
        if (upcomingStartIndex < queue.size) queue.subList(upcomingStartIndex, queue.size)
        else emptyList()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dragOffsetY.value.roundToInt()) }
            .background(colors.bg)
    ) {
        val screenWidthDp = maxWidth
        val screenHeightDp = maxHeight

        val expandedArtSize = (screenWidthDp - 68.dp).coerceIn(248.dp, 308.dp)
        val compactArtSize = 52.dp

        val topSafeY = statusTop + 34.dp
        val controlsTopY = (screenHeightDp - navBottom - 332.dp).coerceAtLeast(topSafeY + expandedArtSize + 12.dp)
        val availableUpperHeight = (controlsTopY - topSafeY).coerceAtLeast(expandedArtSize)

        val expandedArtX = (screenWidthDp - expandedArtSize) / 2f
        val expandedArtY = topSafeY + (availableUpperHeight - expandedArtSize) / 2f
        val compactArtX = 20.dp
        val compactArtY = statusTop + 26.dp

        val expandedArtSizePx = with(density) { expandedArtSize.toPx() }
        val compactArtSizePx = with(density) { compactArtSize.toPx() }
        val expandedArtXPx = with(density) { expandedArtX.toPx() }
        val expandedArtYPx = with(density) { expandedArtY.toPx() }
        val compactArtXPx = with(density) { compactArtX.toPx() }
        val compactArtYPx = with(density) { compactArtY.toPx() }

        val targetScale = (compactArtSizePx / expandedArtSizePx).coerceIn(0.1f, 1f)
        val artScale = lerp(1f, targetScale, morph)
        val artTx = lerp(expandedArtXPx + artSwipeX.value, compactArtXPx, morph)
        val artTy = lerp(expandedArtYPx, compactArtYPx, morph)

        val artworkModeAlpha = (1f - morph * 1.7f).coerceIn(0f, 1f)
        val subPaneAlpha = ((morph - 0.15f) / 0.85f).coerceIn(0f, 1f)

        // 1. Rich radial accent bleed radiating outward from behind the cover into pure #000000
        val centerXPx = with(density) { (screenWidthDp / 2f).toPx() }
        val centerYPx = expandedArtYPx + expandedArtSizePx * 0.50f
        val glowRadiusPx = with(density) { (screenWidthDp * 1.05f).toPx() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = artworkModeAlpha }
                .background(
                    Brush.radialGradient(
                        0.0f to colors.accent.copy(alpha = 0.62f),
                        0.36f to colors.accent.copy(alpha = 0.36f),
                        0.64f to colors.accent.copy(alpha = 0.13f),
                        0.88f to colors.accent.copy(alpha = 0.03f),
                        1.0f to Color.Transparent,
                        center = Offset(centerXPx, centerYPx),
                        radius = glowRadiusPx
                    )
                )
        )

        // 2. Top drag handle pill (both draggable AND clickable to dismiss / step back)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .clickable {
                    if (isSubPane) pane = NowPlayingPane.ARTWORK else onDismiss()
                }
                .draggable(
                    state = dismissDragState,
                    orientation = Orientation.Vertical,
                    onDragStopped = {
                        scope.launch {
                            if (dragOffsetY.value >= dismissThresholdPx) {
                                if (isSubPane) pane = NowPlayingPane.ARTWORK else onDismiss()
                            }
                            dragOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                )
                .padding(top = 10.dp, bottom = 10.dp)
                .zIndex(3f),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(38.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(colors.text.copy(alpha = 0.28f))
            )
        }

        // 3. Morphed Sub-Pane Layer (Queue OR Time-Synced Lyrics)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (isSubPane) 2f else 0f)
                .graphicsLayer {
                    alpha = subPaneAlpha
                    translationY = (1f - morph) * 44f
                }
                .padding(top = compactArtY)
        ) {
            // Compact Top Now Playing Header (tap cover/title to morph back to Artwork)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(compactArtSize)
                    .clickable(enabled = isSubPane) { pane = NowPlayingPane.ARTWORK }
                    .padding(start = compactArtX + compactArtSize + 12.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = colors.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist.ifBlank { track.albumTitle },
                        color = colors.muted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            pane = if (pane == NowPlayingPane.LYRICS) NowPlayingPane.QUEUE else NowPlayingPane.LYRICS
                        },
                        enabled = isSubPane
                    ) {
                        Icon(
                            imageVector = if (pane == NowPlayingPane.LYRICS) Icons.AutoMirrored.Rounded.QueueMusic else Icons.Rounded.Lyrics,
                            contentDescription = stringResource(if (pane == NowPlayingPane.LYRICS) R.string.np_queue else R.string.cd_lyrics),
                            tint = colors.muted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(onClick = onTogglePlay, enabled = isSubPane) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.cd_play_pause),
                            tint = colors.text,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            if (pane == NowPlayingPane.LYRICS) {
                SyncedLyricsPane(
                    lyrics = lyrics,
                    isLoading = isLoadingLyrics,
                    positionMs = positionMs,
                    bottomPadding = navBottom + 28.dp,
                    onSeekTo = onSeekTo,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PanaSectionHeader(stringResource(R.string.np_up_next))
                    if (upcomingTracks.isNotEmpty()) {
                        TextButton(
                            onClick = onClearUpcomingQueue,
                            enabled = isSubPane,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.np_clear_queue),
                                color = colors.muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))

                if (upcomingTracks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.np_queue_empty),
                            color = colors.muted,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    DraggableUpcomingQueueList(
                        upcomingTracks = upcomingTracks,
                        upcomingStartIndex = upcomingStartIndex,
                        bottomPadding = navBottom + 28.dp,
                        onPlayQueueIndex = onPlayQueueIndex,
                        onPlayNext = onPlayNext,
                        onMoveQueueItem = onMoveQueueItem,
                        onRemoveFromQueue = onRemoveFromQueue,
                        onLongPressTrack = onLongPressTrack,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. Artwork Mode Controls Deck
        if (!isSubPane || artworkModeAlpha > 0.01f) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (!isSubPane) 2f else 1f)
                    .graphicsLayer {
                        alpha = artworkModeAlpha
                        translationY = morph * 36f
                    }
                    .draggable(
                        state = dismissDragState,
                        orientation = Orientation.Vertical,
                        enabled = !isSubPane,
                        onDragStopped = {
                            scope.launch {
                                if (dragOffsetY.value >= dismissThresholdPx) onDismiss()
                                dragOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                            }
                        }
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 28.dp)
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.Bottom
            ) {
                // Title/Artist on left + Favourite Heart & subtle Overflow on right
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = track.title,
                            color = colors.text,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = !isSubPane && !track.albumId.isNullOrBlank()) {
                                track.albumId?.let { onOpenAlbum(it) }
                            }
                        )
                        Text(
                            text = track.artist.ifBlank { track.albumTitle },
                            color = colors.muted,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = !isSubPane && track.artist.isNotBlank()) {
                                onOpenArtist(track.artist)
                            }
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (track.isAvailableOnJellyfin) {
                            IconButton(
                                onClick = { onToggleFavorite(track) },
                                enabled = !isSubPane,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = stringResource(if (track.isFavorite) R.string.action_unfavourite else R.string.action_favourite),
                                    tint = if (track.isFavorite) colors.accent else colors.muted,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = { onOpenTrackMenu(track) },
                            enabled = !isSubPane,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreHoriz,
                                    contentDescription = stringResource(R.string.cd_more_options),
                                    tint = if (sleepTimerActive) colors.accent else colors.muted,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))

                PanaScrubBar(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onSeekTo = onSeekTo
                )

                Spacer(Modifier.height(20.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onPrev, enabled = !isSubPane, modifier = Modifier.size(56.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = stringResource(R.string.cd_previous),
                            tint = colors.text,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                    IconButton(onClick = onTogglePlay, enabled = !isSubPane, modifier = Modifier.size(72.dp)) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.cd_play_pause),
                            tint = colors.text,
                            modifier = Modifier.size(54.dp)
                        )
                    }
                    IconButton(onClick = onNext, enabled = !isSubPane, modifier = Modifier.size(56.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.cd_next),
                            tint = colors.text,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }

                Spacer(Modifier.height(22.dp))

                // Symmetrical 4-Icon Utility Row: Audio Output, Lyrics, Shuffle, Queue
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { openSystemAudioOutputSwitcher(context) },
                        enabled = !isSubPane,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SpeakerGroup,
                            contentDescription = stringResource(R.string.cd_audio_output),
                            tint = colors.text.copy(alpha = 0.76f),
                            modifier = Modifier.size(25.dp)
                        )
                    }

                    IconButton(
                        onClick = { pane = NowPlayingPane.LYRICS },
                        enabled = !isSubPane,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lyrics,
                            contentDescription = stringResource(R.string.cd_lyrics),
                            tint = if (lyrics != null) colors.text.copy(alpha = 0.85f) else colors.muted.copy(alpha = 0.6f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Box(contentAlignment = Alignment.Center) {
                        IconButton(
                            onClick = onToggleShuffle,
                            enabled = !isSubPane,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = stringResource(R.string.cd_shuffle),
                                tint = if (shuffleEnabled) colors.accent else colors.text.copy(alpha = 0.76f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        if (shuffleEnabled) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 6.dp)
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(colors.accent)
                            )
                        }
                    }

                    IconButton(
                        onClick = { pane = NowPlayingPane.QUEUE },
                        enabled = !isSubPane,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = stringResource(R.string.np_queue),
                            tint = colors.text.copy(alpha = 0.76f),
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
        }

        // 5. Shared Morphing Artwork Card — 100% GPU graphicsLayer transform + horizontal track-skip swipe
        Box(
            modifier = Modifier
                .size(expandedArtSize)
                .zIndex(4f)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = artScale
                    scaleY = artScale
                    translationX = artTx
                    translationY = artTy
                }
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surface)
                .border(1.dp, colors.text.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .draggable(
                    state = artSwipeState,
                    orientation = Orientation.Horizontal,
                    enabled = !isSubPane,
                    onDragStopped = {
                        val delta = artSwipeX.value
                        scope.launch {
                            if (delta <= -artSkipThresholdPx) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onNext()
                            } else if (delta >= artSkipThresholdPx) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPrev()
                            }
                            artSwipeX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                )
                .clickable(enabled = isSubPane) { pane = NowPlayingPane.ARTWORK }
        ) {
            if (!highResCoverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(highResCoverUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = track.title.firstOrNull()?.uppercaseChar()?.toString() ?: "♪",
                        color = colors.accent.copy(alpha = 0.55f),
                        fontSize = 72.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncedLyricsPane(
    lyrics: TrackLyrics?,
    isLoading: Boolean,
    positionMs: Long,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalPanaColors.current
    val listState = rememberLazyListState()

    val activeLineIndex = remember(lyrics, positionMs) {
        if (lyrics == null || !lyrics.isSynced || lyrics.lines.isEmpty()) -1
        else {
            lyrics.lines.indexOfLast { line ->
                val start = line.startMs
                start != null && start <= positionMs + 250L
            }
        }
    }

    LaunchedEffect(activeLineIndex) {
        if (activeLineIndex >= 0) {
            val targetIdx = (activeLineIndex - 2).coerceAtLeast(0)
            runCatching { listState.animateScrollToItem(targetIdx) }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PanaSectionHeader(stringResource(R.string.np_lyrics_title))
        }
        HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))

        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.np_lyrics_loading), color = colors.muted, fontSize = 13.sp)
                    }
                }
            }

            lyrics == null || lyrics.lines.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.np_lyrics_empty), color = colors.muted, fontSize = 13.sp)
                }
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 18.dp, bottom = bottomPadding + 64.dp, start = 24.dp, end = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(lyrics.lines, key = { idx, _ -> "lyr_$idx" }) { idx, line ->
                        val isActive = !lyrics.isSynced || idx == activeLineIndex
                        val lineColor by animateColorAsState(
                            targetValue = when {
                                !lyrics.isSynced -> colors.text.copy(alpha = 0.88f)
                                isActive -> colors.text
                                else -> colors.muted.copy(alpha = 0.42f)
                            },
                            animationSpec = tween(200),
                            label = "lyric_color"
                        )

                        Text(
                            text = line.text.ifBlank { "♪" },
                            color = lineColor,
                            fontSize = if (lyrics.isSynced && isActive) 20.sp else 17.sp,
                            fontWeight = if (lyrics.isSynced && isActive) FontWeight.Bold else FontWeight.Medium,
                            lineHeight = 25.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = line.startMs != null) {
                                    line.startMs?.let { onSeekTo(it) }
                                }
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DraggableUpcomingQueueList(
    upcomingTracks: List<Track>,
    upcomingStartIndex: Int,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onPlayQueueIndex: (Int) -> Unit,
    onPlayNext: (Track) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onLongPressTrack: (Track) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalPanaColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val rowHeightPx = with(density) { 64.dp.toPx() }

    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragDeltaY by remember { mutableFloatStateOf(0f) }

    val latestTracks by rememberUpdatedState(upcomingTracks)
    val latestStartIndex by rememberUpdatedState(upcomingStartIndex)

    val keyedTracks = remember(upcomingTracks) {
        val seen = mutableMapOf<String, Int>()
        upcomingTracks.map { t ->
            val count = (seen[t.id] ?: 0) + 1
            seen[t.id] = count
            "${t.id}#$count" to t
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = bottomPadding)
    ) {
        itemsIndexed(keyedTracks, key = { _, pair -> pair.first }) { localIdx, (itemKey, qTrack) ->
            val realQueueIndex = upcomingStartIndex + localIdx
            val isDragging = draggingKey == itemKey
            val currentLocalIdx by rememberUpdatedState(localIdx)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(if (isDragging) 4f else 0f)
                    .graphicsLayer {
                        translationY = if (isDragging) dragDeltaY else 0f
                        scaleX = if (isDragging) 1.02f else 1f
                        scaleY = if (isDragging) 1.02f else 1f
                    }
                    .background(if (isDragging) colors.surface else Color.Transparent)
            ) {
                PanaInteractiveRow(
                    onClick = { onPlayQueueIndex(realQueueIndex) },
                    onLongClick = { onLongPressTrack(qTrack) },
                    swipeRight = SwipeActionSpec(stringResource(R.string.action_play_next), Icons.Rounded.QueuePlayNext, true) { onPlayNext(qTrack) },
                    swipeLeft = SwipeActionSpec(stringResource(R.string.action_remove), Icons.Rounded.DeleteOutline, false) { onRemoveFromQueue(realQueueIndex) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .padding(start = 20.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PanaArtwork(coverUrl = qTrack.coverUrl, size = 44.dp, cornerRadius = 8.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = qTrack.title,
                                color = colors.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = qTrack.artist,
                                color = colors.muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .pointerInput(itemKey) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggingKey = itemKey
                                            dragDeltaY = 0f
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragDeltaY += dragAmount.y
                                            val idx = currentLocalIdx
                                            val listSize = latestTracks.size
                                            if (dragDeltaY > rowHeightPx * 0.65f && idx < listSize - 1) {
                                                val fromReal = latestStartIndex + idx
                                                onMoveQueueItem(fromReal, fromReal + 1)
                                                dragDeltaY -= rowHeightPx
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (dragDeltaY < -rowHeightPx * 0.65f && idx > 0) {
                                                val fromReal = latestStartIndex + idx
                                                onMoveQueueItem(fromReal, fromReal - 1)
                                                dragDeltaY += rowHeightPx
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        },
                                        onDragEnd = {
                                            draggingKey = null
                                            dragDeltaY = 0f
                                        },
                                        onDragCancel = {
                                            draggingKey = null
                                            dragDeltaY = 0f
                                        }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DragHandle,
                                contentDescription = stringResource(R.string.cd_drag_reorder),
                                tint = if (isDragging) colors.accent else colors.muted.copy(alpha = 0.75f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
        }
    }
}

@Composable
private fun PanaScrubBar(
    positionMs: Long,
    durationMs: Long,
    onSeekTo: (Long) -> Unit
) {
    val colors = LocalPanaColors.current
    val safeDuration = durationMs.coerceAtLeast(1L)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }

    val displayedFraction = if (isDragging) dragFraction else (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val displayedPositionMs = if (isDragging) (dragFraction * safeDuration).toLong() else positionMs
    val remainingMs = (durationMs - displayedPositionMs).coerceAtLeast(0L)
    val trackHeight by animateDpAsState(targetValue = if (isDragging) 9.dp else 5.dp, animationSpec = tween(140), label = "scrub_h")

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(displayedFraction, 0f..1f)
                    setProgress { targetValue ->
                        onSeekTo((targetValue.coerceIn(0f, 1f) * safeDuration).toLong())
                        true
                    }
                }
                .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(safeDuration) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        onSeekTo((frac * safeDuration).toLong())
                    }
                }
                .pointerInput(safeDuration) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            dragFraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            onSeekTo((dragFraction * safeDuration).toLong())
                            isDragging = false
                        },
                        onDragCancel = { isDragging = false }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .clip(CircleShape)
                    .background(colors.text.copy(alpha = 0.22f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(displayedFraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (isDragging) colors.accent else colors.text.copy(alpha = 0.90f))
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatPlayerTime(displayedPositionMs),
                color = colors.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "-${formatPlayerTime(remainingMs)}",
                color = colors.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

private fun openSystemAudioOutputSwitcher(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val opened = runCatching {
            MediaRouter2.getInstance(context).showSystemOutputSwitcher()
        }.getOrDefault(false)
        if (opened) return
    }

    val broadcastSent = runCatching {
        context.sendBroadcast(
            Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG").apply {
                setPackage("com.android.systemui")
                putExtra("package_name", context.packageName)
            }
        )
        true
    }.getOrDefault(false)

    if (!broadcastSent) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

private fun formatPlayerTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
