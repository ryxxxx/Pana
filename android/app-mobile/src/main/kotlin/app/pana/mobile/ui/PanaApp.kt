package app.pana.mobile.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.pana.core.model.AcquisitionJob
import app.pana.core.model.AcquisitionState
import app.pana.core.model.CollectionKind
import app.pana.core.model.ImportedPlaylistPreview
import app.pana.core.model.MusicCollection
import app.pana.core.model.OfflineDownloadMode
import app.pana.core.model.SMART_FAVOURITES_PLAYLIST_ID
import app.pana.core.model.Track
import app.pana.core.network.PanaApiClient
import app.pana.mobile.R
import app.pana.mobile.ui.components.PanaActionSheet
import app.pana.mobile.ui.components.PanaArtwork
import app.pana.mobile.ui.components.PanaCarouselCard
import app.pana.mobile.ui.components.PanaFloatingBottomChrome
import app.pana.mobile.ui.components.PanaInteractiveRow
import app.pana.mobile.ui.components.PanaSectionHeader
import app.pana.mobile.ui.components.RowActionMenu
import app.pana.mobile.ui.components.SheetActionItem
import app.pana.mobile.ui.components.SwipeActionSpec
import app.pana.mobile.ui.theme.LocalPanaColors
import app.pana.mobile.ui.theme.PanaTheme
import app.pana.mobile.viewmodel.ArtistDetailUiState
import app.pana.mobile.viewmodel.AuthMethod
import app.pana.mobile.viewmodel.LibrarySortMode
import app.pana.mobile.viewmodel.OnboardingStep
import app.pana.mobile.viewmodel.OnboardingUiState
import app.pana.mobile.viewmodel.PanaTab
import app.pana.mobile.viewmodel.PanaUiState
import app.pana.mobile.viewmodel.PanaViewModel
import app.pana.mobile.viewmodel.ServerDeleteTarget
import app.pana.mobile.viewmodel.SleepTimerMode
import java.util.Locale

