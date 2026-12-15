package app.pana.mobile.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.pana.core.model.AcquisitionState
import app.pana.core.model.CollectionKind
import app.pana.core.model.ImportedPlaylistPreview
import app.pana.core.model.JellyfinSession
import app.pana.core.model.MusicCollection
import app.pana.core.model.OfflineAudioConfig
import app.pana.core.model.Track
import app.pana.core.network.PanaApiClient
import app.pana.core.offline.AtomicOfflinePlan
import app.pana.core.offline.AtomicOfflinePlanner
import app.pana.core.offline.OfflineCollectionUnit
import app.pana.core.offline.OfflineTrackSize
import app.pana.core.playback.PanaPlayerController
import app.pana.core.playback.PlaybackState
import app.pana.mobile.ui.theme.AlbumAccentExtractor
import app.pana.mobile.ui.theme.DefaultPanaFallbackAccent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

enum class PanaTab {
    HOME,
    SEARCH,
    LIBRARY
}

data class PanaUiState(
    val session: JellyfinSession? = null,
    val activeTab: PanaTab = PanaTab.HOME,
    val selectedCollectionId: String? = null,
    val collections: List<MusicCollection> = emptyList(),
    val playback: PlaybackState = PlaybackState(),
    val dynamicAlbumAccentEnabled: Boolean = true,
    val currentAccent: Color = DefaultPanaFallbackAccent,
    val offlineConfig: OfflineAudioConfig = OfflineAudioConfig(),
    val offlinePlan: AtomicOfflinePlan? = null,
    val searchQuery: String = "",
    val isSearchingRemote: Boolean = false,
    val localSearchHits: List<Track> = emptyList(),
    val remoteSearchHits: List<Track> = emptyList(),
    val hideUnavailableTracks: Boolean = false,
    val incomingShareUrl: String? = null,
    val importedPreview: ImportedPlaylistPreview? = null,
    val showLoginDialog: Boolean = false,
    val loginError: String? = null,
    val isLoggingIn: Boolean = false,
    val snackbarMessage: String? = null
)

class PanaViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("pana_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val api = PanaApiClient()
    private val player = PanaPlayerController(application)
    private var searchJob: Job? = null

    // Simulated album cover swatches for preview/demo tracks without network covers
    private val previewTrackAccents = mapOf(
        "ram" to Color(0xFFE88778),
        "m83" to Color(0xFF9B8AFB),
        "curr" to Color(0xFFE85D9E),
        "bw" to DefaultPanaFallbackAccent // B&W cover falls back to #E88778
    )

    private val _uiState = MutableStateFlow(PanaUiState())
    val uiState: StateFlow<PanaUiState> = _uiState.asStateFlow()

    init {
        restorePersistedPreferences()
        if (_uiState.value.session != null) {
            refreshRemoteLibrary(_uiState.value.session!!)
        } else {
            loadStarterCollections()
        }
        viewModelScope.launch {
            player.state.collect { playbackState ->
                _uiState.update { state ->
                    val resolvedAccent = resolveAccentForTrack(
                        track = playbackState.currentTrack,
                        dynamicEnabled = state.dynamicAlbumAccentEnabled,
                        currentAccent = state.currentAccent
                    )
                    state.copy(playback = playbackState, currentAccent = resolvedAccent)
                }
            }
        }
    }

    private fun restorePersistedPreferences() {
        runCatching {
            prefs.getString("offline_config", null)?.let { raw ->
                val cfg = json.decodeFromString<OfflineAudioConfig>(raw)
                _uiState.update { it.copy(offlineConfig = cfg) }
            }
            prefs.getString("jellyfin_session", null)?.let { raw ->
                val sess = json.decodeFromString<JellyfinSession>(raw)
                _uiState.update { it.copy(session = sess) }
            }
        }
    }

    private fun persistSession(session: JellyfinSession?) {
        prefs.edit().apply {
            if (session == null) remove("jellyfin_session")
            else putString("jellyfin_session", json.encodeToString(session))
        }.apply()
    }

    private fun persistOfflineConfig(config: OfflineAudioConfig) {
        prefs.edit().putString("offline_config", json.encodeToString(config)).apply()
    }

    private fun refreshRemoteLibrary(session: JellyfinSession) {
        viewModelScope.launch {
            val bridgeOk = api.checkPanaConnectAvailable(session)
            val updatedSession = session.copy(panaConnectAvailable = bridgeOk)
            persistSession(updatedSession)
            _uiState.update { it.copy(session = updatedSession) }

            api.fetchLibraryCollections(updatedSession).onSuccess { remoteCols ->
                if (remoteCols.isNotEmpty()) {
                    _uiState.update { it.copy(collections = remoteCols) }
                    recomputeOfflinePlan()
                }
            }
        }
    }

    fun selectTab(tab: PanaTab) {
        _uiState.update { it.copy(activeTab = tab, selectedCollectionId = null) }
    }

    fun openCollection(collectionId: String) {
        _uiState.update { it.copy(selectedCollectionId = collectionId) }
        val session = _uiState.value.session ?: return
        val col = _uiState.value.collections.firstOrNull { it.id == collectionId } ?: return

        viewModelScope.launch {
            // 1. Always load owned tracks directly from Jellyfin 12.4 for immediate playback
            api.fetchJellyfinCollectionTracks(session, col).onSuccess { ownedTracks ->
                _uiState.update { s ->
                    s.copy(collections = s.collections.map {
                        if (it.id == col.id) it.copy(
                            tracks = if (it.tracks.size > ownedTracks.size) it.tracks else ownedTracks,
                            ownedTrackCount = ownedTracks.size,
                            totalTrackCount = maxOf(it.totalTrackCount, ownedTracks.size)
                        ) else it
                    })
                }
                recomputeOfflinePlan()
            }

            // 2. If Pana Connect is active on an Album, overlay full partial-album tracklist with grayed-out missing songs
            if (col.kind == CollectionKind.ALBUM && session.panaConnectAvailable) {
                api.fetchPartialAlbum(session, col).onSuccess { enriched ->
                    _uiState.update { s ->
                        s.copy(collections = s.collections.map { if (it.id == enriched.id) enriched else it })
                    }
                    recomputeOfflinePlan()
                }
            }
        }
    }

    fun closeCollection() {
        _uiState.update { it.copy(selectedCollectionId = null) }
    }

    fun playCollection(collection: MusicCollection, startTrackId: String? = null) {
        player.playTracks(collection.tracks, startTrackId)
    }

    fun playSingleTrack(track: Track) {
        if (!track.isAvailableOnJellyfin) return
        player.playTracks(listOf(track), track.id)
    }

    fun togglePlayPause() = player.togglePlayPause()
    fun skipNext() = player.skipNext()
    fun skipPrevious() = player.skipPrevious()
    fun seekTo(ms: Long) = player.seekTo(ms)

    fun toggleDynamicAlbumAccent() {
        _uiState.update { s ->
            val enabled = !s.dynamicAlbumAccentEnabled
            val accent = resolveAccentForTrack(s.playback.currentTrack, enabled, s.currentAccent)
            s.copy(dynamicAlbumAccentEnabled = enabled, currentAccent = accent)
        }
    }

    fun onArtworkBitmapLoaded(trackId: String, bitmap: Bitmap?) {
        val state = _uiState.value
        if (!state.dynamicAlbumAccentEnabled) return
        if (state.playback.currentTrack?.id != trackId) return
        val extracted = AlbumAccentExtractor.extractAccentOrFallback(bitmap, DefaultPanaFallbackAccent)
        _uiState.update { it.copy(currentAccent = extracted) }
    }

    fun toggleHideUnavailable() {
        _uiState.update { it.copy(hideUnavailableTracks = !it.hideUnavailableTracks) }
    }

    fun toggleExplicitCollectionDownload(collectionId: String) {
        _uiState.update { s ->
            val updated = s.collections.map { col ->
                if (col.id == collectionId) col.copy(isExplicitlyDownloaded = !col.isExplicitlyDownloaded) else col
            }
            s.copy(collections = updated)
        }
        recomputeOfflinePlan()
        val col = _uiState.value.collections.firstOrNull { it.id == collectionId }
        if (col != null) {
            showMessage(
                if (col.isExplicitlyDownloaded) "Downloaded \"${col.title}\" (exempt from slider)"
                else "Removed explicit download for \"${col.title}\""
            )
        }
    }

    fun updateOfflineConfig(transform: (OfflineAudioConfig) -> OfflineAudioConfig) {
        val next = transform(_uiState.value.offlineConfig)
        persistOfflineConfig(next)
        _uiState.update { it.copy(offlineConfig = next) }
        recomputeOfflinePlan()
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        val q = query.trim().lowercase()

        // Tier 0 (<5ms): instant local match across cached tracks
        val allLocal = _uiState.value.collections
            .flatMap { it.tracks }
            .filter { it.isAvailableOnJellyfin }
            .distinctBy { it.id }

        val localHits = if (q.isEmpty()) {
            allLocal.take(6)
        } else {
            allLocal.filter {
                it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.albumTitle.lowercase().contains(q)
            }
        }
        _uiState.update { it.copy(localSearchHits = localHits) }

        // Tier 1 (250ms debounce): Pana Connect global catalog search
        searchJob?.cancel()
        if (q.isEmpty()) {
            _uiState.update { it.copy(remoteSearchHits = sampleRemoteCatalog, isSearchingRemote = false) }
            return
        }

        searchJob = viewModelScope.launch {
            delay(250L)
            val session = _uiState.value.session
            if (session != null && session.panaConnectAvailable) {
                _uiState.update { it.copy(isSearchingRemote = true) }
                api.universalSearch(session, query)
                    .onSuccess { res ->
                        _uiState.update { it.copy(remoteSearchHits = res.remoteTracks, isSearchingRemote = false) }
                    }
                    .onFailure {
                        _uiState.update { it.copy(isSearchingRemote = false) }
                    }
            } else {
                val filteredRemote = sampleRemoteCatalog.filter {
                    it.title.lowercase().contains(q) ||
                        it.artist.lowercase().contains(q) ||
                        it.albumTitle.lowercase().contains(q)
                }
                _uiState.update { it.copy(remoteSearchHits = filteredRemote, isSearchingRemote = false) }
            }
        }
    }

    fun requestMissingTrack(track: Track) {
        markTrackQueuedLocally(track.id)
        val session = _uiState.value.session
        if (session != null && session.panaConnectAvailable) {
            viewModelScope.launch {
                api.requestTrackAcquisition(session, track)
                    .onSuccess { showMessage("Queued \"${track.title}\" via Soulseek") }
                    .onFailure { showMessage("Failed to queue track: ${it.message}") }
            }
        } else {
            showMessage("Queued \"${track.title}\" via Pana (Opus 160)")
        }
    }

    fun requestFullAlbum(album: MusicCollection) {
        _uiState.update { s ->
            s.copy(collections = s.collections.map { col ->
                if (col.id != album.id) col else col.copy(
                    tracks = col.tracks.map { t ->
                        if (t.isAvailableOnJellyfin) t else t.copy(acquisitionState = AcquisitionState.QUEUED)
                    }
                )
            })
        }
        val session = _uiState.value.session
        if (session != null && session.panaConnectAvailable) {
            viewModelScope.launch {
                api.requestAlbumAcquisition(session, album)
                    .onSuccess { showMessage("Requested full album \"${album.title}\"") }
                    .onFailure { showMessage("Album request failed: ${it.message}") }
            }
        } else {
            showMessage("Requested ${album.missingTrackCount} missing tracks for \"${album.title}\"")
        }
    }

    /** Level 1 Playlist Import: called from Android OS Share Sheet Intent.ACTION_SEND or "+ New Playlist". */
    fun onExternalPlaylistUrlReceived(rawText: String) {
        val url = Regex("""https?://\S+""").find(rawText)?.value ?: return
        if (!url.contains("spotify.com/", ignoreCase = true) &&
            !url.contains("music.apple.com/", ignoreCase = true)
        ) return
        _uiState.update { it.copy(incomingShareUrl = url) }
    }

    fun dismissShareImport() {
        _uiState.update { it.copy(incomingShareUrl = null, importedPreview = null) }
    }

    fun confirmPlaylistImport(url: String, customName: String?, queueMissing: Boolean, pinOffline: Boolean) {
        val session = _uiState.value.session
        if (session != null && session.panaConnectAvailable) {
            viewModelScope.launch {
                api.importExternalPlaylist(session, url, queueMissing, customName)
                    .onSuccess { preview ->
                        val imported = MusicCollection(
                            id = "imp_${UUID.randomUUID().toString().take(8)}",
                            kind = CollectionKind.PLAYLIST,
                            title = preview.playlistName,
                            subtitle = "${preview.matchedCount}/${preview.totalTracks} available",
                            totalTrackCount = preview.totalTracks,
                            ownedTrackCount = preview.matchedCount,
                            isExplicitlyDownloaded = pinOffline,
                            lastAccessedEpochMs = System.currentTimeMillis(),
                            tracks = preview.tracks
                        )
                        _uiState.update {
                            it.copy(
                                collections = listOf(imported) + it.collections,
                                incomingShareUrl = null,
                                activeTab = PanaTab.LIBRARY
                            )
                        }
                        recomputeOfflinePlan()
                        showMessage("Imported \"${preview.playlistName}\"")
                    }
                    .onFailure { showMessage("Import failed: ${it.message}") }
            }
        } else {
            val platform = if (url.contains("apple.com", ignoreCase = true)) "Apple Music" else "Spotify"
            val name = customName?.takeIf { it.isNotBlank() } ?: "Night Drive ($platform)"
            val imported = MusicCollection(
                id = "imp_${UUID.randomUUID().toString().take(8)}",
                kind = CollectionKind.PLAYLIST,
                title = name,
                subtitle = if (queueMissing) "18 tracks • 5 queued via Soulseek" else "18 tracks • 13 available",
                totalTrackCount = 18,
                ownedTrackCount = 13,
                isExplicitlyDownloaded = pinOffline,
                lastAccessedEpochMs = System.currentTimeMillis(),
                tracks = listOf(
                    Track("imp_1", "Midnight City", "M83", "Hurry Up, We're Dreaming", "m83", 1, 1, 243_000L, isAvailableOnJellyfin = true),
                    Track("imp_2", "Nightcall", "Kavinsky", "OutRun", null, 1, 2, 258_000L, isAvailableOnJellyfin = false, acquisitionState = if (queueMissing) AcquisitionState.QUEUED else AcquisitionState.NOT_REQUESTED)
                )
            )
            _uiState.update {
                it.copy(
                    collections = listOf(imported) + it.collections,
                    incomingShareUrl = null,
                    activeTab = PanaTab.LIBRARY
                )
            }
            recomputeOfflinePlan()
            showMessage("Imported \"$name\"")
        }
    }

    fun createPlaylistOrImport(input: String) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return
        if (trimmed.contains("spotify.com/", ignoreCase = true) || trimmed.contains("music.apple.com/", ignoreCase = true)) {
            onExternalPlaylistUrlReceived(trimmed)
            return
        }
        val created = MusicCollection(
            id = "pl_${UUID.randomUUID().toString().take(8)}",
            kind = CollectionKind.PLAYLIST,
            title = trimmed,
            subtitle = "0 tracks",
            totalTrackCount = 0,
            ownedTrackCount = 0,
            lastAccessedEpochMs = System.currentTimeMillis()
        )
        _uiState.update { it.copy(collections = listOf(created) + it.collections) }
        recomputeOfflinePlan()
        showMessage("Created playlist \"$trimmed\"")
    }

    fun openLoginDialog(open: Boolean) {
        _uiState.update { it.copy(showLoginDialog = open, loginError = null) }
    }

    fun loginToJellyfin(serverUrl: String, username: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoggingIn = true, loginError = null) }
            val deviceId = "pana-android-${UUID.randomUUID().toString().take(8)}"
            api.authenticateJellyfin(serverUrl, username, password, deviceId)
                .onSuccess { session ->
                    persistSession(session)
                    _uiState.update { it.copy(session = session, isLoggingIn = false, showLoginDialog = false) }
                    showMessage(
                        if (session.panaConnectAvailable) "Connected to Jellyfin + Pana Connect"
                        else "Connected to Jellyfin (Pana Connect plugin not detected)"
                    )
                    api.fetchLibraryCollections(session).onSuccess { remoteCols ->
                        if (remoteCols.isNotEmpty()) {
                            _uiState.update { it.copy(collections = remoteCols) }
                            recomputeOfflinePlan()
                        }
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoggingIn = false, loginError = err.message ?: "Login failed") }
                }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    private fun markTrackQueuedLocally(trackId: String) {
        _uiState.update { s ->
            s.copy(
                collections = s.collections.map { col ->
                    col.copy(tracks = col.tracks.map { t ->
                        if (t.id == trackId) t.copy(acquisitionState = AcquisitionState.QUEUED) else t
                    })
                },
                remoteSearchHits = s.remoteSearchHits.map { t ->
                    if (t.id == trackId) t.copy(acquisitionState = AcquisitionState.QUEUED) else t
                }
            )
        }
    }

    private fun resolveAccentForTrack(track: Track?, dynamicEnabled: Boolean, currentAccent: Color): Color {
        if (!dynamicEnabled || track == null) return DefaultPanaFallbackAccent
        return previewTrackAccents[track.albumId] ?: currentAccent
    }

    private fun recomputeOfflinePlan() {
        val state = _uiState.value
        val units = state.collections.map { col ->
            OfflineCollectionUnit(
                id = col.id,
                kind = col.kind,
                isExplicitlyDownloaded = col.isExplicitlyDownloaded,
                lastAccessedEpochMs = col.lastAccessedEpochMs,
                tracks = col.tracks
                    .filter { it.isAvailableOnJellyfin }
                    .map { OfflineTrackSize(it.id, it.estimatedSizeBytes) }
            )
        }
        val maxBytes = state.offlineConfig.maxUnpinnedStorageGb.toLong() * 1_000_000_000L
        val plan = AtomicOfflinePlanner.computePlan(
            allCollections = units,
            currentlyOnDiskTrackIds = emptySet(),
            autoDownloadUnpinned = state.offlineConfig.autoDownloadUnpinned,
            maxUnpinnedBytes = maxBytes
        )
        _uiState.update { s ->
            s.copy(
                offlinePlan = plan,
                collections = s.collections.map { col ->
                    col.copy(isAutoCachedOffline = col.id in plan.autoCachedCollectionIds)
                }
            )
        }
    }

    private fun loadStarterCollections() {
        val ramTracks = listOf(
            Track("ram_1", "Give Life Back to Music", "Daft Punk", "Random Access Memories", "ram", 1, 1, 275_000L, isAvailableOnJellyfin = true),
            Track("ram_2", "The Game of Love", "Daft Punk", "Random Access Memories", "ram", 1, 2, 322_000L, isAvailableOnJellyfin = false),
            Track("ram_3", "Giorgio by Moroder", "Daft Punk", "Random Access Memories", "ram", 1, 3, 544_000L, isAvailableOnJellyfin = false),
            Track("ram_4", "Within", "Daft Punk", "Random Access Memories", "ram", 1, 4, 228_000L, isAvailableOnJellyfin = false),
            Track("ram_5", "Instant Crush", "Daft Punk", "Random Access Memories", "ram", 1, 5, 337_000L, isAvailableOnJellyfin = false),
            Track("ram_6", "Lose Yourself to Dance", "Daft Punk", "Random Access Memories", "ram", 1, 6, 353_000L, isAvailableOnJellyfin = true),
            Track("ram_7", "Touch", "Daft Punk", "Random Access Memories", "ram", 1, 7, 498_000L, isAvailableOnJellyfin = false),
            Track("ram_8", "Get Lucky", "Daft Punk", "Random Access Memories", "ram", 1, 8, 369_000L, isAvailableOnJellyfin = true),
            Track("ram_13", "Contact", "Daft Punk", "Random Access Memories", "ram", 1, 13, 383_000L, isAvailableOnJellyfin = true)
        )
        val m83Tracks = listOf(
            Track("m83_1", "Intro", "M83", "Hurry Up, We're Dreaming", "m83", 1, 1, 322_000L, isAvailableOnJellyfin = true),
            Track("m83_2", "Midnight City", "M83", "Hurry Up, We're Dreaming", "m83", 1, 2, 243_000L, isAvailableOnJellyfin = true)
        )
        val currTracks = listOf(
            Track("curr_1", "Let It Happen", "Tame Impala", "Currents", "curr", 1, 1, 467_000L, isAvailableOnJellyfin = true),
            Track("curr_2", "The Less I Know The Better", "Tame Impala", "Currents", "curr", 1, 7, 216_000L, isAvailableOnJellyfin = true)
        )
        val bwTracks = listOf(
            Track("bw_1", "Angel (B&W Cover)", "Massive Attack", "Mezzanine", "bw", 1, 1, 379_000L, isAvailableOnJellyfin = true),
            Track("bw_2", "Teardrop", "Massive Attack", "Mezzanine", "bw", 1, 3, 329_000L, isAvailableOnJellyfin = true)
        )

        val starter = listOf(
            MusicCollection("ram", CollectionKind.ALBUM, "Random Access Memories", "Daft Punk • 4 of 9 available", "Daft Punk", 2013, totalTrackCount = ramTracks.size, ownedTrackCount = 4, isExplicitlyDownloaded = true, lastAccessedEpochMs = 4000L, tracks = ramTracks),
            MusicCollection("m83", CollectionKind.ALBUM, "Hurry Up, We're Dreaming", "M83", "M83", 2011, totalTrackCount = m83Tracks.size, ownedTrackCount = 2, isExplicitlyDownloaded = true, lastAccessedEpochMs = 3000L, tracks = m83Tracks),
            MusicCollection("pl_synth", CollectionKind.PLAYLIST, "Late Night Synth", "Auto-cached first", totalTrackCount = 2, ownedTrackCount = 2, isExplicitlyDownloaded = false, lastAccessedEpochMs = 5000L, tracks = currTracks),
            MusicCollection("bw", CollectionKind.ALBUM, "Mezzanine (B&W Cover)", "Massive Attack", "Massive Attack", 1998, totalTrackCount = bwTracks.size, ownedTrackCount = 2, isExplicitlyDownloaded = false, lastAccessedEpochMs = 2000L, tracks = bwTracks)
        )

        _uiState.update {
            it.copy(
                collections = starter,
                localSearchHits = starter.flatMap { c -> c.tracks }.filter { t -> t.isAvailableOnJellyfin }.take(6),
                remoteSearchHits = sampleRemoteCatalog
            )
        }
        recomputeOfflinePlan()
        player.playTracks(ramTracks, "ram_8")
    }

    override fun onCleared() {
        player.release()
        super.onCleared()
    }

    companion object {
        private val sampleRemoteCatalog = listOf(
            Track("ext_1", "Nightcall", "Kavinsky", "OutRun", durationMs = 258_000L, isAvailableOnJellyfin = false),
            Track("ext_2", "Veridis Quo", "Daft Punk", "Discovery", durationMs = 345_000L, isAvailableOnJellyfin = false),
            Track("ext_3", "Resonance", "HOME", "Odyssey", durationMs = 212_000L, isAvailableOnJellyfin = false)
        )
    }
}
