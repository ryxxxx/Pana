package app.pana.mobile.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pana.core.model.Track
import app.pana.mobile.R
import app.pana.mobile.ui.theme.LocalPanaColors
import app.pana.mobile.viewmodel.PanaTab
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

data class SwipeActionSpec(
    val label: String,
    val icon: ImageVector,
    val tintAccent: Boolean = true,
    val onTrigger: () -> Unit
)

data class SheetActionItem(
    val label: String,
    val icon: ImageVector,
    val highlight: Boolean = false,
    val onClick: () -> Unit
)

data class RowActionMenu(
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val actions: List<SheetActionItem>
)

@Composable
fun PanaArtwork(
    coverUrl: String?,
    size: Dp,
    cornerRadius: Dp = 12.dp,
    modifier: Modifier = Modifier,
    onBitmapLoaded: ((Bitmap?) -> Unit)? = null
) {
    val colors = LocalPanaColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val context = LocalContext.current

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape),
        contentAlignment = Alignment.Center
    ) {
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(coverUrl)
                    .allowHardware(false)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { success ->
                    onBitmapLoaded?.invoke(runCatching { success.result.image.toBitmap() }.getOrNull())
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Rounded.Album,
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.size(size * 0.38f)
            )
        }
    }
}

@Composable
fun PanaTopHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = LocalPanaColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = if (onBack != null) 8.dp else 20.dp, end = 20.dp, top = 16.dp, bottom = 14.dp)
            .heightIn(min = 38.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = colors.text,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = title,
                color = colors.text,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
fun PanaSectionHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    val colors = LocalPanaColors.current
    Text(
        text = title,
        color = colors.text,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
        modifier = modifier
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PanaCarouselCard(
    title: String,
    subtitle: String,
    coverUrl: String?,
    isDownloaded: Boolean = false,
    isFavouritesTile: Boolean = false,
    badgeText: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val colors = LocalPanaColors.current
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .width(142.dp)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick?.let {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        it()
                    }
                }
            )
    ) {
        Box {
            if (isFavouritesTile) {
                Box(
                    modifier = Modifier
                        .size(142.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentSoft)
                        .border(1.dp, colors.accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(44.dp)
                    )
                }
            } else {
                PanaArtwork(coverUrl = coverUrl, size = 142.dp, cornerRadius = 12.dp)
            }
            if (isDownloaded) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colors.accent)
                )
            } else if (!badgeText.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.chrome.copy(alpha = 0.88f))
                        .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(badgeText, color = colors.text, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            color = colors.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = colors.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Unified interactive vertical list item used across Library, Playlists, Albums,
 * Search, and Queue with haptic threshold arming and TalkBack custom accessibility actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PanaInteractiveRow(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    swipeRight: SwipeActionSpec? = null,
    swipeLeft: SwipeActionSpec? = null,
    content: @Composable () -> Unit
) {
    val colors = LocalPanaColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val moreOptionsLabel = stringResource(R.string.cd_more_options)

    val armThresholdPx = with(density) { 96.dp.toPx() }
    val maxDragPx = with(density) { 132.dp.toPx() }

    val offsetX = remember { Animatable(0f) }
    var wasArmed by remember { mutableStateOf(false) }

    val currentOffset = offsetX.value
    val activeSpec = when {
        currentOffset > 4f -> swipeRight
        currentOffset < -4f -> swipeLeft
        else -> null
    }
    val isArmed = activeSpec != null && abs(currentOffset) >= armThresholdPx

    LaunchedEffect(isArmed) {
        if (isArmed && !wasArmed) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        wasArmed = isArmed
    }

    val revealBg by animateColorAsState(
        targetValue = when {
            activeSpec == null -> Color.Transparent
            isArmed -> if (activeSpec.tintAccent) colors.accentSoft else colors.surface
            else -> colors.chrome
        },
        animationSpec = tween(140),
        label = "swipe_bg"
    )
    val revealFg by animateColorAsState(
        targetValue = when {
            activeSpec == null -> Color.Transparent
            isArmed -> if (activeSpec.tintAccent) colors.accent else colors.text
            else -> colors.muted
        },
        animationSpec = tween(140),
        label = "swipe_fg"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (isArmed) 1.18f else 0.88f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "swipe_icon_scale"
    )

    val dragState = rememberDraggableState { delta ->
        scope.launch {
            val minBound = if (swipeLeft != null) -maxDragPx else 0f
            val maxBound = if (swipeRight != null) maxDragPx else 0f
            val resistedDelta = if (abs(offsetX.value) >= armThresholdPx) delta * 0.35f else delta
            val next = (offsetX.value + resistedDelta).coerceIn(minBound, maxBound)
            offsetX.snapTo(next)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(revealBg)
    ) {
        if (activeSpec != null) {
            val isRight = currentOffset > 0f
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (isRight) Arrangement.Start else Arrangement.End
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.scale(iconScale)
                ) {
                    if (isRight) {
                        Icon(activeSpec.icon, contentDescription = null, tint = revealFg, modifier = Modifier.size(18.dp))
                        Text(
                            text = activeSpec.label,
                            color = revealFg,
                            fontSize = 12.sp,
                            fontWeight = if (isArmed) FontWeight.SemiBold else FontWeight.Normal
                        )
                    } else {
                        Text(
                            text = activeSpec.label,
                            color = revealFg,
                            fontSize = 12.sp,
                            fontWeight = if (isArmed) FontWeight.SemiBold else FontWeight.Normal
                        )
                        Icon(activeSpec.icon, contentDescription = null, tint = revealFg, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .background(colors.bg)
                .semantics {
                    customActions = buildList {
                        swipeRight?.let { spec ->
                            add(CustomAccessibilityAction(spec.label) { spec.onTrigger(); true })
                        }
                        swipeLeft?.let { spec ->
                            add(CustomAccessibilityAction(spec.label) { spec.onTrigger(); true })
                        }
                        add(CustomAccessibilityAction(moreOptionsLabel) { onLongClick(); true })
                    }
                }
                .draggable(
                    state = dragState,
                    orientation = Orientation.Horizontal,
                    enabled = swipeLeft != null || swipeRight != null,
                    onDragStopped = {
                        val finalOffset = offsetX.value
                        val triggered = when {
                            finalOffset >= armThresholdPx -> swipeRight
                            finalOffset <= -armThresholdPx -> swipeLeft
                            else -> null
                        }
                        triggered?.onTrigger()
                        scope.launch {
                            offsetX.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMedium
                                )
                            )
                        }
                    }
                )
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                )
        ) {
            content()
        }
    }
}

@Composable
fun PanaActionSheet(
    menu: RowActionMenu?,
    onDismiss: () -> Unit
) {
    val colors = LocalPanaColors.current
    var lastMenu by remember { mutableStateOf<RowActionMenu?>(null) }
    if (menu != null) lastMenu = menu

    AnimatedVisibility(
        visible = menu != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg.copy(alpha = 0.72f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter
        ) {
            val shown = menu ?: lastMenu
            if (shown != null) {
                Surface(
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    color = colors.chrome,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateEnterExit(
                            enter = slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it },
                            exit = slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { it }
                        )
                        .clickable(enabled = false) {}
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 18.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PanaArtwork(coverUrl = shown.coverUrl, size = 44.dp, cornerRadius = 10.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(shown.title, color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (shown.subtitle.isNotBlank()) {
                                    Text(shown.subtitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        HorizontalDivider(color = colors.border, thickness = 1.dp)
                        Spacer(Modifier.height(6.dp))

                        shown.actions.forEach { action ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onDismiss()
                                        action.onClick()
                                    }
                                    .padding(vertical = 12.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Icon(
                                    imageVector = action.icon,
                                    contentDescription = null,
                                    tint = if (action.highlight) colors.accent else colors.text,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = action.label,
                                    color = if (action.highlight) colors.accent else colors.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Floating mini-player + floating pill-shaped round 3-tab navigation bar.
 */
@Composable
fun PanaFloatingBottomChrome(
    activeTab: PanaTab,
    currentTrack: Track?,
    isPlaying: Boolean,
    progressFraction: Float,
    onSelectTab: (PanaTab) -> Unit,
    onOpenNowPlaying: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onArtworkLoaded: (String, Bitmap?) -> Unit,
    miniArtAlpha: Float = 1f,
    onMiniArtBoundsChanged: ((Offset, Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalPanaColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val miniOffsetX = remember { Animatable(0f) }
    val skipThresholdPx = with(density) { 64.dp.toPx() }
    val maxMiniDragPx = with(density) { 96.dp.toPx() }
    var miniArmed by remember { mutableStateOf(false) }

    val isMiniArmed = abs(miniOffsetX.value) >= skipThresholdPx
    LaunchedEffect(isMiniArmed) {
        if (isMiniArmed && !miniArmed) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        miniArmed = isMiniArmed
    }

    val miniDragState = rememberDraggableState { delta ->
        scope.launch {
            val resisted = if (abs(miniOffsetX.value) >= skipThresholdPx) delta * 0.35f else delta
            miniOffsetX.snapTo((miniOffsetX.value + resisted).coerceIn(-maxMiniDragPx, maxMiniDragPx))
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (currentTrack != null) {
            Surface(
                onClick = onOpenNowPlaying,
                shape = RoundedCornerShape(16.dp),
                color = colors.chrome.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, if (isMiniArmed) colors.accent else colors.border),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(miniOffsetX.value.roundToInt(), 0) }
                    .draggable(
                        state = miniDragState,
                        orientation = Orientation.Horizontal,
                        onDragStopped = {
                            val finalOffset = miniOffsetX.value
                            scope.launch {
                                if (finalOffset <= -skipThresholdPx) {
                                    onSkipNext()
                                } else if (finalOffset >= skipThresholdPx) {
                                    onSkipPrevious()
                                }
                                miniOffsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                            }
                        }
                    )
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            PanaArtwork(
                                coverUrl = currentTrack.coverUrl,
                                size = 38.dp,
                                cornerRadius = 8.dp,
                                modifier = Modifier
                                    .onGloballyPositioned { coords ->
                                        onMiniArtBoundsChanged?.invoke(
                                            coords.positionInRoot(),
                                            coords.size.width.toFloat()
                                        )
                                    }
                                    .graphicsLayer { alpha = miniArtAlpha },
                                onBitmapLoaded = { bmp -> onArtworkLoaded(currentTrack.id, bmp) }
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(currentTrack.title, color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(currentTrack.artist, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        IconButton(onClick = onTogglePlay) {
                            Icon(
                                if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(R.string.cd_play_pause),
                                tint = colors.text
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(colors.border)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progressFraction.coerceIn(0f, 1f))
                                .height(2.dp)
                                .background(colors.accent)
                        )
                    }
                }
            }
        }

        Surface(
            shape = CircleShape,
            color = colors.chrome.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, colors.border),
            shadowElevation = 10.dp,
            modifier = Modifier.fillMaxWidth(0.88f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    Triple(PanaTab.HOME, stringResource(R.string.tab_home), Icons.Rounded.Home),
                    Triple(PanaTab.SEARCH, stringResource(R.string.tab_search), Icons.Rounded.Search),
                    Triple(PanaTab.LIBRARY, stringResource(R.string.tab_library), Icons.Rounded.LibraryMusic)
                ).forEach { (tab, label, icon) ->
                    val selected = activeTab == tab
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (selected) colors.accentSoft else Color.Transparent)
                            .clickable { onSelectTab(tab) }
                            .padding(vertical = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = if (selected) colors.accent else colors.muted,
                            modifier = Modifier.size(25.dp)
                        )
                        Text(
                            text = label,
                            color = if (selected) colors.accent else colors.muted,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