@Composable
fun PanaApp(viewModel: PanaViewModel) {
    val state by viewModel.uiState.collectAsState()
    var showNowPlaying by remember { mutableStateOf(false) }
    var nowPlayingOpenFraction by remember { mutableFloatStateOf(0f) }
    var miniArtOriginInRoot by remember { mutableStateOf<Offset?>(null) }
    var miniArtSizePx by remember { mutableStateOf<Float?>(null) }
    var activeActionMenu by remember { mutableStateOf<RowActionMenu?>(null) }
    var pendingExportHandler by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    val exportFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val handler = pendingExportHandler
        pendingExportHandler = null
        if (treeUri != null && handler != null) {
            handler(treeUri)
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.snackbarMessage) {
        state.snackbarMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    PanaTheme(dynamicAccent = state.currentAccent) {
        val colors = LocalPanaColors.current

        if (state.session == null) {
            BackHandler(enabled = state.onboarding.step == OnboardingStep.AUTH) {
                viewModel.backToServerUrlStep()
            }
            OnboardingLandingScreen(
                onboarding = state.onboarding,
                onServerUrlChanged = viewModel::onServerUrlChanged,
                onProbeServerNow = viewModel::probeServerNow,
                onContinueToAuth = viewModel::proceedToAuthStep,
                onBackToServer = viewModel::backToServerUrlStep,
                onSwitchAuthMethod = viewModel::switchAuthMethod,
                onRefreshQuickConnect = viewModel::startQuickConnect,
                onLoginWithPassword = viewModel::loginWithPassword
            )
            return@PanaTheme
        }

        val canHandleBack = state.pendingServerDelete != null ||
            state.pendingStorageLimitChange != null ||
            state.showSignOutConfirm ||
            activeActionMenu != null ||
            state.editionPicker != null ||
            state.candidatePicker != null ||
            state.showSleepTimerSheet ||
            state.playlistPendingEdit != null ||
            state.trackPendingPlaylistAdd != null ||
            state.showActivitySheet ||
            state.incomingShareUrl != null ||
            showNowPlaying ||
            state.canNavigateBack

        BackHandler(enabled = canHandleBack) {
            when {
                state.pendingServerDelete != null -> viewModel.dismissDeleteFromServer()
                state.pendingStorageLimitChange != null -> viewModel.dismissStorageLimitChange()
                state.showSignOutConfirm -> viewModel.dismissSignOut()
                activeActionMenu != null -> activeActionMenu = null
                state.editionPicker != null -> viewModel.dismissAlbumEditionsPicker()
                state.candidatePicker != null -> viewModel.dismissCandidatePicker()
                state.showSleepTimerSheet -> viewModel.openSleepTimerSheet(false)
                state.playlistPendingEdit != null -> viewModel.dismissEditPlaylistSheet()
                state.trackPendingPlaylistAdd != null -> viewModel.dismissAddToPlaylistSheet()
                state.showActivitySheet -> viewModel.openActivitySheet(false)
                state.incomingShareUrl != null -> viewModel.dismissShareImport()
                showNowPlaying -> showNowPlaying = false
                else -> viewModel.navigateBack()
            }
        }

        val ctx = LocalContext.current
        val panaConnect = state.session?.panaConnectAvailable == true

        val requestExportToFolder: ((Uri) -> Unit) -> Unit = { onPicked ->
            if (state.exportProgress != null) {
                viewModel.notifyExportInProgress()
            } else {
                pendingExportHandler = onPicked
                exportFolderLauncher.launch(viewModel.lastExportTreeUri())
            }
        }

        val navigateToArtists: (List<String>, String, String?) -> Unit = { artistsList, subtitleText, cover ->
            val distinct = artistsList
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
            when {
                distinct.size == 1 -> {
                    showNowPlaying = false
                    viewModel.openArtist(distinct.first())
                }
                distinct.size > 1 -> {
                    activeActionMenu = RowActionMenu(
                        title = ctx.getString(R.string.artists_picker_title),
                        subtitle = subtitleText,
                        coverUrl = cover,
                        actions = distinct.map { artistName ->
                            SheetActionItem(
                                label = artistName,
                                icon = Icons.Rounded.Person
                            ) {
                                showNowPlaying = false
                                viewModel.openArtist(artistName)
                            }
                        }
                    )
                }
            }
        }

        val openCollectionMenu: (MusicCollection) -> Unit = { col ->
            val isSmartFav = col.id == SMART_FAVOURITES_PLAYLIST_ID
            activeActionMenu = RowActionMenu(
                title = col.title,
                subtitle = col.subtitle,
                coverUrl = col.coverUrl,
                actions = buildList {
                    if (col.ownedTrackCount > 0) {
                        add(SheetActionItem(ctx.getString(R.string.action_play), Icons.Rounded.PlayArrow, highlight = true) { viewModel.playCollection(col) })
                        add(SheetActionItem(ctx.getString(R.string.action_add_to_queue), Icons.AutoMirrored.Rounded.PlaylistAdd) { viewModel.enqueueCollection(col) })
                        if (!isSmartFav && !col.id.startsWith("imp_") && !col.id.startsWith("ext_")) {
                            add(SheetActionItem(ctx.getString(R.string.action_start_radio), Icons.Rounded.Radio) {
                                viewModel.startInstantRadio(col.id, col.title)
                            })
                        }
                        if (!isSmartFav) {
                            add(
                                SheetActionItem(
                                    label = ctx.getString(if (col.isExplicitlyDownloaded) R.string.action_remove_download else R.string.action_download_offline),
                                    icon = if (col.isExplicitlyDownloaded) Icons.Rounded.CloudDone else Icons.Rounded.Download,
                                    highlight = col.isExplicitlyDownloaded
                                ) { viewModel.toggleExplicitCollectionDownload(col.id) }
                            )
                            add(
                                SheetActionItem(
                                    label = ctx.getString(if (col.isFavorite) R.string.action_unfavourite else R.string.action_favourite),
                                    icon = if (col.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    highlight = col.isFavorite
                                ) { viewModel.toggleFavoriteCollection(col.id) }
                            )
                            add(
                                SheetActionItem(
                                    label = ctx.getString(if (col.isPinned) R.string.action_unpin_from_top else R.string.action_pin_to_top),
                                    icon = Icons.Rounded.PushPin
                                ) { viewModel.togglePinCollection(col.id) }
                            )
                        }
                        add(
                            SheetActionItem(
                                label = ctx.getString(R.string.action_export_to_storage),
                                icon = Icons.AutoMirrored.Rounded.DriveFileMove
                            ) {
                                requestExportToFolder { uri ->
                                    viewModel.exportCollectionToExternalStorage(uri, col)
                                }
                            }
                        )
                        if (col.kind == CollectionKind.PLAYLIST && !isSmartFav && !col.id.startsWith("imp_")) {
                            add(
                                SheetActionItem(
                                    label = ctx.getString(R.string.action_edit_playlist),
                                    icon = Icons.Rounded.Edit
                                ) { viewModel.openEditPlaylistSheet(col) }
                            )
                        }
                    }
                    if (col.kind == CollectionKind.ALBUM && col.missingTrackCount > 0 && col.ownedTrackCount > 0) {
                        add(
                            SheetActionItem(
                                label = ctx.getString(if (state.hideUnavailableTracks) R.string.detail_show_missing else R.string.detail_hide_missing),
                                icon = if (state.hideUnavailableTracks) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff
                            ) { viewModel.toggleHideUnavailable() }
                        )
                    }
                    if (!col.artist.isNullOrBlank()) {
                        add(SheetActionItem(ctx.getString(R.string.action_go_to_artist), Icons.Rounded.Person) {
                            navigateToArtists(PanaApiClient.splitArtistsList(col.artist!!), col.title, col.coverUrl)
                        })
                    }
                    if (panaConnect && col.kind == CollectionKind.ALBUM) {
                        if (col.missingTrackCount > 0 || col.ownedTrackCount == 0) {
                            add(
                                SheetActionItem(
                                    label = ctx.getString(R.string.action_request_album),
                                    icon = Icons.Rounded.Download,
                                    highlight = true
                                ) { viewModel.requestFullAlbum(col) }
                            )
                            add(
                                SheetActionItem(
                                    label = ctx.getString(R.string.action_choose_soulseek_source),
                                    icon = Icons.AutoMirrored.Rounded.ManageSearch
                                ) { viewModel.openAlbumSoulseekPicker(col) }
                            )
                        }
                        add(
                            SheetActionItem(
                                label = ctx.getString(R.string.action_choose_album_edition),
                                icon = Icons.AutoMirrored.Rounded.LibraryBooks
                            ) { viewModel.openAlbumEditionsPicker(col) }
                        )
                    }
                    if (state.session?.isAdmin == true && col.ownedTrackCount > 0 && !isSmartFav && !col.id.startsWith("imp_") && !col.id.startsWith("ext_")) {
                        if (panaConnect && col.kind == CollectionKind.ALBUM) {
                            add(
                                SheetActionItem(
                                    label = ctx.getString(R.string.action_refresh_tracklist),
                                    icon = Icons.Rounded.Refresh
                                ) { viewModel.refreshAlbumTracklistCache(col) }
                            )
                        }
                        add(
                            SheetActionItem(
                                label = ctx.getString(R.string.action_delete_from_server),
                                icon = Icons.Rounded.DeleteOutline
                            ) { viewModel.requestDeleteFromServer(ServerDeleteTarget(col.id, col.title, isCollection = true)) }
                        )
                    }
                }
            )
        }

        val openTrackMenu: (Track, MusicCollection?, Boolean) -> Unit = { track, parentCollection, fromNowPlaying ->
            activeActionMenu = RowActionMenu(
                title = track.title,
                subtitle = "${track.artist} — ${track.albumTitle}".trim(' ', '—'),
                coverUrl = track.coverUrl ?: parentCollection?.coverUrl,
                actions = buildList {
                    if (track.isAvailableOnJellyfin) {
                        if (!fromNowPlaying) {
                            add(SheetActionItem(ctx.getString(R.string.action_play_now), Icons.Rounded.PlayArrow, highlight = true) { viewModel.playSingleTrack(track) })
                            add(SheetActionItem(ctx.getString(R.string.action_play_next), Icons.Rounded.QueuePlayNext) { viewModel.playTrackNext(track) })
                            add(SheetActionItem(ctx.getString(R.string.action_add_to_queue), Icons.AutoMirrored.Rounded.PlaylistAdd) { viewModel.addTrackToQueue(track) })
                        }
                        add(
                            SheetActionItem(
                                label = ctx.getString(if (track.isFavorite) R.string.action_unfavourite else R.string.action_favourite),
                                icon = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                highlight = track.isFavorite
                            ) { viewModel.toggleFavoriteTrack(track) }
                        )
                        add(SheetActionItem(ctx.getString(R.string.action_add_to_playlist), Icons.AutoMirrored.Rounded.QueueMusic) { viewModel.openAddToPlaylistSheet(track) })
                        if (!track.id.startsWith("ext_") && !track.id.startsWith("imp_")) {
                            add(SheetActionItem(ctx.getString(R.string.action_start_radio), Icons.Rounded.Radio) {
                                viewModel.startInstantRadio(track.id, track.title)
                            })
                        }
                        if (fromNowPlaying) {
                            val sleepLabel = when (state.sleepTimerMode) {
                                SleepTimerMode.OFF -> ctx.getString(R.string.action_sleep_timer)
                                SleepTimerMode.END_OF_TRACK -> ctx.getString(R.string.action_sleep_timer_active, ctx.getString(R.string.sleep_timer_end_track))
                                else -> {
                                    val mins = (state.sleepTimerRemainingSec + 59) / 60
                                    ctx.getString(R.string.action_sleep_timer_active, "${mins}m")
                                }
                            }
                            add(
                                SheetActionItem(
                                    label = sleepLabel,
                                    icon = Icons.Rounded.Bedtime,
                                    highlight = state.sleepTimerMode != SleepTimerMode.OFF
                                ) { viewModel.openSleepTimerSheet(true) }
                            )
                        }
                        if (parentCollection?.kind == CollectionKind.PLAYLIST && parentCollection.id != SMART_FAVOURITES_PLAYLIST_ID && !parentCollection.id.startsWith("imp_") && !track.playlistItemId.isNullOrBlank()) {
                            add(SheetActionItem(ctx.getString(R.string.action_remove_from_playlist), Icons.Rounded.DeleteOutline) {
                                viewModel.removeTrackFromPlaylist(parentCollection.id, track)
                            })
                        }
                        add(
                            SheetActionItem(
                                label = ctx.getString(R.string.action_export_to_storage),
                                icon = Icons.AutoMirrored.Rounded.DriveFileMove
                            ) {
                                requestExportToFolder { uri ->
                                    viewModel.exportTrackToExternalStorage(uri, track)
                                }
                            }
                        )
                    } else if (!track.localFilePath.isNullOrBlank()) {
                        add(
                            SheetActionItem(
                                label = ctx.getString(R.string.action_export_to_storage),
                                icon = Icons.AutoMirrored.Rounded.DriveFileMove
                            ) {
                                requestExportToFolder { uri ->
                                    viewModel.exportTrackToExternalStorage(uri, track)
                                }
                            }
                        )
                    } else if (panaConnect) {
                        add(SheetActionItem(ctx.getString(R.string.action_request_song), Icons.Rounded.Download, highlight = true) { viewModel.requestMissingTrack(track) })
                        add(SheetActionItem(ctx.getString(R.string.action_choose_soulseek_source), Icons.AutoMirrored.Rounded.ManageSearch) { viewModel.openTrackSoulseekPicker(track) })
                        if (parentCollection != null && parentCollection.kind == CollectionKind.ALBUM) {
                            add(SheetActionItem(ctx.getString(R.string.action_request_full_album), Icons.AutoMirrored.Rounded.PlaylistAdd) { viewModel.requestFullAlbum(parentCollection) })
                        }
                    }
                    val creditedArtists = track.allArtists
                    if (creditedArtists.isNotEmpty()) {
                        add(SheetActionItem(ctx.getString(R.string.action_go_to_artist), Icons.Rounded.Person) {
                            navigateToArtists(
                                creditedArtists,
                                track.title,
                                track.coverUrl ?: parentCollection?.coverUrl
                            )
                        })
                    }
                    val targetAlbumId = track.albumId
                    if (!targetAlbumId.isNullOrBlank()) {
                        add(SheetActionItem(ctx.getString(R.string.action_go_to_album), Icons.Rounded.Album) {
                            showNowPlaying = false
                            viewModel.openCollection(targetAlbumId)
                        })
                    }
                    if (state.session?.isAdmin == true && track.isAvailableOnJellyfin && !track.id.startsWith("ext_")) {
                        add(
                            SheetActionItem(
                                label = ctx.getString(R.string.action_delete_from_server),
                                icon = Icons.Rounded.DeleteOutline
                            ) {
                                viewModel.requestDeleteFromServer(ServerDeleteTarget(track.id, track.title, isCollection = false))
                            }
                        )
                    }
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {
                val activeCollection = state.collections.firstOrNull { it.id == state.selectedCollectionId }
                    ?: state.recentlyPlayedAlbums.firstOrNull { it.id == state.selectedCollectionId }
                    ?: state.previewRemoteAlbum?.takeIf { it.id == state.selectedCollectionId }
                var lastDetailCollection by remember { mutableStateOf<MusicCollection?>(null) }
                if (activeCollection != null) lastDetailCollection = activeCollection

                val activeArtist = if (state.selectedArtistName != null) state.artistDetail else null
                var lastArtistDetail by remember { mutableStateOf<ArtistDetailUiState?>(null) }
                if (activeArtist != null) lastArtistDetail = activeArtist

                val hasOverlayOpen = activeCollection != null || activeArtist != null || state.showSettings
                val saveableHolder = rememberSaveableStateHolder()
                val navBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val listBottomPadding = (if (state.playback.currentTrack != null) 148.dp else 88.dp) + navBottomInset

                val parentScale by animateFloatAsState(
                    targetValue = if (hasOverlayOpen) 0.96f else 1f,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    label = "parent_scale"
                )
                val parentDimAlpha by animateFloatAsState(
                    targetValue = if (hasOverlayOpen) 0.35f else 0f,
                    animationSpec = tween(220),
                    label = "parent_dim"
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = parentScale
                            scaleY = parentScale
                        }
                ) {
                    val userInitial = state.session?.username?.firstOrNull()?.uppercaseChar()?.toString() ?: "U"

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.bg)
                    ) {
                        PanaStationaryTabHeader(
                            activeTab = state.activeTab,
                            userInitial = userInitial,
                            activeJobsCount = state.activeJobs.size,
                            onOpenActivitySheet = { viewModel.openActivitySheet(true) },
                            onOpenSettings = { viewModel.openSettings(true) }
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            var zCounter by remember { mutableFloatStateOf(1f) }
                            AnimatedContent(
                                targetState = state.activeTab,
                                transitionSpec = {
                                    zCounter += 1f
                                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                                    val enter = fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                                        slideInHorizontally(tween(170, easing = FastOutSlowInEasing)) { dir * (it / 20) }
                                    val exit = fadeOut(tween(durationMillis = 1, delayMillis = 170))
                                    ContentTransform(
                                        targetContentEnter = enter,
                                        initialContentExit = exit,
                                        targetContentZIndex = zCounter
                                    )
                                },
                                label = "pana_tab_glide"
                            ) { tab ->
                                saveableHolder.SaveableStateProvider(key = tab.name) {
                                    Box(modifier = Modifier.fillMaxSize().background(colors.bg)) {
                                        when (tab) {
                                            PanaTab.HOME -> HomeScreen(
                                                state = state,
                                                bottomPadding = listBottomPadding,
                                                onRefresh = viewModel::refreshLibraryNow,
                                                onOpenCollection = { col -> viewModel.openCollection(col.id, col) },
                                                onOpenRemoteAlbum = viewModel::openRemoteAlbum,
                                                onLongPressCollection = openCollectionMenu
                                            )

                                            PanaTab.SEARCH -> SearchScreen(
                                                state = state,
                                                bottomPadding = listBottomPadding,
                                                onQueryChanged = viewModel::onSearchQueryChanged,
                                                onRecordSearch = viewModel::recordSearchQuery,
                                                onRemoveRecentSearch = viewModel::removeRecentSearch,
                                                onClearRecentSearches = viewModel::clearRecentSearches,
                                                onOpenArtist = viewModel::openArtist,
                                                onOpenCollection = { col -> viewModel.openCollection(col.id, col) },
                                                onOpenRemoteAlbum = viewModel::openRemoteAlbum,
                                                onEnqueueCollection = viewModel::enqueueCollection,
                                                onTogglePinCollection = viewModel::togglePinCollection,
                                                onPlayLocalTrack = viewModel::playSingleTrack,
                                                onPlayNext = viewModel::playTrackNext,
                                                onAddToQueue = viewModel::addTrackToQueue,
                                                onRequestRemoteTrack = viewModel::requestMissingTrack,
                                                onLongPressTrack = { track -> openTrackMenu(track, null, false) },
                                                onLongPressAlbum = openCollectionMenu
                                            )

                                            PanaTab.LIBRARY -> LibraryScreen(
                                                state = state,
                                                bottomPadding = listBottomPadding,
                                                onRefresh = viewModel::refreshLibraryNow,
                                                onCycleSort = viewModel::cycleLibrarySortMode,
                                                onOpenCollection = viewModel::openCollection,
                                                onEnqueueCollection = viewModel::enqueueCollection,
                                                onTogglePinCollection = viewModel::togglePinCollection,
                                                onRefreshRequests = viewModel::refreshAcquisitionJobs,
                                                onRetryJob = viewModel::retryFailedJob,
                                                onCancelOrDismissJob = viewModel::cancelOrDismissJob,
                                                onClearFinishedJobs = viewModel::clearFinishedJobs,
                                                onLongPressCollection = openCollectionMenu
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (parentDimAlpha > 0.01f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.bg.copy(alpha = parentDimAlpha))
                        )
                    }
                }

                val zZoomEnter = scaleIn(tween(210, easing = FastOutSlowInEasing), initialScale = 0.94f) + fadeIn(tween(190))
                val zZoomExit = scaleOut(tween(180, easing = FastOutSlowInEasing), targetScale = 0.95f) + fadeOut(tween(160))

                // Artist screen overlay
                AnimatedVisibility(
                    visible = activeArtist != null,
                    enter = zZoomEnter,
                    exit = zZoomExit,
                    modifier = Modifier.fillMaxSize().zIndex(2.5f)
                ) {
                    val artistToShow = activeArtist ?: lastArtistDetail
                    if (artistToShow != null) {
                        ArtistScreen(
                            detail = artistToShow,
                            activeJobs = state.activeJobs,
                            panaConnectAvailable = panaConnect,
                            bottomPadding = listBottomPadding,
                            onBack = { viewModel.navigateBack() },
                            onPlayAll = { tracks -> viewModel.playTracksList(tracks) },
                            onStartRadio = viewModel::startInstantRadio,
                            onPlayTrack = viewModel::playSingleTrack,
                            onPlayNext = viewModel::playTrackNext,
                            onAddToQueue = viewModel::addTrackToQueue,
                            onOpenOwnedAlbum = viewModel::openCollection,
                            onOpenRemoteAlbum = viewModel::openRemoteAlbum,
                            onRequestTrack = viewModel::requestMissingTrack,
                            onLongPressAlbum = openCollectionMenu,
                            onLongPressTrack = { track -> openTrackMenu(track, null, false) }
                        )
                    }
                }

                // Collection detail overlay
                AnimatedVisibility(
                    visible = activeCollection != null,
                    enter = zZoomEnter,
                    exit = zZoomExit,
                    modifier = Modifier.fillMaxSize().zIndex(3f)
                ) {
                    val colToShow = activeCollection ?: lastDetailCollection
                    if (colToShow != null) {
                        Box(modifier = Modifier.fillMaxSize().background(colors.bg)) {
                            PartialAlbumScreen(
                                collection = colToShow,
                                currentTrackId = state.playback.currentTrack?.id,
                                activeJobs = state.activeJobs,
                                cachedCount = state.cachedTrackCountByCollection[colToShow.id] ?: 0,
                                downloadMode = state.offlineConfig.downloadMode,
                                panaConnectAvailable = panaConnect,
                                hideUnavailableTracks = state.hideUnavailableTracks,
                                isOfflineSyncRunning = state.isOfflineSyncRunning,
                                isLoadingRemoteAlbum = state.isLoadingRemoteAlbum && colToShow.id == state.previewRemoteAlbum?.id,
                                bottomPadding = listBottomPadding,
                                onBack = { viewModel.navigateBack() },
                                onOpenMenu = { openCollectionMenu(colToShow) },
                                onOpenArtist = { artist ->
                                    navigateToArtists(
                                        PanaApiClient.splitArtistsList(artist),
                                        colToShow.title,
                                        colToShow.coverUrl
                                    )
                                },
                                onPlayCollection = { viewModel.playCollection(colToShow) },
                                onPlayShuffled = { viewModel.playCollectionShuffled(colToShow) },
                                onPlayTrack = { track -> viewModel.playCollection(colToShow, track.id) },
                                onPlayNext = viewModel::playTrackNext,
                                onAddToQueue = viewModel::addTrackToQueue,
                                onDownloadAction = { viewModel.toggleExplicitCollectionDownload(colToShow.id) },
                                onRequestFullAlbum = { viewModel.requestFullAlbum(colToShow) },
                                onRequestSingleTrack = viewModel::requestMissingTrack,
                                onLongPressTrack = { track -> openTrackMenu(track, colToShow, false) }
                            )
                        }
                    }
                }

                // Settings overlay
                AnimatedVisibility(
                    visible = state.showSettings,
                    enter = zZoomEnter,
                    exit = zZoomExit,
                    modifier = Modifier.fillMaxSize().zIndex(4f)
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(colors.bg)) {
                        SettingsScreen(
                            state = state,
                            onBack = { viewModel.openSettings(false) },
                            onUpdateOfflineConfig = viewModel::updateOfflineConfig,
                            onCommitStorageLimitGb = viewModel::requestStorageLimitChange,
                            onConfirmStorageLimitChange = viewModel::confirmStorageLimitChange,
                            onDismissStorageLimitChange = viewModel::dismissStorageLimitChange,
                            onUpdateServerAudioSettings = viewModel::updateServerAudioSettings,
                            onTriggerOfflineSyncNow = viewModel::triggerOfflineSyncNow,
                            onOpenManualImport = viewModel::openManualPlaylistImport,
                            onRequestSignOut = viewModel::requestSignOut
                        )
                    }
                }
            }

            if (!state.showSettings) {
                PanaFloatingBottomChrome(
                    activeTab = state.activeTab,
                    currentTrack = state.playback.currentTrack,
                    isPlaying = state.playback.isPlaying,
                    progressFraction = state.playback.progressFraction,
                    onSelectTab = viewModel::selectTab,
                    onOpenNowPlaying = { showNowPlaying = true },
                    onTogglePlay = viewModel::togglePlayPause,
                    onSkipNext = viewModel::skipNext,
                    onSkipPrevious = viewModel::skipPrevious,
                    onArtworkLoaded = viewModel::onArtworkBitmapLoaded,
                    miniArtAlpha = if (nowPlayingOpenFraction > 0.005f) 0f else 1f,
                    onMiniArtBoundsChanged = { origin, sizePx ->
                        miniArtOriginInRoot = origin
                        miniArtSizePx = sizePx
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                    .zIndex(9f)
            )

            AnimatedVisibility(
                visible = state.exportProgress != null,
                enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { -it },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(160)) { -it },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 10.dp, start = 16.dp, end = 16.dp)
                    .zIndex(8.5f)
            ) {
                state.exportProgress?.let { prog ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.chrome,
                        border = BorderStroke(1.dp, colors.border),
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    CircularProgressIndicator(
                                        color = colors.accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.export_progress_label, prog.label),
                                        color = colors.text,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (prog.total > 1) {
                                        Text(
                                            text = stringResource(R.string.export_progress_count, prog.completed, prog.total),
                                            color = colors.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    IconButton(
                                        onClick = viewModel::cancelExternalExport,
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.cd_close),
                                            tint = colors.muted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            if (prog.total > 1) {
                                LinearProgressIndicator(
                                    progress = { (prog.completed.toFloat() / prog.total.toFloat()).coerceIn(0f, 1f) },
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

            // Full Now Playing Sheet (driven by continuous shared-artwork open/drag fraction)
            var lastPlayedTrack by remember { mutableStateOf<Track?>(null) }
            if (state.playback.currentTrack != null) lastPlayedTrack = state.playback.currentTrack

            val trackToShow = state.playback.currentTrack ?: lastPlayedTrack
            if (trackToShow != null) {
                Box(modifier = Modifier.fillMaxSize().zIndex(5f)) {
                    NowPlayingOverlay(
                        isOpen = showNowPlaying && state.playback.currentTrack != null,
                        track = trackToShow,
                        queue = state.playback.queue,
                        currentIndex = state.playback.currentIndex,
                        isPlaying = state.playback.isPlaying,
                        shuffleEnabled = state.playback.shuffleEnabled,
                        sleepTimerActive = state.sleepTimerMode != SleepTimerMode.OFF,
                        lyrics = state.currentLyrics,
                        isLoadingLyrics = state.isLoadingLyrics,
                        positionMs = state.playback.positionMs,
                        durationMs = state.playback.durationMs,
                        miniArtOriginInRoot = miniArtOriginInRoot,
                        miniArtSizePxHint = miniArtSizePx,
                        onOpenFractionChanged = { frac -> nowPlayingOpenFraction = frac },
                        onDismiss = { showNowPlaying = false },
                        onOpenAlbum = { albumId ->
                            showNowPlaying = false
                            viewModel.openCollection(albumId)
                        },
                        onOpenArtist = { trk ->
                            navigateToArtists(trk.allArtists, trk.title, trk.coverUrl)
                        },
                        onToggleFavorite = viewModel::toggleFavoriteTrack,
                        onOpenTrackMenu = { t -> openTrackMenu(t, null, true) },
                        onTogglePlay = viewModel::togglePlayPause,
                        onToggleShuffle = viewModel::toggleShuffle,
                        onSeekTo = viewModel::seekTo,
                        onNext = viewModel::skipNext,
                        onPrev = viewModel::skipPrevious,
                        onPlayQueueIndex = viewModel::skipToQueueIndex,
                        onPlayNext = viewModel::playTrackNext,
                        onMoveQueueItem = viewModel::moveQueueItem,
                        onRemoveFromQueue = viewModel::removeFromQueue,
                        onClearUpcomingQueue = viewModel::clearUpcomingQueue,
                        onLongPressTrack = { t -> openTrackMenu(t, null, false) }
                    )
                }
            }

            // Share / Multi-Platform Playlist Import Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6f)) {
                ShareImportSheet(
                    url = state.incomingShareUrl,
                    preview = state.importedPreview,
                    isImporting = state.isImportingPlaylist,
                    onDismiss = viewModel::dismissShareImport,
                    onPreview = viewModel::previewPlaylistImport,
                    onConfirm = { url, queueMissing, pinOffline ->
                        viewModel.confirmPlaylistImport(url, null, queueMissing, pinOffline)
                    }
                )
            }

            // Soulseek Activity Monitor Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6.2f)) {
                SoulseekActivitySheet(
                    visible = state.showActivitySheet,
                    jobs = state.allJobs,
                    onDismiss = { viewModel.openActivitySheet(false) },
                    onRetryJob = viewModel::retryFailedJob,
                    onCancelOrDismissJob = viewModel::cancelOrDismissJob,
                    onClearFinished = viewModel::clearFinishedJobs
                )
            }

            // Sleep Timer Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6.4f)) {
                SleepTimerSheet(
                    visible = state.showSleepTimerSheet,
                    activeMode = state.sleepTimerMode,
                    remainingSec = state.sleepTimerRemainingSec,
                    onDismiss = { viewModel.openSleepTimerSheet(false) },
                    onSelectMode = viewModel::setSleepTimer
                )
            }

            // Album Editions Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6.5f)) {
                AlbumEditionsSheet(
                    picker = state.editionPicker,
                    onDismiss = viewModel::dismissAlbumEditionsPicker,
                    onSelectEdition = viewModel::selectAlbumEdition
                )
            }

            // Soulseek Source Candidate Picker Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6.55f)) {
                SoulseekCandidatesSheet(
                    picker = state.candidatePicker,
                    onDismiss = viewModel::dismissCandidatePicker,
                    onSelectTrack = viewModel::selectManualTrackCandidate,
                    onSelectFolder = viewModel::selectManualFolderCandidate
                )
            }

            // Add to Playlist Picker Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6.6f)) {
                AddToPlaylistSheet(
                    track = state.trackPendingPlaylistAdd,
                    collections = state.collections,
                    onDismiss = viewModel::dismissAddToPlaylistSheet,
                    onSelectPlaylist = viewModel::addTrackToExistingPlaylist,
                    onCreatePlaylist = viewModel::createPlaylistAndAddTrack
                )
            }

            // Edit Playlist Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(6.8f)) {
                EditPlaylistSheet(
                    playlist = state.playlistPendingEdit,
                    onDismiss = viewModel::dismissEditPlaylistSheet,
                    onSave = viewModel::savePlaylistEdits
                )
            }

            // Action Menu Bottom Sheet
            Box(modifier = Modifier.fillMaxSize().zIndex(7f)) {
                PanaActionSheet(
                    menu = activeActionMenu,
                    onDismiss = { activeActionMenu = null }
                )
            }

            if (state.showSignOutConfirm) {
                AlertDialog(
                    onDismissRequest = viewModel::dismissSignOut,
                    containerColor = colors.chrome,
                    titleContentColor = colors.text,
                    textContentColor = colors.muted,
                    title = {
                        Text(
                            text = stringResource(R.string.sign_out_confirm_title),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    text = {
                        Text(
                            text = stringResource(R.string.sign_out_confirm_message),
                            fontSize = 13.sp
                        )
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissSignOut) {
                            Text(stringResource(R.string.import_cancel), color = colors.muted)
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = viewModel::confirmSignOut,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg)
                        ) {
                            Text(stringResource(R.string.settings_sign_out), fontWeight = FontWeight.SemiBold)
                        }
                    }
                )
            }

            state.pendingServerDelete?.let { target ->
                AlertDialog(
                    onDismissRequest = viewModel::dismissDeleteFromServer,
                    containerColor = colors.chrome,
                    titleContentColor = colors.text,
                    textContentColor = colors.muted,
                    title = {
                        Text(
                            text = stringResource(R.string.delete_server_title),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    text = {
                        Text(
                            text = stringResource(R.string.delete_server_message, target.title),
                            fontSize = 13.sp
                        )
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissDeleteFromServer) {
                            Text(stringResource(R.string.import_cancel), color = colors.muted)
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = viewModel::confirmDeleteFromServer,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg)
                        ) {
                            Text(stringResource(R.string.delete_server_confirm), fontWeight = FontWeight.SemiBold)
                        }
                    }
                )
            }
        }
    }
}

// =============================================================================
// Full-Screen 2-Step Onboarding (Scrollable & Font-Scale Resilient)
// =============================================================================

@Composable
private fun OnboardingLandingScreen(
    onboarding: OnboardingUiState,
    onServerUrlChanged: (String) -> Unit,
    onProbeServerNow: () -> Unit,
    onContinueToAuth: () -> Unit,
    onBackToServer: () -> Unit,
    onSwitchAuthMethod: (AuthMethod) -> Unit,
    onRefreshQuickConnect: () -> Unit,
    onLoginWithPassword: (String, String) -> Unit
) {
    val colors = LocalPanaColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_pana_brand),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(stringResource(R.string.app_name), color = colors.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
        }

        Spacer(Modifier.height(24.dp))

        if (onboarding.step == OnboardingStep.SERVER_URL) {
            ServerUrlStepCard(
                onboarding = onboarding,
                onServerUrlChanged = onServerUrlChanged,
                onProbeServerNow = onProbeServerNow,
                onContinue = onContinueToAuth
            )
        } else {
            AuthStepCard(
                onboarding = onboarding,
                onBackToServer = onBackToServer,
                onSwitchAuthMethod = onSwitchAuthMethod,
                onRefreshQuickConnect = onRefreshQuickConnect,
                onLoginWithPassword = onLoginWithPassword
            )
        }
    }
}

@Composable
private fun ServerUrlStepCard(
    onboarding: OnboardingUiState,
    onServerUrlChanged: (String) -> Unit,
    onProbeServerNow: () -> Unit,
    onContinue: () -> Unit
) {
    val colors = LocalPanaColors.current
    val probe = onboarding.serverProbe

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.onboarding_server_title), color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)

            OutlinedTextField(
                value = onboarding.serverUrlInput,
                onValueChange = onServerUrlChanged,
                placeholder = { Text(stringResource(R.string.onboarding_server_placeholder), color = colors.muted, fontSize = 13.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (probe?.canProceed == true) onContinue() else onProbeServerNow() }),
                trailingIcon = {
                    if (onboarding.isProbingServer) {
                        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else if (onboarding.serverUrlInput.isNotBlank()) {
                        IconButton(onClick = onProbeServerNow) {
                            Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.onboarding_server_recheck), tint = colors.muted, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.bg,
                    unfocusedContainerColor = colors.bg,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.border,
                    focusedTextColor = colors.text,
                    unfocusedTextColor = colors.text
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 86.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.bg)
                    .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                when {
                    onboarding.isProbingServer -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                            Text(stringResource(R.string.onboarding_checking_server), color = colors.muted, fontSize = 12.sp)
                        }
                    }

                    probe != null -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ProbeStatusRow(
                                ok = probe.isValidJellyfin,
                                label = if (probe.isValidJellyfin) stringResource(R.string.onboarding_jellyfin_version, probe.jellyfinVersion.orEmpty()).trim()
                                else probe.errorMessage ?: stringResource(R.string.onboarding_invalid_jellyfin)
                            )
                            if (probe.isValidJellyfin) {
                                ProbeStatusRow(
                                    ok = probe.panaConnectDetected && probe.panaConnectConfigured != false,
                                    neutralWhenFalse = true,
                                    label = when {
                                        !probe.panaConnectDetected -> stringResource(R.string.onboarding_pana_connect_missing)
                                        probe.panaConnectConfigured == false -> stringResource(R.string.onboarding_pana_connect_unconfigured)
                                        else -> stringResource(R.string.onboarding_pana_connect_ok)
                                    }
                                )
                                ProbeStatusRow(
                                    ok = probe.quickConnectEnabled,
                                    neutralWhenFalse = true,
                                    label = if (probe.quickConnectEnabled) stringResource(R.string.onboarding_quick_connect_ok) else stringResource(R.string.onboarding_password_only)
                                )
                            }
                        }
                    }

                    else -> Text(stringResource(R.string.onboarding_enter_url_hint), color = colors.disabled, fontSize = 12.sp)
                }
            }

            Button(
                onClick = onContinue,
                enabled = probe?.canProceed == true && !onboarding.isProbingServer,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.accentFg,
                    disabledContainerColor = colors.border,
                    disabledContentColor = colors.muted
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.onboarding_continue), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ProbeStatusRow(ok: Boolean, label: String, neutralWhenFalse: Boolean = false) {
    val colors = LocalPanaColors.current
    val tint = when {
        ok -> colors.accent
        neutralWhenFalse -> colors.muted
        else -> colors.disabled
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
        Text(text = label, color = if (ok) colors.text else colors.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AuthStepCard(
    onboarding: OnboardingUiState,
    onBackToServer: () -> Unit,
    onSwitchAuthMethod: (AuthMethod) -> Unit,
    onRefreshQuickConnect: () -> Unit,
    onLoginWithPassword: (String, String) -> Unit
) {
    val colors = LocalPanaColors.current
    val probe = onboarding.serverProbe
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.bg)
                    .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(probe?.serverName ?: "Jellyfin", color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(probe?.normalizedUrl.orEmpty(), color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = onBackToServer, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.onboarding_change_server), color = colors.accent, fontSize = 12.sp)
                }
            }

            if (onboarding.authMethod == AuthMethod.QUICK_CONNECT) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 196.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(stringResource(R.string.onboarding_quick_connect_title), color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 104.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.bg)
                            .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (onboarding.isStartingQuickConnect || onboarding.isAuthenticating) {
                            CircularProgressIndicator(color = colors.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                        } else if (onboarding.quickConnectChallenge != null) {
                            val rawCode = onboarding.quickConnectChallenge.code
                            val spacedCode = if (rawCode.length == 6) "${rawCode.substring(0, 3)}  ${rawCode.substring(3)}" else rawCode
                            Text(
                                text = spacedCode,
                                color = colors.accent,
                                fontSize = 34.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 4.sp
                            )
                        } else {
                            Text("— — —", color = colors.muted, fontSize = 28.sp, fontFamily = FontFamily.Monospace)
                        }
                    }

                    Box(modifier = Modifier.heightIn(min = 28.dp), contentAlignment = Alignment.Center) {
                        when {
                            onboarding.authError != null -> {
                                TextButton(onClick = onRefreshQuickConnect, contentPadding = PaddingValues(0.dp)) {
                                    Text(stringResource(R.string.onboarding_retry_suffix, onboarding.authError), color = colors.accent, fontSize = 12.sp)
                                }
                            }
                            onboarding.isWaitingQuickConnectApproval -> {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CircularProgressIndicator(color = colors.accent, strokeWidth = 1.8.dp, modifier = Modifier.size(13.dp))
                                    Text(stringResource(R.string.onboarding_waiting_approval), color = colors.muted, fontSize = 12.sp)
                                }
                            }
                            onboarding.isAuthenticating -> Text(stringResource(R.string.onboarding_signing_in), color = colors.accent, fontSize = 12.sp)
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        placeholder = { Text(stringResource(R.string.onboarding_username_placeholder), color = colors.muted, fontSize = 13.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = colors.text,
                            unfocusedTextColor = colors.text
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        placeholder = { Text(stringResource(R.string.onboarding_password_placeholder), color = colors.muted, fontSize = 13.sp) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onLoginWithPassword(username, password) }),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = colors.text,
                            unfocusedTextColor = colors.text
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (onboarding.authError != null) {
                        Text(onboarding.authError, color = colors.accent, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }

                    Button(
                        onClick = { onLoginWithPassword(username, password) },
                        enabled = !onboarding.isAuthenticating,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            if (onboarding.isAuthenticating) stringResource(R.string.onboarding_signing_in) else stringResource(R.string.onboarding_sign_in),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Box(modifier = Modifier.fillMaxWidth().heightIn(min = 34.dp), contentAlignment = Alignment.Center) {
                if (onboarding.authMethod == AuthMethod.QUICK_CONNECT) {
                    TextButton(onClick = { onSwitchAuthMethod(AuthMethod.PASSWORD) }) {
                        Text(stringResource(R.string.onboarding_use_password), color = colors.accent, fontSize = 12.sp)
                    }
                } else if (probe?.quickConnectEnabled == true) {
                    TextButton(onClick = { onSwitchAuthMethod(AuthMethod.QUICK_CONNECT) }) {
                        Text(stringResource(R.string.onboarding_use_quick_connect), color = colors.accent, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

// =============================================================================
// Stationary Tab Top Bar & Home Screen
// =============================================================================

@Composable
private fun PanaStationaryTabHeader(
    activeTab: PanaTab,
    userInitial: String,
    activeJobsCount: Int,
    onOpenActivitySheet: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = LocalPanaColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp)
            .heightIn(min = 38.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Crossfade(
            targetState = activeTab,
            animationSpec = tween(durationMillis = 150),
            modifier = Modifier.weight(1f),
            label = "stationary_header_title"
        ) { tab ->
            val title = when (tab) {
                PanaTab.HOME -> stringResource(R.string.app_name)
                PanaTab.SEARCH -> stringResource(R.string.tab_search)
                PanaTab.LIBRARY -> stringResource(R.string.tab_library)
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

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (activeJobsCount > 0) {
                Surface(
                    onClick = onOpenActivitySheet,
                    shape = CircleShape,
                    color = colors.accentSoft,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CircularProgressIndicator(color = colors.accent, strokeWidth = 1.6.dp, modifier = Modifier.size(11.dp))
                        Text(
                            text = stringResource(R.string.home_active_requests, activeJobsCount),
                            color = colors.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Surface(
                onClick = onOpenSettings,
                shape = CircleShape,
                color = colors.accentSoft,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(userInitial, color = colors.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    state: PanaUiState,
    bottomPadding: Dp,
    onRefresh: () -> Unit,
    onOpenCollection: (MusicCollection) -> Unit,
    onOpenRemoteAlbum: (MusicCollection) -> Unit,
    onLongPressCollection: (MusicCollection) -> Unit
) {
    val colors = LocalPanaColors.current
    val recentAlbums = state.collections.filter { it.kind == CollectionKind.ALBUM }
    val recentPlaylists = state.collections.filter { it.kind == CollectionKind.PLAYLIST }
    val downloaded = state.collections.filter { it.isExplicitlyDownloaded || it.isAutoCachedOffline }
    val panaConnect = state.session?.panaConnectAvailable == true

    PullToRefreshBox(
        isRefreshing = state.isRefreshingLibrary,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 6.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {

            if (state.isLoadingLibrary && state.collections.isEmpty()) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)
                    ) {
                        CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.home_loading), color = colors.muted, fontSize = 13.sp)
                    }
                }
            } else if (state.collections.isEmpty() && state.recentlyPlayedAlbums.isEmpty() && state.discoverAlbums.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(R.string.home_empty_library), color = colors.muted, fontSize = 13.sp)
                    }
                }
            }

            if (state.recentlyPlayedAlbums.isNotEmpty()) {
                item {
                    HorizontalCollectionSection(
                        title = stringResource(R.string.home_section_recently_played),
                        items = state.recentlyPlayedAlbums,
                        onClick = onOpenCollection,
                        onLongClick = onLongPressCollection
                    )
                }
            }

            if (recentAlbums.isNotEmpty()) {
                item {
                    HorizontalCollectionSection(
                        title = stringResource(R.string.home_section_recent_albums),
                        items = recentAlbums,
                        onClick = onOpenCollection,
                        onLongClick = onLongPressCollection
                    )
                }
            }

            if (recentPlaylists.isNotEmpty()) {
                item {
                    HorizontalCollectionSection(
                        title = stringResource(R.string.home_section_recent_playlists),
                        items = recentPlaylists,
                        onClick = onOpenCollection,
                        onLongClick = onLongPressCollection
                    )
                }
            }

            if (downloaded.isNotEmpty()) {
                item {
                    HorizontalCollectionSection(
                        title = stringResource(R.string.home_section_downloaded),
                        items = downloaded,
                        onClick = onOpenCollection,
                        onLongClick = onLongPressCollection
                    )
                }
            }

            if (panaConnect && state.discoverAlbums.isNotEmpty()) {
                item {
                    val requestBadge = stringResource(R.string.badge_request)
                    HorizontalCollectionSection(
                        title = stringResource(R.string.home_section_discover_albums),
                        items = state.discoverAlbums,
                        badgeFor = { requestBadge },
                        onClick = onOpenRemoteAlbum,
                        onLongClick = onLongPressCollection
                    )
                }
            }
        }
    }
}

@Composable
private fun HorizontalCollectionSection(
    title: String,
    items: List<MusicCollection>,
    badgeFor: ((MusicCollection) -> String?)? = null,
    onClick: (MusicCollection) -> Unit,
    onLongClick: (MusicCollection) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PanaSectionHeader(title = title, modifier = Modifier.padding(horizontal = 20.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            itemsIndexed(items, key = { idx, col -> "${title}_${idx}_${col.id}" }) { _, col ->
                PanaCarouselCard(
                    title = col.title,
                    subtitle = col.artist ?: col.subtitle,
                    coverUrl = col.coverUrl,
                    isDownloaded = col.isExplicitlyDownloaded,
                    isFavouritesTile = col.id == SMART_FAVOURITES_PLAYLIST_ID,
                    badgeText = badgeFor?.invoke(col),
                    onClick = { onClick(col) },
                    onLongClick = { onLongClick(col) }
                )
            }
        }
    }
}

// =============================================================================
// Search Screen
// =============================================================================

@Composable
private fun SearchScreen(
    state: PanaUiState,
    bottomPadding: Dp,
    onQueryChanged: (String) -> Unit,
    onRecordSearch: (String) -> Unit,
    onRemoveRecentSearch: (String) -> Unit,
    onClearRecentSearches: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenCollection: (MusicCollection) -> Unit,
    onOpenRemoteAlbum: (MusicCollection) -> Unit,
    onEnqueueCollection: (MusicCollection) -> Unit,
    onTogglePinCollection: (String) -> Unit,
    onPlayLocalTrack: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onRequestRemoteTrack: (Track) -> Unit,
    onLongPressTrack: (Track) -> Unit,
    onLongPressAlbum: (MusicCollection) -> Unit
) {
    val colors = LocalPanaColors.current
    var searchFilter by remember { mutableStateOf("all") }
    val q = state.searchQuery.trim().lowercase()
    val panaConnect = state.session?.panaConnectAvailable == true

    val matchingPlaylists = remember(state.collections, q) {
        if (q.isEmpty()) emptyList()
        else state.collections.filter { it.kind == CollectionKind.PLAYLIST && it.title.lowercase().contains(q) }
    }
    val matchingLocalAlbums = remember(state.collections, q) {
        if (q.isEmpty()) emptyList()
        else state.collections.filter {
            it.kind == CollectionKind.ALBUM && (it.title.lowercase().contains(q) || (it.artist?.lowercase()?.contains(q) == true))
        }
    }
    val combinedAlbums = remember(matchingLocalAlbums, state.remoteAlbumHits, panaConnect) {
        if (!panaConnect) matchingLocalAlbums
        else {
            val seen = matchingLocalAlbums.map { it.title.lowercase() }.toSet()
            matchingLocalAlbums + state.remoteAlbumHits.filterNot { it.title.lowercase() in seen }
        }
    }
    val matchingArtists = remember(state.localSearchHits, state.remoteSearchHits, combinedAlbums, q) {
        if (q.isEmpty()) emptyList()
        else (state.localSearchHits.flatMap { it.allArtists } +
            state.remoteSearchHits.flatMap { it.allArtists } +
            combinedAlbums.flatMap { PanaApiClient.splitArtistsList(it.artist.orEmpty()) })
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(10)
    }

    val showArtists = searchFilter == "all" || searchFilter == "artists"
    val showAlbums = searchFilter == "all" || searchFilter == "albums"
    val showPlaylists = searchFilter == "all" || searchFilter == "playlists"
    val showSongs = searchFilter == "all" || searchFilter == "songs"

    val hasAnyVisibleHits = (showArtists && matchingArtists.isNotEmpty()) ||
        (showAlbums && combinedAlbums.isNotEmpty()) ||
        (showPlaylists && matchingPlaylists.isNotEmpty()) ||
        (showSongs && (state.localSearchHits.isNotEmpty() || (panaConnect && state.remoteSearchHits.isNotEmpty())))

    val searchChips = listOf(
        "all" to stringResource(R.string.filter_all),
        "songs" to stringResource(R.string.filter_songs),
        "albums" to stringResource(R.string.filter_albums),
        "artists" to stringResource(R.string.filter_artists),
        "playlists" to stringResource(R.string.filter_playlists)
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding)
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onQueryChanged,
                    placeholder = { Text(stringResource(R.string.search_placeholder), color = colors.muted, fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.muted) },
                    trailingIcon = if (state.searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { onQueryChanged("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cd_close), tint = colors.muted, modifier = Modifier.size(18.dp))
                            }
                        }
                    } else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onRecordSearch(state.searchQuery) }),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colors.surface,
                        unfocusedContainerColor = colors.surface,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedTextColor = colors.text,
                        unfocusedTextColor = colors.text
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
            }

            if (q.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(searchChips) { (chipKey, chipLabel) ->
                        val selected = searchFilter == chipKey
                        Surface(
                            onClick = { searchFilter = chipKey },
                            shape = CircleShape,
                            color = if (selected) colors.accentSoft else colors.surface,
                            border = BorderStroke(1.dp, if (selected) colors.accent else colors.border)
                        ) {
                            Text(
                                text = chipLabel,
                                color = if (selected) colors.accent else colors.muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        if (q.isEmpty() && state.recentSearches.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PanaSectionHeader(stringResource(R.string.search_recent_title))
                    TextButton(onClick = onClearRecentSearches, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(stringResource(R.string.search_recent_clear), color = colors.muted, fontSize = 12.sp)
                    }
                }
            }
            itemsIndexed(state.recentSearches, key = { idx, term -> "rec_${idx}_$term" }) { _, term ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onQueryChanged(term) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
                        Text(term, color = colors.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { onRemoveRecentSearch(term) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cd_close), tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
                HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }

        if (q.isNotEmpty() && !state.isSearchingRemote && !hasAnyVisibleHits) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(stringResource(R.string.search_no_results), color = colors.muted, fontSize = 13.sp)
                }
            }
        }

        if (showArtists && matchingArtists.isNotEmpty()) {
            item {
                PanaSectionHeader(stringResource(R.string.search_section_artists), modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(matchingArtists, key = { idx, name -> "art_${idx}_$name" }) { _, artistName ->
                        Surface(
                            onClick = {
                                onRecordSearch(state.searchQuery)
                                onOpenArtist(artistName)
                            },
                            shape = CircleShape,
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(colors.accentSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(artistName.first().uppercaseChar().toString(), color = colors.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Text(artistName, color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }

        if (showAlbums && combinedAlbums.isNotEmpty()) {
            item {
                val requestBadge = stringResource(R.string.badge_request)
                HorizontalCollectionSection(
                    title = stringResource(R.string.search_section_albums),
                    items = combinedAlbums,
                    badgeFor = { if (it.ownedTrackCount == 0 && panaConnect) requestBadge else null },
                    onClick = { col ->
                        onRecordSearch(state.searchQuery)
                        if (col.ownedTrackCount > 0 && !col.id.startsWith("ext_")) onOpenCollection(col) else onOpenRemoteAlbum(col)
                    },
                    onLongClick = onLongPressAlbum
                )
                Spacer(Modifier.height(20.dp))
            }
        }

        if (showPlaylists && matchingPlaylists.isNotEmpty()) {
            item {
                PanaSectionHeader(stringResource(R.string.search_section_playlists), modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
            itemsIndexed(matchingPlaylists, key = { idx, pl -> "spl_${idx}_${pl.id}" }) { _, pl ->
                PanaInteractiveRow(
                    onClick = {
                        onRecordSearch(state.searchQuery)
                        onOpenCollection(pl)
                    },
                    onLongClick = { onLongPressAlbum(pl) },
                    swipeRight = SwipeActionSpec(stringResource(R.string.action_queue_short), Icons.AutoMirrored.Rounded.PlaylistAdd, true) { onEnqueueCollection(pl) },
                    swipeLeft = SwipeActionSpec(
                        label = stringResource(if (pl.isPinned) R.string.action_unpin else R.string.action_pin),
                        icon = Icons.Rounded.PushPin,
                        tintAccent = false
                    ) { onTogglePinCollection(pl.id) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (pl.id == SMART_FAVOURITES_PLAYLIST_ID) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.accentSoft)
                                    .border(1.dp, colors.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Favorite, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                            }
                        } else {
                            PanaArtwork(coverUrl = pl.coverUrl, size = 44.dp, cornerRadius = 10.dp)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(pl.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(pl.subtitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
            }
            item { Spacer(Modifier.height(14.dp)) }
        }

        if (showSongs && state.localSearchHits.isNotEmpty()) {
            item {
                PanaSectionHeader(stringResource(R.string.search_section_in_library), modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
            itemsIndexed(state.localSearchHits, key = { idx, t -> "loc_${idx}_${t.id}" }) { _, track ->
                PanaInteractiveRow(
                    onClick = {
                        onRecordSearch(state.searchQuery)
                        onPlayLocalTrack(track)
                    },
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
                            Text("${track.artist} — ${track.albumTitle}", color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        }

        if (panaConnect && showSongs && (state.isSearchingRemote || state.remoteSearchHits.isNotEmpty())) {
            item {
                Spacer(Modifier.height(12.dp))
                PanaSectionHeader(
                    stringResource(if (state.isSearchingRemote) R.string.search_section_searching else R.string.search_section_requestable),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
            }

            itemsIndexed(state.remoteSearchHits, key = { idx, t -> "rem_${idx}_${t.id}" }) { _, track ->
                val queued = track.acquisitionState != AcquisitionState.NOT_REQUESTED
                val requestActionLabel = stringResource(R.string.action_request)
                PanaInteractiveRow(
                    onClick = {
                        onRecordSearch(state.searchQuery)
                        if (!queued) onRequestRemoteTrack(track)
                    },
                    onLongClick = { onLongPressTrack(track) },
                    swipeRight = if (!queued) SwipeActionSpec(requestActionLabel, Icons.Rounded.Download, true) { onRequestRemoteTrack(track) } else null,
                    swipeLeft = if (!queued) SwipeActionSpec(requestActionLabel, Icons.Rounded.Download, false) { onRequestRemoteTrack(track) } else null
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
                                Text("${track.artist} — ${track.albumTitle}", color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = acquisitionStateLabel(track, state.activeJobs, requestActionLabel),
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

// =============================================================================
// Library Screen
// =============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryScreen(
    state: PanaUiState,
    bottomPadding: Dp,
    onRefresh: () -> Unit,
    onCycleSort: () -> Unit,
    onOpenCollection: (String) -> Unit,
    onEnqueueCollection: (MusicCollection) -> Unit,
    onTogglePinCollection: (String) -> Unit,
    onRefreshRequests: () -> Unit,
    onRetryJob: (AcquisitionJob) -> Unit,
    onCancelOrDismissJob: (AcquisitionJob) -> Unit,
    onClearFinishedJobs: () -> Unit,
    onLongPressCollection: (MusicCollection) -> Unit
) {
    val colors = LocalPanaColors.current
    var filter by remember { mutableStateOf("all") }
    val panaConnect = state.session?.panaConnectAvailable == true

    val sortComparator = remember(state.librarySortMode) {
        val base = compareByDescending<MusicCollection> { it.id == SMART_FAVOURITES_PLAYLIST_ID }
            .thenByDescending { it.isPinned }
        when (state.librarySortMode) {
            LibrarySortMode.RECENT -> base
            LibrarySortMode.TITLE -> base.thenBy { it.title.lowercase() }
            LibrarySortMode.ARTIST -> base.thenBy { (it.artist ?: it.title).lowercase() }.thenBy { it.title.lowercase() }
            LibrarySortMode.YEAR -> base.thenByDescending { it.releaseYear ?: 0 }.thenBy { it.title.lowercase() }
        }
    }

    val filtered = remember(state.collections, filter, sortComparator) {
        state.collections
            .filter { col ->
                when (filter) {
                    "playlists" -> col.kind == CollectionKind.PLAYLIST
                    "albums" -> col.kind == CollectionKind.ALBUM
                    "favourites" -> col.isFavorite || col.id == SMART_FAVOURITES_PLAYLIST_ID
                    "downloaded" -> col.isExplicitlyDownloaded || col.isAutoCachedOffline
                    else -> true
                }
            }
            .sortedWith(sortComparator)
    }

    val libraryChips = buildList {
        add("all" to stringResource(R.string.filter_all))
        add("playlists" to stringResource(R.string.filter_playlists))
        add("albums" to stringResource(R.string.filter_albums))
        add("favourites" to stringResource(R.string.filter_favourites))
        add("downloaded" to stringResource(R.string.filter_downloaded))
        if (panaConnect) {
            add("requested" to stringResource(R.string.filter_requested))
        }
    }

    val sortLabel = when (state.librarySortMode) {
        LibrarySortMode.RECENT -> stringResource(R.string.sort_recent)
        LibrarySortMode.TITLE -> stringResource(R.string.sort_title)
        LibrarySortMode.ARTIST -> stringResource(R.string.sort_artist)
        LibrarySortMode.YEAR -> stringResource(R.string.sort_year)
    }

    PullToRefreshBox(
        isRefreshing = state.isRefreshingLibrary,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding)
        ) {
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(libraryChips) { (chipKey, chipLabel) ->
                        val selected = filter == chipKey
                        val badgeCount = if (chipKey == "requested") state.activeJobs.size else 0
                        Surface(
                            onClick = {
                                filter = chipKey
                                if (chipKey == "requested") onRefreshRequests()
                            },
                            shape = CircleShape,
                            color = if (selected) colors.accentSoft else colors.surface,
                            border = BorderStroke(1.dp, if (selected) colors.accent else colors.border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = chipLabel,
                                    color = if (selected) colors.accent else colors.muted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                if (badgeCount > 0) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(colors.accent)
                                    )
                                }
                            }
                        }
                    }

                    if (filter != "requested") {
                        item {
                            Surface(
                                onClick = onCycleSort,
                                shape = CircleShape,
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.Rounded.SwapVert, contentDescription = null, tint = colors.muted, modifier = Modifier.size(14.dp))
                                    Text(sortLabel, color = colors.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (filter == "requested") {
                val hasFinished = state.allJobs.any { it.state == AcquisitionState.COMPLETED || it.state == AcquisitionState.FAILED }
                if (state.allJobs.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(stringResource(R.string.activity_empty), color = colors.muted, fontSize = 13.sp)
                        }
                    }
                } else {
                    if (hasFinished) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = onClearFinishedJobs, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                    Text(
                                        text = stringResource(R.string.activity_clear_finished),
                                        color = colors.accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                    itemsIndexed(state.allJobs, key = { idx, job -> "req_${idx}_${job.jobId}" }) { _, job ->
                        AcquisitionJobRow(
                            job = job,
                            onRetryJob = onRetryJob,
                            onCancelOrDismissJob = onCancelOrDismissJob,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                        )
                        HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
                    }
                }
            } else if (filtered.isEmpty() && !state.isLoadingLibrary) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(stringResource(R.string.library_empty_filter), color = colors.muted, fontSize = 13.sp)
                    }
                }
            } else {
                itemsIndexed(filtered, key = { idx, col -> "lib_${idx}_${col.id}" }) { _, item ->
                    val isSmartFav = item.id == SMART_FAVOURITES_PLAYLIST_ID
                    val shouldBeOffline = item.isExplicitlyDownloaded || item.isFavorite || isSmartFav || item.isAutoCachedOffline
                    val cachedCount = state.cachedTrackCountByCollection[item.id] ?: 0

                    PanaInteractiveRow(
                        onClick = { onOpenCollection(item.id) },
                        onLongClick = { onLongPressCollection(item) },
                        swipeRight = SwipeActionSpec(stringResource(R.string.action_queue_short), Icons.AutoMirrored.Rounded.PlaylistAdd, true) { onEnqueueCollection(item) },
                        swipeLeft = if (!isSmartFav) {
                            SwipeActionSpec(
                                label = stringResource(if (item.isPinned) R.string.action_unpin else R.string.action_pin),
                                icon = Icons.Rounded.PushPin,
                                tintAccent = false
                            ) { onTogglePinCollection(item.id) }
                        } else null
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                if (isSmartFav) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.accentSoft)
                                            .border(1.dp, colors.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.Favorite, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                                    }
                                } else {
                                    PanaArtwork(coverUrl = item.coverUrl, size = 48.dp, cornerRadius = 10.dp)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.subtitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (item.isFavorite && !isSmartFav) {
                                    Icon(
                                        imageVector = Icons.Rounded.Favorite,
                                        contentDescription = null,
                                        tint = colors.accent.copy(alpha = 0.85f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                if (item.isPinned && !isSmartFav) {
                                    Icon(
                                        imageVector = Icons.Rounded.PushPin,
                                        contentDescription = stringResource(R.string.action_pin),
                                        tint = colors.muted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                if (shouldBeOffline && item.ownedTrackCount > 0) {
                                    if (cachedCount < item.ownedTrackCount) {
                                        val frac = (cachedCount.toFloat() / item.ownedTrackCount.toFloat()).coerceIn(0f, 1f)
                                        if (cachedCount == 0 && state.isOfflineSyncRunning) {
                                            CircularProgressIndicator(
                                                color = colors.accent,
                                                trackColor = colors.border,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        } else {
                                            CircularProgressIndicator(
                                                progress = { frac },
                                                color = colors.accent,
                                                trackColor = colors.border,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(colors.accent)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
                }
            }
        }
    }
}

// =============================================================================
// Partial Album / Playlist Detail Screen
// =============================================================================

@Composable
private fun PartialAlbumScreen(
    collection: MusicCollection,
    currentTrackId: String?,
    activeJobs: List<AcquisitionJob>,
    cachedCount: Int,
    downloadMode: OfflineDownloadMode,
    panaConnectAvailable: Boolean,
    hideUnavailableTracks: Boolean,
    isOfflineSyncRunning: Boolean,
    isLoadingRemoteAlbum: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onPlayCollection: () -> Unit,
    onPlayShuffled: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onDownloadAction: () -> Unit,
    onRequestFullAlbum: () -> Unit,
    onRequestSingleTrack: (Track) -> Unit,
    onLongPressTrack: (Track) -> Unit
) {
    val colors = LocalPanaColors.current
    val isPlaylist = collection.kind == CollectionKind.PLAYLIST
    val isSmartFav = collection.id == SMART_FAVOURITES_PLAYLIST_ID
    val sortedTracks = if (isPlaylist) collection.tracks else collection.tracks.sortedWith(compareBy<Track> { it.discNumber }.thenBy { it.trackNumber })
    val tracks = if (!isPlaylist && hideUnavailableTracks && collection.ownedTrackCount > 0) {
        sortedTracks.filter { it.isAvailableOnJellyfin }
    } else sortedTracks
    val hasMultipleDiscs = !isPlaylist && tracks.map { it.discNumber }.distinct().size > 1
    val missingTracks = collection.tracks.filter { !it.isAvailableOnJellyfin }
    val allMissingQueued = missingTracks.isNotEmpty() && missingTracks.all { it.acquisitionState != AcquisitionState.NOT_REQUESTED }
    val isRemoteOnly = collection.ownedTrackCount == 0
    val hasMissingTracks = panaConnectAvailable && !isPlaylist && (collection.missingTrackCount > 0 || isRemoteOnly)

    val isScheduledOffline = collection.isExplicitlyDownloaded || collection.isFavorite || isSmartFav || downloadMode == OfflineDownloadMode.EVERYTHING
    val isFullyCached = collection.ownedTrackCount > 0 && cachedCount >= collection.ownedTrackCount
    val isCachingInProgress = isScheduledOffline && collection.ownedTrackCount > 0 && !isFullyCached
    val cacheFraction = if (collection.ownedTrackCount > 0) (cachedCount.toFloat() / collection.ownedTrackCount.toFloat()).coerceIn(0f, 1f) else 0f

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding)
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = colors.text,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(onClick = onOpenMenu, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.detail_options_cd),
                            tint = colors.muted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (isSmartFav) {
                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.accentSoft)
                                .border(1.dp, colors.accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Favorite, contentDescription = null, tint = colors.accent, modifier = Modifier.size(36.dp))
                        }
                    } else {
                        PanaArtwork(coverUrl = collection.coverUrl, size = 88.dp, cornerRadius = 12.dp)
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                        Text(collection.title, color = colors.text, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!collection.artist.isNullOrBlank()) {
                            Text(
                                text = collection.artist!!,
                                color = colors.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { onOpenArtist(collection.artist!!) }
                            )
                        }
                        Text(
                            if (isPlaylist) stringResource(R.string.detail_tracks_count, collection.ownedTrackCount)
                            else "${collection.releaseYear ?: ""} • ${collection.ownedTrackCount}/${collection.totalTrackCount}".trim(' ', '•'),
                            color = colors.muted,
                            fontSize = 12.sp
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                // Clean Action Row: Play + Shuffle on left; Request Album (if missing) + Offline Pin status on right
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (!isRemoteOnly) {
                            Surface(
                                onClick = onPlayCollection,
                                shape = CircleShape,
                                color = colors.accent,
                                modifier = Modifier.size(52.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(R.string.detail_play),
                                        tint = colors.accentFg,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                            if (collection.ownedTrackCount > 1) {
                                Surface(
                                    onClick = onPlayShuffled,
                                    shape = CircleShape,
                                    color = colors.surface,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Shuffle,
                                            contentDescription = stringResource(R.string.detail_shuffle),
                                            tint = colors.text,
                                            modifier = Modifier.size(21.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (hasMissingTracks) {
                            Surface(
                                onClick = { if (!allMissingQueued) onRequestFullAlbum() },
                                shape = CircleShape,
                                color = if (allMissingQueued) colors.accentSoft else colors.surface,
                                border = BorderStroke(1.dp, if (allMissingQueued) colors.accent else colors.border)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Download,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = stringResource(if (allMissingQueued) R.string.detail_requesting_album else R.string.detail_request_full_album),
                                        color = colors.accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        if (!isRemoteOnly) {
                            Box(
                                modifier = Modifier.size(44.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    onClick = onDownloadAction,
                                    shape = CircleShape,
                                    color = if (isFullyCached || collection.isExplicitlyDownloaded || isSmartFav) colors.accentSoft else colors.surface,
                                    border = BorderStroke(1.dp, if (isFullyCached || isCachingInProgress || collection.isExplicitlyDownloaded) colors.accent.copy(alpha = 0.45f) else colors.border),
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isFullyCached) Icons.Rounded.CloudDone else Icons.Rounded.Download,
                                            contentDescription = stringResource(if (isFullyCached) R.string.detail_downloaded else R.string.detail_download),
                                            tint = if (isFullyCached || isCachingInProgress || collection.isExplicitlyDownloaded) colors.accent else colors.muted,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                                if (isCachingInProgress) {
                                    if (cachedCount == 0 && isOfflineSyncRunning) {
                                        CircularProgressIndicator(
                                            color = colors.accent,
                                            trackColor = colors.border,
                                            strokeWidth = 2.2.dp,
                                            modifier = Modifier.size(44.dp)
                                        )
                                    } else {
                                        CircularProgressIndicator(
                                            progress = { cacheFraction },
                                            color = colors.accent,
                                            trackColor = colors.border,
                                            strokeWidth = 2.2.dp,
                                            modifier = Modifier.size(44.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = colors.border, thickness = 1.dp)
            }
        }

        if (isLoadingRemoteAlbum && tracks.isEmpty()) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)
                ) {
                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.detail_loading_tracklist), color = colors.muted, fontSize = 13.sp)
                }
            }
        }

        itemsIndexed(tracks, key = { idx, t -> "trk_${idx}_${t.id}" }) { idx, track ->
            val showDiscHeader = hasMultipleDiscs && (idx == 0 || tracks[idx - 1].discNumber != track.discNumber)
            if (showDiscHeader) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 20.dp,
                            end = 20.dp,
                            top = if (idx == 0) 12.dp else 18.dp,
                            bottom = 6.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.detail_disc_header, track.discNumber),
                        color = colors.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp
                    )
                }
            }
            val isPlayingThis = track.id == currentTrackId
            val queued = track.acquisitionState != AcquisitionState.NOT_REQUESTED &&
                track.acquisitionState != AcquisitionState.FAILED

            PanaInteractiveRow(
                onClick = {
                    if (track.isAvailableOnJellyfin) onPlayTrack(track)
                    else if (panaConnectAvailable && !queued) onRequestSingleTrack(track)
                },
                onLongClick = { onLongPressTrack(track) },
                swipeRight = if (track.isAvailableOnJellyfin) {
                    SwipeActionSpec(stringResource(R.string.action_play_next), Icons.Rounded.QueuePlayNext, true) { onPlayNext(track) }
                } else if (panaConnectAvailable && !queued) {
                    SwipeActionSpec(stringResource(R.string.action_request), Icons.Rounded.Download, true) { onRequestSingleTrack(track) }
                } else null,
                swipeLeft = if (track.isAvailableOnJellyfin) {
                    SwipeActionSpec(stringResource(R.string.action_queue_short), Icons.AutoMirrored.Rounded.PlaylistAdd, false) { onAddToQueue(track) }
                } else if (panaConnectAvailable && !queued) {
                    SwipeActionSpec(stringResource(R.string.action_request), Icons.Rounded.Download, false) { onRequestSingleTrack(track) }
                } else null
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 12.dp, top = if (isPlaylist) 10.dp else 11.dp, bottom = if (isPlaylist) 10.dp else 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        if (isPlaylist) {
                            PanaArtwork(coverUrl = track.coverUrl, size = 44.dp, cornerRadius = 8.dp)
                            Spacer(Modifier.width(12.dp))
                        } else {
                            Text(
                                "${track.trackNumber}",
                                color = when {
                                    !track.isAvailableOnJellyfin -> colors.disabled
                                    isPlayingThis -> colors.accent
                                    else -> colors.muted
                                },
                                fontSize = 12.sp,
                                modifier = Modifier.width(28.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                track.title,
                                color = when {
                                    !track.isAvailableOnJellyfin -> colors.disabled
                                    isPlayingThis -> colors.accent
                                    else -> colors.text
                                },
                                fontSize = 14.sp,
                                fontWeight = if (isPlayingThis) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isPlaylist && track.artist.isNotBlank()) {
                                Text(
                                    track.artist,
                                    color = if (track.isAvailableOnJellyfin) colors.muted else colors.disabled,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    if (track.isAvailableOnJellyfin) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatDuration(track.durationMs), color = colors.muted, fontSize = 12.sp)
                            IconButton(onClick = { onLongPressTrack(track) }, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.cd_more_options),
                                    tint = colors.muted.copy(alpha = 0.5f),
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    } else if (panaConnectAvailable) {
                        Text(
                            text = acquisitionStateLabel(track, activeJobs, stringResource(R.string.detail_track_get)),
                            color = if (queued) colors.accent else colors.disabled,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp, modifier = Modifier.padding(horizontal = 20.dp))
        }
    }
}

@Composable
private fun ShareImportSheet(
    url: String?,
    preview: ImportedPlaylistPreview?,
    isImporting: Boolean,
    onDismiss: () -> Unit,
    onPreview: (String) -> Unit,
    onConfirm: (String, Boolean, Boolean) -> Unit
) {
    val colors = LocalPanaColors.current
    var editableUrl by remember(url) { mutableStateOf(url.orEmpty()) }
    var queueMissing by remember { mutableStateOf(true) }
    var pinOffline by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = url != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg.copy(alpha = 0.72f))
                .clickable(enabled = !isImporting, onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = colors.chrome,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .animateEnterExit(
                        enter = slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it },
                        exit = slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { it }
                    )
                    .clickable(enabled = false) {}
            ) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.import_title), color = colors.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        if (editableUrl.isNotBlank() && !isImporting) {
                            TextButton(
                                onClick = { onPreview(editableUrl.trim()) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text(stringResource(R.string.import_preview_btn), color = colors.accent, fontSize = 12.sp)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = editableUrl,
                        onValueChange = { editableUrl = it },
                        enabled = !isImporting,
                        placeholder = { Text(stringResource(R.string.import_url_placeholder), color = colors.muted, fontSize = 13.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.bg,
                            unfocusedContainerColor = colors.bg,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = colors.text,
                            unfocusedTextColor = colors.text
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (preview != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.import_preview_summary,
                                    preview.playlistName,
                                    preview.matchedCount,
                                    preview.totalTracks,
                                    preview.missingCount
                                ),
                                color = colors.text,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = queueMissing, enabled = !isImporting, onCheckedChange = { queueMissing = it }, colors = CheckboxDefaults.colors(checkedColor = colors.accent))
                        Text(stringResource(R.string.import_queue_missing), color = colors.text, fontSize = 13.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = pinOffline, enabled = !isImporting, onCheckedChange = { pinOffline = it }, colors = CheckboxDefaults.colors(checkedColor = colors.accent))
                        Text(stringResource(R.string.import_pin_offline), color = colors.text, fontSize = 13.sp)
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = onDismiss,
                            enabled = !isImporting,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.import_cancel), color = colors.muted)
                        }
                        Button(
                            onClick = { onConfirm(editableUrl.trim(), queueMissing, pinOffline) },
                            enabled = editableUrl.isNotBlank() && !isImporting,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isImporting) {
                                CircularProgressIndicator(color = colors.accentFg, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.import_importing))
                            } else {
                                Text(stringResource(R.string.import_confirm))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun acquisitionStateLabel(
    track: Track,
    activeJobs: List<AcquisitionJob>,
    defaultLabel: String
): String {
    val matchingJob = activeJobs.firstOrNull {
        it.displayTitle.equals(track.title, ignoreCase = true) &&
            (it.displayArtist.isBlank() || it.displayArtist.equals(track.artist, ignoreCase = true))
    }
    return when (track.acquisitionState) {
        AcquisitionState.QUEUED -> stringResource(R.string.detail_track_queued)
        AcquisitionState.SEARCHING_PEERS -> stringResource(R.string.detail_track_searching)
        AcquisitionState.DOWNLOADING -> {
            val pct = matchingJob?.progressPercent ?: 0
            if (pct in 1..99) stringResource(R.string.detail_track_downloading, pct)
            else stringResource(R.string.detail_track_downloading_active)
        }
        AcquisitionState.TRANSCODING -> stringResource(R.string.detail_track_transcoding)
        AcquisitionState.IMPORTING, AcquisitionState.COMPLETED -> stringResource(R.string.detail_track_importing)
        else -> defaultLabel
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
