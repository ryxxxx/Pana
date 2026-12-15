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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import app.pana.core.model.AcquisitionState
import app.pana.core.model.CollectionKind
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import app.pana.mobile.ui.theme.LocalPanaColors
import app.pana.mobile.ui.theme.PanaTheme
import app.pana.mobile.viewmodel.PanaTab
import app.pana.mobile.viewmodel.PanaUiState
import app.pana.mobile.viewmodel.PanaViewModel
import java.util.Locale

@Composable
fun PanaApp(viewModel: PanaViewModel) {
    val state by viewModel.uiState.collectAsState()
    var showNowPlaying by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.snackbarMessage) {
        state.snackbarMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    PanaTheme(dynamicAccent = state.currentAccent) {
        val colors = LocalPanaColors.current

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg)
        ) {
            Scaffold(
                containerColor = colors.bg,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    PanaBottomChrome(
                        state = state,
                        onSelectTab = viewModel::selectTab,
                        onOpenNowPlaying = { showNowPlaying = true },
                        onTogglePlay = viewModel::togglePlayPause,
                        onArtworkLoaded = viewModel::onArtworkBitmapLoaded
                    )
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .statusBarsPadding()
                ) {
                    val activeCollection = state.collections.firstOrNull { it.id == state.selectedCollectionId }
                    if (activeCollection != null) {
                        PartialAlbumScreen(
                            collection = activeCollection,
                            currentTrackId = state.playback.currentTrack?.id,
                            hideUnavailable = state.hideUnavailableTracks,
                            onBack = viewModel::closeCollection,
                            onToggleHideUnavailable = viewModel::toggleHideUnavailable,
                            onPlayCollection = { viewModel.playCollection(activeCollection) },
                            onPlayTrack = { track -> viewModel.playCollection(activeCollection, track.id) },
                            onToggleExplicitDownload = { viewModel.toggleExplicitCollectionDownload(activeCollection.id) },
                            onRequestFullAlbum = { viewModel.requestFullAlbum(activeCollection) },
                            onRequestSingleTrack = viewModel::requestMissingTrack
                        )
                    } else {
                        when (state.activeTab) {
                            PanaTab.HOME -> HomeScreen(
                                state = state,
                                onOpenCollection = viewModel::openCollection,
                                onPlayCollection = { viewModel.playCollection(it) },
                                onOpenLogin = { viewModel.openLoginDialog(true) },
                                onToggleDynamicAccent = viewModel::toggleDynamicAlbumAccent
                            )

                            PanaTab.SEARCH -> SearchScreen(
                                state = state,
                                onQueryChanged = viewModel::onSearchQueryChanged,
                                onPlayLocalTrack = viewModel::playSingleTrack,
                                onRequestRemoteTrack = viewModel::requestMissingTrack
                            )

                            PanaTab.LIBRARY -> LibraryScreen(
                                state = state,
                                onOpenCollection = viewModel::openCollection,
                                onToggleExplicitDownload = viewModel::toggleExplicitCollectionDownload,
                                onUpdateOfflineConfig = viewModel::updateOfflineConfig,
                                onCreatePlaylistOrImport = viewModel::createPlaylistOrImport
                            )
                        }
                    }
                }
            }

            if (showNowPlaying && state.playback.currentTrack != null) {
                NowPlayingOverlay(
                    track = state.playback.currentTrack!!,
                    isPlaying = state.playback.isPlaying,
                    onDismiss = { showNowPlaying = false },
                    onTogglePlay = viewModel::togglePlayPause,
                    onNext = viewModel::skipNext,
                    onPrev = viewModel::skipPrevious
                )
            }

            if (state.incomingShareUrl != null) {
                ShareImportSheet(
                    url = state.incomingShareUrl!!,
                    onDismiss = viewModel::dismissShareImport,
                    onConfirm = { queueMissing, pinOffline ->
                        viewModel.confirmPlaylistImport(state.incomingShareUrl!!, null, queueMissing, pinOffline)
                    }
                )
            }

            if (state.showLoginDialog) {
                JellyfinLoginOverlay(
                    isLoading = state.isLoggingIn,
                    error = state.loginError,
                    onDismiss = { viewModel.openLoginDialog(false) },
                    onLogin = viewModel::loginToJellyfin
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    state: PanaUiState,
    onOpenCollection: (String) -> Unit,
    onPlayCollection: (MusicCollection) -> Unit,
    onOpenLogin: () -> Unit,
    onToggleDynamicAccent: () -> Unit
) {
    val colors = LocalPanaColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Home", color = colors.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = state.session?.let { "${it.username} • Jellyfin" } ?: "Preview mode • Connect server",
                        color = colors.muted,
                        fontSize = 12.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        onClick = onToggleDynamicAccent,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Text(
                            text = if (state.dynamicAlbumAccentEnabled) "Art Accent" else "Static",
                            color = colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                    Surface(
                        onClick = onOpenLogin,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Text(
                            text = if (state.session == null) "Sign In" else "Server",
                            color = colors.text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = colors.border, thickness = 1.dp)
        }

        val partialHero = state.collections.firstOrNull { it.isPartial }
        if (partialHero != null) {
            item {
                Text("Continue Listening", color = colors.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Surface(
                    onClick = { onOpenCollection(partialHero.id) },
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.bg)
                                    .border(1.dp, colors.border, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Album, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(partialHero.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${partialHero.artist.orEmpty()} • ${partialHero.ownedTrackCount} of ${partialHero.totalTrackCount} available",
                                    color = colors.muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Text("Open", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        item {
            Text("Albums & Playlists", color = colors.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }

        items(state.collections, key = { it.id }) { item ->
            Surface(
                onClick = {
                    if (item.kind == CollectionKind.ALBUM) onOpenCollection(item.id) else onPlayCollection(item)
                },
                shape = RoundedCornerShape(12.dp),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(item.subtitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (item.isExplicitlyDownloaded) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(colors.accent)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    state: PanaUiState,
    onQueryChanged: (String) -> Unit,
    onPlayLocalTrack: (Track) -> Unit,
    onRequestRemoteTrack: (Track) -> Unit
) {
    val colors = LocalPanaColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Search", color = colors.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onQueryChanged,
                placeholder = { Text("Songs, albums, or artists...", color = colors.muted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.muted) },
                singleLine = true,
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
        }

        item {
            Text("In Your Library", color = colors.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }

        items(state.localSearchHits, key = { "loc_${it.id}" }) { track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onPlayLocalTrack(track) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${track.artist} — ${track.albumTitle}", color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Play", color = colors.muted, fontSize = 12.sp)
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp)
        }

        item {
            Spacer(Modifier.height(6.dp))
            Text(
                if (state.isSearchingRemote) "Searching Global Catalog..." else "Available to Request (Soulseek)",
                color = colors.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }

        items(state.remoteSearchHits, key = { "rem_${it.id}" }) { track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${track.artist} — ${track.albumTitle}", color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                val queued = track.acquisitionState != AcquisitionState.NOT_REQUESTED
                Surface(
                    onClick = { if (!queued) onRequestRemoteTrack(track) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (queued) colors.accentSoft else colors.surface,
                    border = BorderStroke(1.dp, if (queued) colors.accent else colors.border)
                ) {
                    Text(
                        text = if (queued) "Queued" else "Request",
                        color = if (queued) colors.accent else colors.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp)
        }
    }
}

@Composable
private fun LibraryScreen(
    state: PanaUiState,
    onOpenCollection: (String) -> Unit,
    onToggleExplicitDownload: (String) -> Unit,
    onUpdateOfflineConfig: ((app.pana.core.model.OfflineAudioConfig) -> app.pana.core.model.OfflineAudioConfig) -> Unit,
    onCreatePlaylistOrImport: (String) -> Unit
) {
    val colors = LocalPanaColors.current
    var showStoragePanel by remember { mutableStateOf(false) }
    var showNewPlaylistBox by remember { mutableStateOf(false) }
    var newPlaylistInput by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }

    val filtered = state.collections.filter { col ->
        when (filter) {
            "Playlists" -> col.kind == CollectionKind.PLAYLIST
            "Albums" -> col.kind == CollectionKind.ALBUM
            "Downloaded" -> col.isExplicitlyDownloaded
            else -> true
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Library", color = colors.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        onClick = { showStoragePanel = !showStoragePanel },
                        shape = RoundedCornerShape(10.dp),
                        color = if (showStoragePanel) colors.accentSoft else colors.surface,
                        border = BorderStroke(1.dp, if (showStoragePanel) colors.accent else colors.border)
                    ) {
                        Text(
                            text = "Auto-Sync: ${state.offlineConfig.maxUnpinnedStorageGb} GB",
                            color = if (showStoragePanel) colors.accent else colors.text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                    Surface(
                        onClick = { showNewPlaylistBox = !showNewPlaylistBox },
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.text, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("New", color = colors.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Level 1 Secondary Entry: Inside + New Playlist (accepts plain name OR Spotify / Apple Music URL)
        if (showNewPlaylistBox) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("New Playlist", color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = newPlaylistInput,
                            onValueChange = { newPlaylistInput = it },
                            placeholder = { Text("Name, or paste Spotify / Apple Music link...", color = colors.muted, fontSize = 12.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Links auto-import & match tracks", color = colors.muted, fontSize = 12.sp)
                            Button(
                                onClick = {
                                    onCreatePlaylistOrImport(newPlaylistInput)
                                    newPlaylistInput = ""
                                    showNewPlaylistBox = false
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg)
                            ) {
                                Text("Create", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        // Atomic Offline Storage Slider Panel (Playlists first -> Whole Albums second; no partial eviction)
        if (showStoragePanel) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-Download Unpinned Music", color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text("Playlists first, then whole Albums (no partial eviction)", color = colors.muted, fontSize = 12.sp)
                            }
                            Switch(
                                checked = state.offlineConfig.autoDownloadUnpinned,
                                onCheckedChange = { enabled -> onUpdateOfflineConfig { it.copy(autoDownloadUnpinned = enabled) } },
                                colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Unpinned Storage Cap", color = colors.muted, fontSize = 12.sp)
                            Text("${state.offlineConfig.maxUnpinnedStorageGb} GB • Opus ${state.offlineConfig.clientTranscodeBitrateKbps}", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        Slider(
                            value = state.offlineConfig.maxUnpinnedStorageGb.toFloat(),
                            onValueChange = { gb -> onUpdateOfflineConfig { it.copy(maxUnpinnedStorageGb = gb.toInt()) } },
                            valueRange = 4f..128f,
                            steps = 30,
                            colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent, inactiveTrackColor = colors.border)
                        )
                    }
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("All", "Playlists", "Albums", "Downloaded")) { chip ->
                    val selected = filter == chip
                    Surface(
                        onClick = { filter = chip },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) colors.accent else colors.surface,
                        border = BorderStroke(1.dp, if (selected) colors.accent else colors.border)
                    ) {
                        Text(
                            text = chip,
                            color = if (selected) colors.accentFg else colors.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        items(filtered, key = { it.id }) { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenCollection(item.id) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(item.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.subtitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    onClick = { onToggleExplicitDownload(item.id) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (item.isExplicitlyDownloaded) colors.accentSoft else colors.surface,
                    border = BorderStroke(1.dp, if (item.isExplicitlyDownloaded) colors.accent else colors.border)
                ) {
                    Text(
                        text = if (item.isExplicitlyDownloaded) "Downloaded" else "Download",
                        color = if (item.isExplicitlyDownloaded) colors.accent else colors.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp)
        }
    }
}

@Composable
private fun PartialAlbumScreen(
    collection: MusicCollection,
    currentTrackId: String?,
    hideUnavailable: Boolean,
    onBack: () -> Unit,
    onToggleHideUnavailable: () -> Unit,
    onPlayCollection: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onToggleExplicitDownload: () -> Unit,
    onRequestFullAlbum: () -> Unit,
    onRequestSingleTrack: (Track) -> Unit
) {
    val colors = LocalPanaColors.current
    val tracks = if (hideUnavailable) collection.tracks.filter { it.isAvailableOnJellyfin } else collection.tracks
    val allMissingQueued = collection.tracks.filter { !it.isAvailableOnJellyfin }.all { it.acquisitionState != AcquisitionState.NOT_REQUESTED }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onBack)
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Library", color = colors.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                if (collection.missingTrackCount > 0) {
                    Surface(
                        onClick = onToggleHideUnavailable,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Text(
                            text = if (hideUnavailable) "Showing available (${collection.ownedTrackCount})" else "Hide unavailable",
                            color = colors.muted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                PanaArtwork(
                    coverUrl = collection.coverUrl,
                    size = 88.dp,
                    cornerRadius = 12.dp
                )
                Spacer(Modifier.width(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(collection.title, color = colors.text, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    if (!collection.artist.isNullOrBlank()) {
                        Text(collection.artist!!, color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    Text(
                        "${collection.releaseYear ?: ""} • ${collection.ownedTrackCount} of ${collection.totalTrackCount} on server".trim(' ', '•'),
                        color = colors.muted,
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onPlayCollection,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Play", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onToggleExplicitDownload,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.border),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.text),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        if (collection.isExplicitlyDownloaded) Icons.Rounded.CloudDone else Icons.Rounded.Download,
                        contentDescription = null,
                        tint = if (collection.isExplicitlyDownloaded) colors.accent else colors.muted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (collection.isExplicitlyDownloaded) "Downloaded" else "Download", fontSize = 13.sp)
                }
            }

            if (collection.missingTrackCount > 0) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    onClick = { if (!allMissingQueued) onRequestFullAlbum() },
                    shape = RoundedCornerShape(12.dp),
                    color = if (allMissingQueued) colors.accentSoft else colors.surface,
                    border = BorderStroke(1.dp, if (allMissingQueued) colors.accent else colors.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (allMissingQueued) "Acquiring ${collection.missingTrackCount} missing tracks" else "${collection.missingTrackCount} tracks missing from album",
                            color = if (allMissingQueued) colors.accent else colors.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (allMissingQueued) "Opus 160" else "Request Full Album",
                            color = colors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = colors.border, thickness = 1.dp)
        }

        items(tracks, key = { it.id }) { track ->
            val isPlayingThis = track.id == currentTrackId
            if (track.isAvailableOnJellyfin) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlayTrack(track) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text(
                            "${track.trackNumber}",
                            color = if (isPlayingThis) colors.accent else colors.muted,
                            fontSize = 12.sp,
                            fontWeight = if (isPlayingThis) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.width(28.dp)
                        )
                        Text(
                            track.title,
                            color = if (isPlayingThis) colors.accent else colors.text,
                            fontSize = 14.sp,
                            fontWeight = if (isPlayingThis) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(formatDuration(track.durationMs), color = colors.muted, fontSize = 12.sp)
                }
            } else {
                // Grayed-out missing track (#484852) with 1-tap Soulseek single-song request
                val queued = track.acquisitionState != AcquisitionState.NOT_REQUESTED
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text("${track.trackNumber}", color = colors.disabled, fontSize = 12.sp, modifier = Modifier.width(28.dp))
                        Text(track.title, color = colors.disabled, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        onClick = { if (!queued) onRequestSingleTrack(track) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (queued) colors.accentSoft else colors.surface,
                        border = BorderStroke(1.dp, if (queued) colors.accent else colors.border)
                    ) {
                        Text(
                            text = if (queued) "Queued" else "Get",
                            color = if (queued) colors.accent else colors.muted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp)
        }
    }
}

@Composable
private fun PanaBottomChrome(
    state: PanaUiState,
    onSelectTab: (PanaTab) -> Unit,
    onOpenNowPlaying: () -> Unit,
    onTogglePlay: () -> Unit,
    onArtworkLoaded: (String, android.graphics.Bitmap?) -> Unit
) {
    val colors = LocalPanaColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.bg)
            .navigationBarsPadding()
    ) {
        val current = state.playback.currentTrack
        if (current != null) {
            Surface(
                onClick = onOpenNowPlaying,
                shape = RoundedCornerShape(12.dp),
                color = colors.chrome,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            PanaArtwork(
                                coverUrl = current.coverUrl,
                                size = 36.dp,
                                cornerRadius = 8.dp,
                                onBitmapLoaded = { bmp -> onArtworkLoaded(current.id, bmp) }
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(current.title, color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(current.artist, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        IconButton(onClick = onTogglePlay) {
                            Icon(
                                if (state.playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = colors.text
                            )
                        }
                    }
                    // Thin 2dp dynamic-accent progress hairline
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(colors.border)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.42f)
                                .height(2.dp)
                                .background(colors.accent)
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.border, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.chrome)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            listOf(
                Triple(PanaTab.HOME, "Home", Icons.Rounded.Home),
                Triple(PanaTab.SEARCH, "Search", Icons.Rounded.Search),
                Triple(PanaTab.LIBRARY, "Library", Icons.Rounded.LibraryMusic)
            ).forEach { (tab, label, icon) ->
                val active = state.activeTab == tab
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelectTab(tab) }
                        .padding(vertical = 4.dp)
                ) {
                    Icon(icon, contentDescription = label, tint = if (active) colors.accent else colors.muted, modifier = Modifier.size(21.dp))
                    Spacer(Modifier.height(2.dp))
                    Text(label, color = if (active) colors.accent else colors.muted, fontSize = 12.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun NowPlayingOverlay(
    track: Track,
    isPlaying: Boolean,
    onDismiss: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit
) {
    val colors = LocalPanaColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onDismiss, shape = RoundedCornerShape(10.dp), color = colors.surface, border = BorderStroke(1.dp, colors.border)) {
                Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
                    Text("Close", color = colors.muted, fontSize = 12.sp)
                }
            }
            Surface(shape = RoundedCornerShape(10.dp), color = colors.surface, border = BorderStroke(1.dp, colors.border)) {
                Text("Opus 160 • Direct", color = colors.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            PanaArtwork(
                coverUrl = track.coverUrl,
                size = 250.dp,
                cornerRadius = 16.dp
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(track.title, color = colors.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${track.artist} — ${track.albumTitle}", color = colors.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onPrev) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = colors.text, modifier = Modifier.size(32.dp))
                }
                Surface(
                    onClick = onTogglePlay,
                    shape = CircleShape,
                    color = colors.accent,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(32.dp))
                    }
                }
                IconButton(onClick = onNext) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = colors.text, modifier = Modifier.size(32.dp))
                }
            }
        }

        HorizontalDivider(color = colors.border, thickness = 1.dp)
    }
}

@Composable
private fun ShareImportSheet(
    url: String,
    onDismiss: () -> Unit,
    onConfirm: (Boolean, Boolean) -> Unit
) {
    val colors = LocalPanaColors.current
    var queueMissing by remember { mutableStateOf(true) }
    var pinOffline by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg.copy(alpha = 0.72f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = colors.chrome,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {}
                .navigationBarsPadding()
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Import Shared Playlist", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(url, color = colors.text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = queueMissing,
                        onCheckedChange = { queueMissing = it },
                        colors = CheckboxDefaults.colors(checkedColor = colors.accent)
                    )
                    Text("Acquire missing songs via Soulseek (Opus 160)", color = colors.text, fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = pinOffline,
                        onCheckedChange = { pinOffline = it },
                        colors = CheckboxDefaults.colors(checkedColor = colors.accent)
                    )
                    Text("Mark playlist as Downloaded offline", color = colors.text, fontSize = 13.sp)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.weight(1f)
                    ) { Text("Cancel", color = colors.muted) }
                    Button(
                        onClick = { onConfirm(queueMissing, pinOffline) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                        modifier = Modifier.weight(1f)
                    ) { Text("Import") }
                }
            }
        }
    }
}

@Composable
private fun JellyfinLoginOverlay(
    isLoading: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onLogin: (String, String, String) -> Unit
) {
    val colors = LocalPanaColors.current
    var serverUrl by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg.copy(alpha = 0.85f))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.chrome,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Connect to Jellyfin", color = colors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("Single login connects both Jellyfin 12.4 and Pana Connect.", color = colors.muted, fontSize = 12.sp)

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("Server URL", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password", fontSize = 12.sp) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (error != null) {
                    Text(error, color = colors.accent, fontSize = 12.sp)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) {
                        Text("Later", color = colors.muted)
                    }
                    Button(
                        onClick = { onLogin(serverUrl, username, password) },
                        enabled = !isLoading,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isLoading) "Connecting..." else "Sign In")
                    }
                }
            }
        }
    }
}

@Composable
private fun PanaArtwork(
    coverUrl: String?,
    size: Dp,
    cornerRadius: Dp,
    onBitmapLoaded: ((android.graphics.Bitmap?) -> Unit)? = null
) {
    val colors = LocalPanaColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val context = LocalContext.current

    Box(
        modifier = Modifier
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
                    .allowHardware(false) // Required so Palette can sample pixels on Android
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
                tint = colors.accent,
                modifier = Modifier.size(size * 0.42f)
            )
        }
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
