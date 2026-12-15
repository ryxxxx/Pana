package app.pana.mobile.ui

import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.pana.core.model.Track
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
import kotlin.math.roundToInt

@Composable
fun NowPlayingOverlay(
    track: Track,
    queue: List<Track>,
    currentIndex: Int,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    positionMs: Long,
    durationMs: Long,
    onDismiss: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onPlayNext: (Track) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onLongPressTrack: (Track) -> Unit
) {
    val colors = LocalPanaColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var showQueue by remember { mutableStateOf(false) }

    // Android back inside Queue Mode morphs smoothly back to Artwork Mode first
    BackHandler(enabled = showQueue) {
        showQueue = false
    }

    // Coordinated morph progress: 0f = Artwork Mode, 1f = Queue Mode (A.2)
    val morph by animateFloatAsState(
        targetValue = if (showQueue) 1f else 0f,
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "player_queue_morph"
    )

    // Swipe-down-to-dismiss gesture on artwork/header
    val dragOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val dismissDragState = rememberDraggableState { delta ->
        scope.launch {
            dragOffsetY.snapTo((dragOffsetY.value + delta).coerceAtLeast(0f))
        }
    }

    // Upgrade Jellyfin artwork resolution for crisp large Now Playing display
    val highResCoverUrl = remember(track.coverUrl) {
        track.coverUrl?.replace("maxWidth=500", "maxWidth=1000")
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val artworkModeAlpha = (1f - morph * 1.9f).coerceIn(0f, 1f)
    val queueModeAlpha = ((morph - 0.25f) / 0.75f).coerceIn(0f, 1f)
    val compactHeaderAlpha = ((morph - 0.40f) / 0.60f).coerceIn(0f, 1f)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dragOffsetY.value.roundToInt()) }
            .background(colors.bg)
    ) {
        val screenWidthDp = maxWidth
        val screenHeightDp = maxHeight

        // Artwork geometry: morphs smoothly from centered rounded square -> top-left 52dp cover
        val expandedArtSize = (screenWidthDp - 64.dp).coerceIn(240.dp, 304.dp)
        val compactArtSize = 52.dp
        val currentArtSize = lerp(expandedArtSize, compactArtSize, morph)

        val expandedArtX = (screenWidthDp - expandedArtSize) / 2f
        val compactArtX = 20.dp
        val currentArtX = lerp(expandedArtX, compactArtX, morph)

        val expandedArtY = statusTop + 56.dp
        val compactArtY = statusTop + 26.dp
        val currentArtY = lerp(expandedArtY, compactArtY, morph)

        val currentArtCorner = lerp(18.dp, 10.dp, morph)

        // 1. Soft radial accent bleed melting outward from behind the artwork into pure #000000
        if (artworkModeAlpha > 0.01f) {
            val centerXPx = with(density) { (screenWidthDp / 2f).toPx() }
            val centerYPx = with(density) { (expandedArtY + expandedArtSize * 0.52f).toPx() }
            val glowRadiusPx = with(density) { (screenWidthDp * 0.92f).toPx() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(artworkModeAlpha)
                    .background(
                        Brush.radialGradient(
                            0.0f to colors.accent.copy(alpha = 0.36f),
                            0.42f to colors.accent.copy(alpha = 0.16f),
                            0.74f to colors.accent.copy(alpha = 0.04f),
                            1.0f to Color.Transparent,
                            center = Offset(centerXPx, centerYPx),
                            radius = glowRadiusPx
                        )
                    )
            )
        }

        // 2. Top drag handle pill (pure minimal affordance)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .draggable(
                    state = dismissDragState,
                    orientation = Orientation.Vertical,
                    onDragStopped = {
                        scope.launch {
                            if (dragOffsetY.value >= dismissThresholdPx) {
                                if (showQueue) showQueue = false else onDismiss()
                            }
                            dragOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                )
                .padding(top = 10.dp, bottom = 10.dp),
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

        // 3. Artwork Mode Deck (Title/Artist, Scrub Bar, Transport, Bottom Output & Queue on pure #000000)
        if (artworkModeAlpha > 0.01f) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = artworkModeAlpha
                        translationY = morph * 48f
                    }
                    .draggable(
                        state = dismissDragState,
                        orientation = Orientation.Vertical,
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
                // Title (taps to Album) & Artist (taps to Artist) — no horizontal 3-dot menu
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = track.title,
                        color = colors.text,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(enabled = !track.albumId.isNullOrBlank()) {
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
                        modifier = Modifier.clickable(enabled = track.artist.isNotBlank()) {
                            onOpenArtist(track.artist)
                        }
                    )
                }

                Spacer(Modifier.height(22.dp))

                // Sleek scrubbable progress bar + elapsed / remaining timestamps
                PanaScrubBar(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onSeekTo = onSeekTo
                )

                Spacer(Modifier.height(22.dp))

                // Hero centered transport controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onPrev, modifier = Modifier.size(56.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.FastRewind,
                            contentDescription = stringResource(R.string.cd_previous),
                            tint = colors.text,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                    IconButton(onClick = onTogglePlay, modifier = Modifier.size(72.dp)) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.cd_play_pause),
                            tint = colors.text,
                            modifier = Modifier.size(54.dp)
                        )
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(56.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.FastForward,
                            contentDescription = stringResource(R.string.cd_next),
                            tint = colors.text,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }

                Spacer(Modifier.height(26.dp))

                // Output (left) and Queue (right) directly on pure #000000 (Artwork Mode only!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { openSystemAudioOutputSwitcher(context) },
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SpeakerGroup,
                            contentDescription = stringResource(R.string.cd_audio_output),
                            tint = colors.text.copy(alpha = 0.78f),
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    Box(contentAlignment = Alignment.Center) {
                        IconButton(
                            onClick = { showQueue = true },
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = stringResource(R.string.np_queue),
                                tint = colors.text.copy(alpha = 0.78f),
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        if (shuffleEnabled) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 10.dp, end = 10.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(colors.accent)
                            )
                        }
                    }
                }
            }
        }

        // 4. Queue Mode Layer (Compact Top Header + Up Next + Borderless Shuffle + Edge-to-Edge Upcoming List)
        if (queueModeAlpha > 0.01f) {
            val upcomingStartIndex = (currentIndex + 1).coerceAtLeast(0)
            val upcomingTracks = remember(queue, upcomingStartIndex) {
                if (upcomingStartIndex < queue.size) queue.subList(upcomingStartIndex, queue.size)
                else emptyList()
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = queueModeAlpha
                        translationY = (1f - morph) * 56f
                    }
                    .padding(top = compactArtY)
            ) {
                // Compact Top Now Playing Header (tapping anywhere on the text/cover morphs back to Artwork!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(compactArtSize)
                        .clickable { showQueue = false }
                        .padding(start = compactArtX + compactArtSize + 12.dp, end = 14.dp)
                        .alpha(compactHeaderAlpha),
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
                    IconButton(onClick = onTogglePlay) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.cd_play_pause),
                            tint = colors.text,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Up Next + Single Borderless Shuffle Toggle (Repeat removed)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PanaSectionHeader(stringResource(R.string.np_up_next))
                    Box(contentAlignment = Alignment.Center) {
                        IconButton(
                            onClick = onToggleShuffle,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = stringResource(R.string.cd_shuffle),
                                tint = if (shuffleEnabled) colors.accent else colors.muted,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        if (shuffleEnabled) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 4.dp)
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(colors.accent)
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))

                // Upcoming-Only Reorderable Queue (scrolls edge-to-edge behind OS nav bar, zero bottom bar!)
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

        // 5. Shared Morphing Rounded Artwork Card (always rendered on top during morph!)
        Box(
            modifier = Modifier
                .offset(x = currentArtX, y = currentArtY)
                .size(currentArtSize)
                .shadow(
                    elevation = lerp(24.dp, 4.dp, morph),
                    shape = RoundedCornerShape(currentArtCorner),
                    ambientColor = colors.accent.copy(alpha = 0.45f),
                    spotColor = colors.accent.copy(alpha = 0.45f)
                )
                .clip(RoundedCornerShape(currentArtCorner))
                .background(colors.surface)
                .border(
                    width = 1.dp,
                    color = colors.text.copy(alpha = lerp(0.10f, 0.06f, morph)),
                    shape = RoundedCornerShape(currentArtCorner)
                )
                .clickable(enabled = showQueue) { showQueue = false }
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
                        fontSize = if (showQueue) 20.sp else 72.sp,
                        fontWeight = FontWeight.Bold
                    )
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

    // Assign stable per-occurrence keys so dragging doesn't cancel pointerInput mid-swap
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
                        // Touch drag handle for smooth vertical reordering across swaps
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
                .height(22.dp)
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
            context.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

private fun lerp(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

private fun formatPlayerTime(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
