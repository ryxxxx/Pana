package app.pana.mobile.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import app.pana.core.database.CollectionTrackCrossRef
import app.pana.core.database.PanaDatabase
import app.pana.core.database.toDomain
import app.pana.core.database.toEntity
import app.pana.core.model.AcquisitionJob
import app.pana.core.model.AcquisitionKind
import app.pana.core.model.AcquisitionState
import app.pana.core.model.AlbumEdition
import app.pana.core.model.ArtistProfile
import app.pana.core.model.CollectionKind
import app.pana.core.model.ImportedPlaylistPreview
import app.pana.core.model.JellyfinSession
import app.pana.core.model.MusicCollection
import app.pana.core.model.OfflineAudioConfig
import app.pana.core.model.OfflineDownloadMode
import app.pana.core.model.SMART_FAVOURITES_PLAYLIST_ID
import app.pana.core.model.ServerAudioSettings
import app.pana.core.model.SlskdCandidateFile
import app.pana.core.model.SlskdCandidateResults
import app.pana.core.model.SlskdFolderCandidate
import app.pana.core.model.Track
import app.pana.core.model.TrackLyrics
import app.pana.core.network.PanaApiClient
import app.pana.core.network.QuickConnectChallenge
import app.pana.core.network.ServerProbeResult
import app.pana.core.offline.AtomicOfflinePlan
import app.pana.core.offline.AtomicOfflinePlanner
import app.pana.core.offline.OfflineCollectionUnit
import app.pana.core.offline.OfflineTrackSize
import app.pana.core.playback.PanaPlayerController
import app.pana.core.playback.PlaybackState
import app.pana.core.playback.SecureSessionStore
import app.pana.mobile.R
import app.pana.mobile.offline.PanaExternalExporter
import app.pana.mobile.offline.PanaOfflineSyncWorker
import app.pana.mobile.ui.theme.AlbumAccentExtractor
import app.pana.mobile.ui.theme.DefaultPanaFallbackAccent
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

enum class PanaTab {
    HOME,
    SEARCH,
    LIBRARY
}

enum class LibrarySortMode {
    RECENT,
    TITLE,
    ARTIST,
    YEAR
}

enum class SleepTimerMode {
    OFF,
    MIN_15,
    MIN_30,
    MIN_60,
    END_OF_TRACK
}

sealed interface PanaRoute {
    data class Tab(val tab: PanaTab) : PanaRoute
    data class CollectionDetail(val collectionId: String) : PanaRoute
    data class ArtistDetail(val artistName: String) : PanaRoute
    data object Settings : PanaRoute
}

data class ArtistDetailUiState(
    val artistName: String,
    val profile: ArtistProfile? = null,
    val ownedAlbums: List<MusicCollection> = emptyList(),
    val remoteAlbums: List<MusicCollection> = emptyList(),
    val localTracks: List<Track> = emptyList(),
    val remoteTracks: List<Track> = emptyList(),
    val isLoadingRemote: Boolean = false
)

data class ServerDeleteTarget(
    val id: String,
    val title: String,
    val isCollection: Boolean
)

data class PendingStorageLimitChange(
    val targetGb: Int,
    val tracksToRemove: Int,
    val bytesToFree: Long
)

data class ExportProgressState(
    val label: String,
    val completed: Int,
    val total: Int
)

data class EditionPickerContext(
    val album: MusicCollection,
    val isLoading: Boolean = true,
    val editions: List<AlbumEdition> = emptyList()
)

data class CandidatePickerContext(
    val isAlbum: Boolean,
    val title: String,
    val artist: String,
    val albumTitle: String?,
    val mbReleaseGroupId: String? = null,
    val mbRecordingId: String? = null,
    val releaseYear: Int? = null,
    val isLoading: Boolean = true,
    val results: SlskdCandidateResults? = null
)

@Serializable
private data class PlaybackSnapshot(
    val queue: List<Track>,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffleEnabled: Boolean
)

enum class OnboardingStep {
    SERVER_URL,
    AUTH
}

enum class AuthMethod {
    QUICK_CONNECT,
    PASSWORD
}

data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.SERVER_URL,
    val serverUrlInput: String = "",
    val isProbingServer: Boolean = false,
    val serverProbe: ServerProbeResult? = null,
    val authMethod: AuthMethod = AuthMethod.QUICK_CONNECT,
    val quickConnectChallenge: QuickConnectChallenge? = null,
    val isStartingQuickConnect: Boolean = false,
    val isWaitingQuickConnectApproval: Boolean = false,
    val isAuthenticating: Boolean = false,
    val authError: String? = null
)

data class PanaUiState(
    val session: JellyfinSession? = null,
    val onboarding: OnboardingUiState = OnboardingUiState(),
    val backStack: List<PanaRoute> = listOf(PanaRoute.Tab(PanaTab.HOME)),
    val collections: List<MusicCollection> = emptyList(),
    val recentlyPlayedAlbums: List<MusicCollection> = emptyList(),
    val discoverAlbums: List<MusicCollection> = emptyList(),
    val previewRemoteAlbum: MusicCollection? = null,
    val isLoadingRemoteAlbum: Boolean = false,
    val artistDetail: ArtistDetailUiState? = null,
    val isLoadingLibrary: Boolean = false,
    val isRefreshingLibrary: Boolean = false,
    val librarySortMode: LibrarySortMode = LibrarySortMode.RECENT,
    val playback: PlaybackState = PlaybackState(),
    val currentLyrics: TrackLyrics? = null,
    val isLoadingLyrics: Boolean = false,
    val sleepTimerMode: SleepTimerMode = SleepTimerMode.OFF,
    val sleepTimerRemainingSec: Int = 0,
    val showSleepTimerSheet: Boolean = false,
    val currentAccent: Color = DefaultPanaFallbackAccent,
    val offlineConfig: OfflineAudioConfig = OfflineAudioConfig(),
    val serverAudioSettings: ServerAudioSettings = ServerAudioSettings(),
    val offlinePlan: AtomicOfflinePlan? = null,
    val isOfflineSyncRunning: Boolean = false,
    val offlineSyncCompleted: Int = 0,
    val offlineSyncTotal: Int = 0,
    val offlineSyncCurrentTitle: String = "",
    val offlineCachedTrackCount: Int = 0,
    val offlineCachedBytes: Long = 0L,
    val cachedTrackCountByCollection: Map<String, Int> = emptyMap(),
    val activeJobs: List<AcquisitionJob> = emptyList(),
    val allJobs: List<AcquisitionJob> = emptyList(),
    val showActivitySheet: Boolean = false,
    val searchQuery: String = "",
    val recentSearches: List<String> = emptyList(),
    val isSearchingRemote: Boolean = false,
    val localSearchHits: List<Track> = emptyList(),
    val remoteSearchHits: List<Track> = emptyList(),
    val remoteAlbumHits: List<MusicCollection> = emptyList(),
    val hideUnavailableTracks: Boolean = false,
    val incomingShareUrl: String? = null,
    val importedPreview: ImportedPlaylistPreview? = null,
    val isImportingPlaylist: Boolean = false,
    val editionPicker: EditionPickerContext? = null,
    val candidatePicker: CandidatePickerContext? = null,
    val trackPendingPlaylistAdd: Track? = null,
    val playlistPendingEdit: MusicCollection? = null,
    val pendingServerDelete: ServerDeleteTarget? = null,
    val pendingStorageLimitChange: PendingStorageLimitChange? = null,
    val exportProgress: ExportProgressState? = null,
    val showSignOutConfirm: Boolean = false,
    val snackbarMessage: String? = null
) {
    val currentRoute: PanaRoute
        get() = backStack.lastOrNull() ?: PanaRoute.Tab(PanaTab.HOME)

    val activeTab: PanaTab
        get() = backStack.lastOrNull { it is PanaRoute.Tab }?.let { (it as PanaRoute.Tab).tab } ?: PanaTab.HOME

    val selectedCollectionId: String?
        get() = (currentRoute as? PanaRoute.CollectionDetail)?.collectionId

    val selectedArtistName: String?
        get() = (currentRoute as? PanaRoute.ArtistDetail)?.artistName

    val showSettings: Boolean
        get() = currentRoute is PanaRoute.Settings

    val canNavigateBack: Boolean
        get() = backStack.size > 1
}

class PanaViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences("pana_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val dao = PanaDatabase.getInstance(appContext).panaDao()
    private val api = PanaApiClient()
    private val exporter = PanaExternalExporter(appContext, api)
    private val player = PanaPlayerController(appContext)

    private var probeJob: Job? = null
    private var quickConnectPollJob: Job? = null
    private var searchJob: Job? = null
    private var acquisitionPollJob: Job? = null
    private var postAcquisitionRefreshJob: Job? = null
    private var offlineScheduleJob: Job? = null
    private var recomputePlanJob: Job? = null
    private var externalExportJob: Job? = null
    private var lyricsFetchJob: Job? = null
    private var sleepTimerJob: Job? = null
    private val pendingTrackedJobIds = mutableSetOf<String>()
    private var loadedLyricsTrackId: String? = null
    private var sleepEndTrackId: String? = null
    private var lastReportedTrackId: String? = null
    private var lastReportedIsPlaying: Boolean? = null
    private var lastReportedProgressEpochMs: Long = 0L
    private var lastSnapshotSaveEpochMs: Long = 0L

    private val deviceId: String = prefs.getString("device_id", null)
        ?: ("pana-android-" + UUID.randomUUID().toString().take(12)).also {
            prefs.edit().putString("device_id", it).apply()
        }

    private var pinnedCollectionIds: Set<String> =
        prefs.getStringSet("pinned_collection_ids", emptySet()).orEmpty().toSet()

    private var explicitDownloadIds: Set<String> =
        prefs.getStringSet("explicit_download_ids", emptySet()).orEmpty().toSet()

    private val _uiState = MutableStateFlow(PanaUiState())
    val uiState: StateFlow<PanaUiState> = _uiState.asStateFlow()

    init {
        restorePersistedState()
        viewModelScope.launch {
            loadLibraryFromRoom()
            refreshOfflineStorageStats()
            _uiState.value.session?.let { savedSession ->
                PanaOfflineSyncWorker.enqueuePeriodic(appContext, _uiState.value.offlineConfig.wifiOnly)
                refreshRemoteLibrary(savedSession)
                ensureAcquisitionPollerRunning()
            }
        }

        viewModelScope.launch {
            PanaOfflineSyncWorker.observeWorkInfos(appContext).collect { infos ->
                // Prefer an actively RUNNING worker over a queued APPEND_OR_REPLACE follow-up
                // so chaining follow-up work never resets displayed download progress to 0/0.
                val activeInfo = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    ?: infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
                    ?: infos.firstOrNull { it.state == WorkInfo.State.SUCCEEDED }
                    ?: infos.firstOrNull()
                if (activeInfo == null) {
                    _uiState.update { it.copy(isOfflineSyncRunning = false) }
                    return@collect
                }
                val running = activeInfo.state == WorkInfo.State.RUNNING || activeInfo.state == WorkInfo.State.ENQUEUED
                val completed = activeInfo.progress.getInt(PanaOfflineSyncWorker.KEY_COMPLETED, 0)
                val total = activeInfo.progress.getInt(PanaOfflineSyncWorker.KEY_TOTAL, 0)
                val currentTitle = activeInfo.progress.getString(PanaOfflineSyncWorker.KEY_CURRENT_TITLE).orEmpty()

                _uiState.update {
                    it.copy(
                        isOfflineSyncRunning = running,
                        offlineSyncCompleted = if (running) completed else 0,
                        offlineSyncTotal = if (running) total else 0,
                        offlineSyncCurrentTitle = if (running) currentTitle else ""
                    )
                }

                if (activeInfo.state == WorkInfo.State.RUNNING || activeInfo.state == WorkInfo.State.SUCCEEDED) {
                    refreshOfflineStorageStats()
                    if (activeInfo.state == WorkInfo.State.SUCCEEDED) {
                        syncLocalFilePathsIntoMemory()
                        recomputeOfflinePlan()
                    }
                }
            }
        }

        viewModelScope.launch {
            player.state.collect { playbackState ->
                val prevTrackId = _uiState.value.playback.currentTrack?.id
                _uiState.update { state ->
                    val fallbackAccent = if (playbackState.currentTrack == null) {
                        DefaultPanaFallbackAccent
                    } else {
                        state.currentAccent
                    }
                    state.copy(playback = playbackState, currentAccent = fallbackAccent)
                }

                val curTrack = playbackState.currentTrack
                if (curTrack != null && curTrack.id != loadedLyricsTrackId) {
                    loadLyricsForTrack(curTrack)
                } else if (curTrack == null) {
                    loadedLyricsTrackId = null
                    _uiState.update { it.copy(currentLyrics = null, isLoadingLyrics = false) }
                }

                // End-of-track sleep timer check
                if (_uiState.value.sleepTimerMode == SleepTimerMode.END_OF_TRACK &&
                    !sleepEndTrackId.isNullOrBlank() &&
                    prevTrackId == sleepEndTrackId &&
                    curTrack?.id != sleepEndTrackId
                ) {
                    player.pause()
                    sleepEndTrackId = null
                    _uiState.update { it.copy(sleepTimerMode = SleepTimerMode.OFF, sleepTimerRemainingSec = 0) }
                }

                handlePlaybackPersistenceAndReporting(playbackState)
            }
        }
    }

    private fun str(resId: Int, vararg args: Any): String = appContext.getString(resId, *args)

    // -------------------------------------------------------------------------
    // Onboarding Step 1 & Step 2
    // -------------------------------------------------------------------------

    fun onServerUrlChanged(rawUrl: String) {
        _uiState.update { s ->
            s.copy(
                onboarding = s.onboarding.copy(
                    serverUrlInput = rawUrl,
                    serverProbe = null,
                    authError = null
                )
            )
        }
        probeJob?.cancel()
        val trimmed = rawUrl.trim()
        if (trimmed.length < 4 || (!trimmed.contains('.') && !trimmed.contains("localhost", ignoreCase = true) && !trimmed.contains(':'))) {
            _uiState.update { it.copy(onboarding = it.onboarding.copy(isProbingServer = false)) }
            return
        }

        probeJob = viewModelScope.launch {
            _uiState.update { it.copy(onboarding = it.onboarding.copy(isProbingServer = true)) }
            delay(550L)
            val result = api.probeServer(trimmed)
            _uiState.update { s ->
                s.copy(
                    onboarding = s.onboarding.copy(
                        isProbingServer = false,
                        serverProbe = result
                    )
                )
            }
        }
    }

    fun probeServerNow() {
        val raw = _uiState.value.onboarding.serverUrlInput.trim()
        if (raw.isEmpty()) return
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            _uiState.update { it.copy(onboarding = it.onboarding.copy(isProbingServer = true, authError = null)) }
            val result = api.probeServer(raw)
            _uiState.update { s ->
                s.copy(
                    onboarding = s.onboarding.copy(
                        isProbingServer = false,
                        serverProbe = result
                    )
                )
            }
        }
    }

    fun proceedToAuthStep() {
        val probe = _uiState.value.onboarding.serverProbe ?: return
        if (!probe.canProceed) return

        val initialMethod = if (probe.quickConnectEnabled) AuthMethod.QUICK_CONNECT else AuthMethod.PASSWORD
        _uiState.update { s ->
            s.copy(
                onboarding = s.onboarding.copy(
                    step = OnboardingStep.AUTH,
                    authMethod = initialMethod,
                    authError = null,
                    quickConnectChallenge = null
                )
            )
        }

        if (initialMethod == AuthMethod.QUICK_CONNECT) {
            startQuickConnect()
        }
    }

    fun backToServerUrlStep() {
        quickConnectPollJob?.cancel()
        _uiState.update { s ->
            s.copy(
                onboarding = s.onboarding.copy(
                    step = OnboardingStep.SERVER_URL,
                    quickConnectChallenge = null,
                    isStartingQuickConnect = false,
                    isWaitingQuickConnectApproval = false,
                    authError = null
                )
            )
        }
    }

    fun switchAuthMethod(method: AuthMethod) {
        quickConnectPollJob?.cancel()
        _uiState.update { s ->
            s.copy(
                onboarding = s.onboarding.copy(
                    authMethod = method,
                    authError = null,
                    isWaitingQuickConnectApproval = false
                )
            )
        }
        if (method == AuthMethod.QUICK_CONNECT) {
            startQuickConnect()
        }
    }

    fun startQuickConnect() {
        val probe = _uiState.value.onboarding.serverProbe ?: return
        quickConnectPollJob?.cancel()
        quickConnectPollJob = viewModelScope.launch {
            _uiState.update { s ->
                s.copy(
                    onboarding = s.onboarding.copy(
                        isStartingQuickConnect = true,
                        isWaitingQuickConnectApproval = false,
                        quickConnectChallenge = null,
                        authError = null
                    )
                )
            }

            val initResult = api.initiateQuickConnect(probe.normalizedUrl, deviceId)
            val challenge = initResult.getOrElse { err ->
                _uiState.update { s ->
                    s.copy(
                        onboarding = s.onboarding.copy(
                            isStartingQuickConnect = false,
                            authError = err.message ?: "Failed to start Quick Connect"
                        )
                    )
                }
                return@launch
            }

            _uiState.update { s ->
                s.copy(
                    onboarding = s.onboarding.copy(
                        isStartingQuickConnect = false,
                        isWaitingQuickConnectApproval = true,
                        quickConnectChallenge = challenge
                    )
                )
            }

            while (isActive) {
                delay(2500L)
                val approved = api.isQuickConnectApproved(probe.normalizedUrl, challenge.secret, deviceId)
                if (approved) {
                    _uiState.update { s ->
                        s.copy(
                            onboarding = s.onboarding.copy(
                                isWaitingQuickConnectApproval = false,
                                isAuthenticating = true
                            )
                        )
                    }

                    api.authenticateWithQuickConnect(
                        serverUrl = probe.normalizedUrl,
                        secret = challenge.secret,
                        deviceId = deviceId,
                        serverName = probe.serverName ?: "Jellyfin"
                    ).onSuccess { session ->
                        onLoginSuccess(session)
                    }.onFailure { err ->
                        _uiState.update { s ->
                            s.copy(
                                onboarding = s.onboarding.copy(
                                    isAuthenticating = false,
                                    authError = err.message ?: "Quick Connect sign-in failed"
                                )
                            )
                        }
                    }
                    break
                }
            }
        }
    }

    fun loginWithPassword(username: String, password: String) {
        val probe = _uiState.value.onboarding.serverProbe ?: return
        if (username.isBlank()) {
            _uiState.update { it.copy(onboarding = it.onboarding.copy(authError = "Enter your Jellyfin username")) }
            return
        }

        quickConnectPollJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(onboarding = it.onboarding.copy(isAuthenticating = true, authError = null)) }
            api.authenticateJellyfin(
                serverUrl = probe.normalizedUrl,
                username = username.trim(),
                password = password,
                deviceId = deviceId,
                serverName = probe.serverName ?: "Jellyfin"
            ).onSuccess { session ->
                onLoginSuccess(session)
            }.onFailure { err ->
                _uiState.update { s ->
                    s.copy(
                        onboarding = s.onboarding.copy(
                            isAuthenticating = false,
                            authError = err.message ?: "Login failed"
                        )
                    )
                }
            }
        }
    }

    fun requestSignOut() {
        _uiState.update { it.copy(showSignOutConfirm = true) }
    }

    fun dismissSignOut() {
        _uiState.update { it.copy(showSignOutConfirm = false) }
    }

    fun confirmSignOut() {
        quickConnectPollJob?.cancel()
        acquisitionPollJob?.cancel()
        postAcquisitionRefreshJob?.cancel()
        sleepTimerJob?.cancel()
        lyricsFetchJob?.cancel()
        pendingTrackedJobIds.clear()
        player.stopAndClearAll()
        persistSession(null)

        pinnedCollectionIds = emptySet()
        explicitDownloadIds = emptySet()
        prefs.edit()
            .remove("playback_snapshot")
            .remove("recent_searches")
            .remove("pinned_collection_ids")
            .remove("explicit_download_ids")
            .apply()

        val lastUrl = _uiState.value.session?.serverUrl.orEmpty()
        val keptOfflineCfg = _uiState.value.offlineConfig

        viewModelScope.launch(Dispatchers.IO) {
            dao.clearCrossRefs()
            dao.clearTracks()
            dao.clearCollections()
            val offlineDir = File(appContext.filesDir, "offline_audio")
            if (offlineDir.exists()) {
                offlineDir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }

        _uiState.value = PanaUiState(
            onboarding = OnboardingUiState(serverUrlInput = lastUrl),
            offlineConfig = keptOfflineCfg
        )
        if (lastUrl.isNotBlank()) {
            onServerUrlChanged(lastUrl)
        }
    }

    private fun onLoginSuccess(session: JellyfinSession) {
        quickConnectPollJob?.cancel()
        persistSession(session)
        _uiState.update { s ->
            s.copy(
                session = session,
                onboarding = OnboardingUiState(serverUrlInput = session.serverUrl),
                backStack = listOf(PanaRoute.Tab(PanaTab.HOME))
            )
        }
        showMessage(str(R.string.msg_connected, session.serverName))
        refreshRemoteLibrary(session)
        ensureAcquisitionPollerRunning()
    }

    // -------------------------------------------------------------------------
    // Navigation & Sorting
    // -------------------------------------------------------------------------

    fun selectTab(tab: PanaTab) {
        val target = PanaRoute.Tab(tab)
        _uiState.update { s ->
            if (s.currentRoute == target) return@update s
            val pruned = s.backStack.filterNot { it == target }
            s.copy(backStack = pruned + target)
        }
    }

    fun cycleLibrarySortMode() {
        val next = when (_uiState.value.librarySortMode) {
            LibrarySortMode.RECENT -> LibrarySortMode.TITLE
            LibrarySortMode.TITLE -> LibrarySortMode.ARTIST
            LibrarySortMode.ARTIST -> LibrarySortMode.YEAR
            LibrarySortMode.YEAR -> LibrarySortMode.RECENT
        }
        prefs.edit().putString("library_sort_mode", next.name).apply()
        _uiState.update { it.copy(librarySortMode = next) }
    }

    fun refreshLibraryNow() {
        val session = _uiState.value.session ?: return
        _uiState.update { it.copy(isRefreshingLibrary = true) }
        refreshRemoteLibrary(session)
    }

    fun openSettings(open: Boolean) {
        if (open) {
            viewModelScope.launch {
                refreshOfflineStorageStats()
                val session = _uiState.value.session
                if (session?.isAdmin == true && session.panaConnectAvailable) {
                    api.fetchServerAudioSettings(session).onSuccess { audio ->
                        _uiState.update { it.copy(serverAudioSettings = audio) }
                    }
                }
            }
            _uiState.update { s ->
                if (s.currentRoute == PanaRoute.Settings) s
                else s.copy(backStack = s.backStack + PanaRoute.Settings)
            }
        } else {
            navigateBack()
        }
    }

    fun openCollection(collectionId: String, fallbackCollection: MusicCollection? = null) {
        val state = _uiState.value
        val existingInLibrary = state.collections.firstOrNull { it.id == collectionId }
        val resolvedCol = existingInLibrary
            ?: state.recentlyPlayedAlbums.firstOrNull { it.id == collectionId }
            ?: state.discoverAlbums.firstOrNull { it.id == collectionId }
            ?: state.remoteAlbumHits.firstOrNull { it.id == collectionId }
            ?: state.artistDetail?.ownedAlbums?.firstOrNull { it.id == collectionId }
            ?: state.artistDetail?.remoteAlbums?.firstOrNull { it.id == collectionId }
            ?: fallbackCollection

        if (resolvedCol != null && (resolvedCol.id.startsWith("ext_") || resolvedCol.ownedTrackCount == 0)) {
            openRemoteAlbum(resolvedCol)
            return
        }

        val target = PanaRoute.CollectionDetail(collectionId)
        _uiState.update { s ->
            val nextPreview = if (existingInLibrary == null && resolvedCol != null) resolvedCol else s.previewRemoteAlbum
            s.copy(
                previewRemoteAlbum = nextPreview,
                isLoadingRemoteAlbum = resolvedCol == null,
                backStack = if (s.currentRoute == target) s.backStack else s.backStack + target
            )
        }

        val now = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            dao.setCollectionLastAccessed(collectionId, now)
        }

        val session = _uiState.value.session ?: return
        if (resolvedCol != null) {
            hydrateCollectionDetails(session, resolvedCol)
        } else {
            viewModelScope.launch {
                api.fetchSingleCollection(session, collectionId)
                    .onSuccess { fetched ->
                        _uiState.update { it.copy(previewRemoteAlbum = fetched, isLoadingRemoteAlbum = false) }
                        hydrateCollectionDetails(session, fetched)
                    }
                    .onFailure {
                        _uiState.update { it.copy(isLoadingRemoteAlbum = false) }
                    }
            }
        }
    }

    fun openRemoteAlbum(album: MusicCollection) {
        val existingOwned = _uiState.value.collections.firstOrNull {
            it.kind == CollectionKind.ALBUM &&
                (it.id == album.id || (it.title.equals(album.title, ignoreCase = true) && it.artist.equals(album.artist, ignoreCase = true)))
        }
        if (existingOwned != null) {
            openCollection(existingOwned.id)
            return
        }

        val target = PanaRoute.CollectionDetail(album.id)
        _uiState.update { s ->
            s.copy(
                previewRemoteAlbum = album,
                isLoadingRemoteAlbum = true,
                backStack = if (s.currentRoute == target) s.backStack else s.backStack + target
            )
        }

        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) {
            _uiState.update { it.copy(isLoadingRemoteAlbum = false) }
            return
        }
        viewModelScope.launch {
            api.fetchPartialAlbum(session, album)
                .onSuccess { resolved ->
                    val withJobs = applyJobsToCollections(listOf(resolved), _uiState.value.allJobs).first()
                    _uiState.update {
                        it.copy(
                            previewRemoteAlbum = withJobs,
                            isLoadingRemoteAlbum = false
                        )
                    }
                }
                .onFailure {
                    _uiState.update { it.copy(isLoadingRemoteAlbum = false) }
                }
        }
    }

    fun openArtist(rawArtistName: String) {
        val clean = rawArtistName.trim()
        if (clean.isBlank()) return
        val target = PanaRoute.ArtistDetail(clean)

        fun matchesArtist(artistField: String?, artistsList: List<String> = emptyList()): Boolean {
            if (artistsList.any { it.equals(clean, ignoreCase = true) }) return true
            if (artistField.isNullOrBlank()) return false
            return PanaApiClient.splitArtistsList(artistField).any { it.equals(clean, ignoreCase = true) } ||
                artistField.equals(clean, ignoreCase = true)
        }

        val currentCols = _uiState.value.collections
        val ownedAlbums = currentCols.filter {
            it.kind == CollectionKind.ALBUM && matchesArtist(it.artist)
        }
        val localTracks = currentCols
            .flatMap { it.tracks }
            .filter { it.isAvailableOnJellyfin && matchesArtist(it.artist, it.allArtists) }
            .distinctBy { it.id }

        _uiState.update { s ->
            s.copy(
                artistDetail = ArtistDetailUiState(
                    artistName = clean,
                    ownedAlbums = ownedAlbums,
                    localTracks = localTracks,
                    isLoadingRemote = true
                ),
                backStack = if (s.currentRoute == target) s.backStack else s.backStack + target
            )
        }

        viewModelScope.launch {
            val roomTracks = withContext(Dispatchers.IO) {
                dao.getAllTracks()
                    .map { it.toDomain() }
                    .filter { it.isAvailableOnJellyfin && matchesArtist(it.artist, it.allArtists) }
            }
            val mergedLocal = (localTracks + roomTracks).distinctBy { it.id }
            _uiState.update { s ->
                val cur = s.artistDetail
                if (cur?.artistName.equals(clean, ignoreCase = true)) {
                    s.copy(artistDetail = cur?.copy(localTracks = mergedLocal))
                } else s
            }

            val session = _uiState.value.session
            if (session != null) {
                api.fetchArtistProfile(session, clean).onSuccess { profile ->
                    _uiState.update { s ->
                        val cur = s.artistDetail
                        if (cur?.artistName.equals(clean, ignoreCase = true)) {
                            s.copy(artistDetail = cur?.copy(profile = profile))
                        } else s
                    }
                }
            }

            if (session == null || !session.panaConnectAvailable) {
                _uiState.update { s ->
                    val cur = s.artistDetail
                    if (cur?.artistName.equals(clean, ignoreCase = true)) {
                        s.copy(artistDetail = cur?.copy(isLoadingRemote = false))
                    } else s
                }
                return@launch
            }

            api.universalSearch(session, clean)
                .onSuccess { res ->
                    val ownedTitles = ownedAlbums.map { it.title.lowercase() }.toSet()
                    val remoteAlbums = res.albums.filter {
                        (it.artist.isNullOrBlank() || matchesArtist(it.artist)) &&
                            it.title.lowercase() !in ownedTitles
                    }
                    val allLocal = (mergedLocal + res.localTracks.filter { matchesArtist(it.artist, it.allArtists) }).distinctBy { it.id }
                    val remoteTracks = res.remoteTracks.filter { matchesArtist(it.artist, it.allArtists) }
                    _uiState.update { s ->
                        val cur = s.artistDetail
                        if (cur?.artistName.equals(clean, ignoreCase = true)) {
                            s.copy(
                                artistDetail = cur?.copy(
                                    localTracks = allLocal,
                                    remoteAlbums = remoteAlbums,
                                    remoteTracks = applyJobsToTracks(remoteTracks, s.allJobs),
                                    isLoadingRemote = false
                                )
                            )
                        } else s
                    }
                }
                .onFailure {
                    _uiState.update { s ->
                        val cur = s.artistDetail
                        if (cur?.artistName.equals(clean, ignoreCase = true)) {
                            s.copy(artistDetail = cur?.copy(isLoadingRemote = false))
                        } else s
                    }
                }
        }
    }

    fun openActivitySheet(open: Boolean) {
        _uiState.update { it.copy(showActivitySheet = open) }
        if (open) {
            val session = _uiState.value.session ?: return
            if (!session.panaConnectAvailable) return
            viewModelScope.launch {
                api.fetchAcquisitionJobs(session).onSuccess { jobs ->
                    val active = jobs.filter { it.state != AcquisitionState.COMPLETED && it.state != AcquisitionState.FAILED }
                    active.forEach { pendingTrackedJobIds.add(it.jobId) }
                    _uiState.update { it.copy(allJobs = jobs, activeJobs = active) }
                }
            }
        }
    }

    fun retryFailedJob(job: AcquisitionJob) {
        val session = _uiState.value.session ?: return
        viewModelScope.launch {
            api.retryAcquisitionJob(session, job.jobId)
                .onSuccess { retriedId ->
                    pendingTrackedJobIds.add(retriedId ?: job.jobId)
                    showMessage(str(R.string.msg_track_queued, job.displayTitle))
                    refreshAcquisitionJobs()
                    ensureAcquisitionPollerRunning()
                }
                .onFailure {
                    // Fallback if legacy job entry was pruned
                    if (job.kind == AcquisitionKind.FULL_ALBUM || job.kind == AcquisitionKind.MISSING_ALBUM_TRACKS) {
                        requestFullAlbum(
                            MusicCollection(
                                id = "ext_retry_${job.jobId}",
                                kind = CollectionKind.ALBUM,
                                title = job.displayTitle,
                                subtitle = job.displayArtist,
                                artist = job.displayArtist,
                                totalTrackCount = 0,
                                ownedTrackCount = 0
                            )
                        )
                    } else {
                        requestMissingTrack(
                            Track(
                                id = "retry_${job.jobId}",
                                title = job.displayTitle,
                                artist = job.displayArtist,
                                albumTitle = "",
                                isAvailableOnJellyfin = false
                            )
                        )
                    }
                }
        }
    }

    fun navigateBack(): Boolean {
        val current = _uiState.value.backStack
        if (current.size <= 1) return false
        _uiState.update { it.copy(backStack = current.dropLast(1)) }
        return true
    }

    // -------------------------------------------------------------------------
    // Playback, Queue, Instant Radio, Lyrics & Sleep Timer
    // -------------------------------------------------------------------------

    fun playCollection(collection: MusicCollection, startTrackId: String? = null) {
        if (collection.tracks.isNotEmpty()) {
            player.playTracks(refreshStreamUrls(collection.tracks), startTrackId)
            return
        }
        val session = _uiState.value.session ?: return
        viewModelScope.launch {
            val cachedTracks = withContext(Dispatchers.IO) { dao.getTracksForCollection(collection.id).map { it.toDomain() } }
            if (cachedTracks.isNotEmpty()) {
                player.playTracks(refreshStreamUrls(cachedTracks), startTrackId)
                return@launch
            }
            api.fetchJellyfinCollectionTracks(session, collection).onSuccess { tracks ->
                persistCollectionTracks(collection.id, tracks)
                updateCollectionInState(collection.id) { it.copy(tracks = tracks, ownedTrackCount = tracks.size) }
                player.playTracks(refreshStreamUrls(tracks), startTrackId)
            }
        }
    }

    fun playCollectionShuffled(collection: MusicCollection) {
        if (collection.tracks.isNotEmpty()) {
            player.playTracksShuffled(refreshStreamUrls(collection.tracks))
            return
        }
        val session = _uiState.value.session ?: return
        viewModelScope.launch {
            val cachedTracks = withContext(Dispatchers.IO) { dao.getTracksForCollection(collection.id).map { it.toDomain() } }
            if (cachedTracks.isNotEmpty()) {
                player.playTracksShuffled(refreshStreamUrls(cachedTracks))
                return@launch
            }
            val fetched = if (collection.id == SMART_FAVOURITES_PLAYLIST_ID) {
                api.fetchFavoriteTracks(session)
            } else {
                api.fetchJellyfinCollectionTracks(session, collection)
            }
            fetched.onSuccess { tracks ->
                persistCollectionTracks(collection.id, tracks)
                updateCollectionInState(collection.id) { it.copy(tracks = tracks, ownedTrackCount = tracks.size) }
                player.playTracksShuffled(refreshStreamUrls(tracks))
            }
        }
    }

    fun playSingleTrack(track: Track) {
        if (!track.isAvailableOnJellyfin && track.localFilePath.isNullOrBlank()) return
        player.playTracks(refreshStreamUrls(listOf(track)), track.id)
    }

    fun playTrackNext(track: Track) {
        if (!track.isAvailableOnJellyfin && track.localFilePath.isNullOrBlank()) return
        player.playNext(refreshStreamUrls(listOf(track)).first())
        showMessage(str(R.string.msg_playing_next, track.title))
    }

    fun addTrackToQueue(track: Track) {
        if (!track.isAvailableOnJellyfin && track.localFilePath.isNullOrBlank()) return
        player.addToQueue(refreshStreamUrls(listOf(track)).first())
        showMessage(str(R.string.msg_added_to_queue, track.title))
    }

    fun removeFromQueue(index: Int) {
        player.removeFromQueue(index)
        showMessage(str(R.string.msg_removed_from_queue))
    }

    fun clearUpcomingQueue() {
        player.clearUpcomingQueue()
        showMessage(str(R.string.msg_queue_cleared))
    }

    fun enqueueCollection(collection: MusicCollection) {
        val playable = refreshStreamUrls(collection.tracks.filter { it.isAvailableOnJellyfin || !it.localFilePath.isNullOrBlank() })
        if (playable.isNotEmpty()) {
            playable.forEach { player.addToQueue(it) }
            showMessage(str(R.string.msg_queued_collection, collection.title))
            return
        }
        val session = _uiState.value.session ?: return
        viewModelScope.launch {
            api.fetchJellyfinCollectionTracks(session, collection).onSuccess { tracks ->
                persistCollectionTracks(collection.id, tracks)
                refreshStreamUrls(tracks).forEach { player.addToQueue(it) }
                showMessage(str(R.string.msg_queued_collection, collection.title))
            }
        }
    }

    fun startInstantRadio(seedItemId: String, displayLabel: String) {
        val session = _uiState.value.session ?: return
        if (seedItemId.isBlank() || seedItemId.startsWith("ext_") || seedItemId.startsWith("imp_")) return
        viewModelScope.launch {
            api.fetchInstantMix(session, seedItemId)
                .onSuccess { mix ->
                    if (mix.isNotEmpty()) {
                        val hydrated = mergeWithLocalPaths(mix)
                        player.playTracks(refreshStreamUrls(hydrated))
                        showMessage(str(R.string.msg_radio_started, displayLabel))
                    } else {
                        showMessage("No radio mix tracks available")
                    }
                }
                .onFailure { showMessage(it.message ?: "Radio unavailable") }
        }
    }

    private fun loadLyricsForTrack(track: Track) {
        loadedLyricsTrackId = track.id
        lyricsFetchJob?.cancel()
        lyricsFetchJob = viewModelScope.launch {
            _uiState.update { it.copy(currentLyrics = null, isLoadingLyrics = true) }

            // 1. Check offline cached lyrics file first (<2ms, works completely offline!)
            val offlineLyrics = withContext(Dispatchers.IO) {
                val safeBase = PanaApiClient.safeOfflineBaseName(track.id)
                val f = File(File(appContext.filesDir, "offline_audio"), "$safeBase.lyrics.json")
                if (f.exists()) {
                    runCatching { json.decodeFromString<TrackLyrics>(f.readText()) }.getOrNull()
                } else null
            }
            if (offlineLyrics != null) {
                _uiState.update { it.copy(currentLyrics = offlineLyrics, isLoadingLyrics = false) }
                return@launch
            }

            // 2. Fetch from Jellyfin native /Audio/{id}/Lyrics or Pana Connect LRCLIB
            val session = _uiState.value.session
            if (session == null) {
                _uiState.update { it.copy(isLoadingLyrics = false) }
                return@launch
            }

            api.fetchTrackLyrics(session, track)
                .onSuccess { lyrics ->
                    if (_uiState.value.playback.currentTrack?.id == track.id) {
                        _uiState.update { it.copy(currentLyrics = lyrics, isLoadingLyrics = false) }
                    }
                }
                .onFailure {
                    if (_uiState.value.playback.currentTrack?.id == track.id) {
                        _uiState.update { it.copy(currentLyrics = null, isLoadingLyrics = false) }
                    }
                }
        }
    }

    fun openSleepTimerSheet(open: Boolean) {
        _uiState.update { it.copy(showSleepTimerSheet = open) }
    }

    fun setSleepTimer(mode: SleepTimerMode) {
        sleepTimerJob?.cancel()
        player.setVolume(1f)
        _uiState.update { it.copy(showSleepTimerSheet = false) }

        if (mode == SleepTimerMode.OFF) {
            sleepEndTrackId = null
            _uiState.update { it.copy(sleepTimerMode = SleepTimerMode.OFF, sleepTimerRemainingSec = 0) }
            showMessage(str(R.string.msg_sleep_timer_off))
            return
        }

        if (mode == SleepTimerMode.END_OF_TRACK) {
            sleepEndTrackId = _uiState.value.playback.currentTrack?.id
            _uiState.update { it.copy(sleepTimerMode = SleepTimerMode.END_OF_TRACK, sleepTimerRemainingSec = 0) }
            showMessage(str(R.string.msg_sleep_timer_set, str(R.string.sleep_timer_end_track)))
            return
        }

        sleepEndTrackId = null
        val totalSeconds = when (mode) {
            SleepTimerMode.MIN_15 -> 15 * 60
            SleepTimerMode.MIN_30 -> 30 * 60
            SleepTimerMode.MIN_60 -> 60 * 60
            else -> 0
        }
        val label = when (mode) {
            SleepTimerMode.MIN_15 -> str(R.string.sleep_timer_15m)
            SleepTimerMode.MIN_30 -> str(R.string.sleep_timer_30m)
            SleepTimerMode.MIN_60 -> str(R.string.sleep_timer_60m)
            else -> ""
        }
        _uiState.update { it.copy(sleepTimerMode = mode, sleepTimerRemainingSec = totalSeconds) }
        showMessage(str(R.string.msg_sleep_timer_set, label))

        sleepTimerJob = viewModelScope.launch {
            var rem = totalSeconds
            while (rem > 0 && isActive) {
                delay(1000L)
                rem--
                _uiState.update { it.copy(sleepTimerRemainingSec = rem) }
                if (rem in 1..4) {
                    player.setVolume(rem / 5f)
                }
            }
            if (rem <= 0) {
                player.pause()
                player.setVolume(1f)
                _uiState.update { it.copy(sleepTimerMode = SleepTimerMode.OFF, sleepTimerRemainingSec = 0) }
            }
        }
    }

    fun togglePlayPause() = player.togglePlayPause()
    fun skipNext() = player.skipNext()
    fun skipPrevious() = player.skipPrevious()
    fun seekTo(ms: Long) = player.seekTo(ms)
    fun toggleShuffle() = player.toggleShuffle()
    fun moveQueueItem(fromIndex: Int, toIndex: Int) = player.moveQueueItem(fromIndex, toIndex)
    fun skipToQueueIndex(index: Int) = player.skipToQueueIndex(index)

    fun playTracksList(tracks: List<Track>, startTrackId: String? = null) {
        player.playTracks(refreshStreamUrls(tracks), startTrackId)
    }

    private fun refreshStreamUrls(tracks: List<Track>): List<Track> {
        val session = _uiState.value.session ?: return tracks
        val cfg = _uiState.value.offlineConfig
        return tracks.map { t ->
            if (!t.isAvailableOnJellyfin) t
            else t.copy(
                streamUrl = api.buildAudioStreamUrl(
                    session = session,
                    itemId = t.id,
                    transcodeBitrateKbps = cfg.clientTranscodeBitrateKbps
                )
            )
        }
    }

    fun onArtworkBitmapLoaded(trackId: String, bitmap: Bitmap?) {
        val state = _uiState.value
        if (state.playback.currentTrack?.id != trackId) return
        val extracted = AlbumAccentExtractor.extractAccentOrFallback(bitmap, DefaultPanaFallbackAccent)
        _uiState.update { it.copy(currentAccent = extracted) }
    }

    fun toggleHideUnavailable() {
        _uiState.update { it.copy(hideUnavailableTracks = !it.hideUnavailableTracks) }
    }

    // -------------------------------------------------------------------------
    // Pinning, Decoupled Explicit Downloads, Favourites & Atomic Offline Sync
    // -------------------------------------------------------------------------

    fun togglePinCollection(collectionId: String) {
        val nextPinned = if (collectionId in pinnedCollectionIds) {
            pinnedCollectionIds - collectionId
        } else {
            pinnedCollectionIds + collectionId
        }
        pinnedCollectionIds = nextPinned
        prefs.edit().putStringSet("pinned_collection_ids", nextPinned).apply()

        val isNowPinned = collectionId in nextPinned
        viewModelScope.launch(Dispatchers.IO) { dao.setCollectionPinned(collectionId, isNowPinned) }
        updateCollectionInState(collectionId) { it.copy(isPinned = isNowPinned) }

        val col = _uiState.value.collections.firstOrNull { it.id == collectionId }
        if (col != null) {
            showMessage(if (isNowPinned) str(R.string.msg_pinned, col.title) else str(R.string.msg_unpinned, col.title))
        }
    }

    /**
     * Toggles offline download independently of Jellyfin Favourite status.
     */
    fun toggleExplicitCollectionDownload(collectionId: String) {
        if (collectionId == SMART_FAVOURITES_PLAYLIST_ID) {
            triggerOfflineSyncNow()
            return
        }
        val target = _uiState.value.collections.firstOrNull { it.id == collectionId } ?: return
        val nowDownloaded = collectionId !in explicitDownloadIds && !target.isExplicitlyDownloaded
        explicitDownloadIds = if (nowDownloaded) explicitDownloadIds + collectionId else explicitDownloadIds - collectionId
        prefs.edit().putStringSet("explicit_download_ids", explicitDownloadIds).apply()

        updateCollectionInState(collectionId) { it.copy(isExplicitlyDownloaded = nowDownloaded) }
        viewModelScope.launch(Dispatchers.IO) {
            dao.setCollectionExplicitlyDownloaded(collectionId, nowDownloaded)
        }
        recomputeOfflinePlan()
        scheduleOfflineSyncDebounced()
        showMessage(
            if (nowDownloaded) str(R.string.msg_downloaded, target.title)
            else str(R.string.msg_removed_download, target.title)
        )
    }

    fun toggleFavoriteCollection(collectionId: String) {
        if (collectionId == SMART_FAVOURITES_PLAYLIST_ID) return
        val target = _uiState.value.collections.firstOrNull { it.id == collectionId } ?: return
        val nowFav = !target.isFavorite
        updateCollectionInState(collectionId) {
            it.copy(isFavorite = nowFav)
        }
        viewModelScope.launch(Dispatchers.IO) {
            dao.setCollectionFavorite(collectionId, nowFav)
        }
        recomputeOfflinePlan()
        scheduleOfflineSyncDebounced()
        showMessage(
            if (nowFav) str(R.string.msg_favourited, target.title)
            else str(R.string.msg_unfavourited, target.title)
        )
        val session = _uiState.value.session ?: return
        if (!collectionId.startsWith("imp_") && !collectionId.startsWith("ext_")) {
            viewModelScope.launch {
                api.setFavorite(session, collectionId, nowFav)
            }
        }
    }

    fun toggleFavoriteTrack(track: Track) {
        if (!track.isAvailableOnJellyfin) return
        val nowFav = !track.isFavorite
        val updatedTrack = track.copy(isFavorite = nowFav)
        player.updateTrackFavoriteFlag(track.id, nowFav)

        _uiState.update { s ->
            val hasSmartFav = s.collections.any { it.id == SMART_FAVOURITES_PLAYLIST_ID }
            val mapped = s.collections.mapNotNull { col ->
                if (col.id == SMART_FAVOURITES_PLAYLIST_ID) {
                    val nextTracks = if (nowFav) {
                        (listOf(updatedTrack) + col.tracks.filterNot { it.id == track.id })
                    } else {
                        col.tracks.filterNot { it.id == track.id }
                    }
                    if (nextTracks.isEmpty()) {
                        null
                    } else {
                        col.copy(
                            tracks = nextTracks,
                            ownedTrackCount = nextTracks.size,
                            totalTrackCount = nextTracks.size,
                            coverUrl = nextTracks.firstOrNull()?.coverUrl,
                            subtitle = str(R.string.detail_tracks_count, nextTracks.size)
                        )
                    }
                } else {
                    col.copy(tracks = col.tracks.map { t -> if (t.id == track.id) t.copy(isFavorite = nowFav) else t })
                }
            }
            val finalCols = if (nowFav && !hasSmartFav) {
                val createdSmartFav = MusicCollection(
                    id = SMART_FAVOURITES_PLAYLIST_ID,
                    kind = CollectionKind.PLAYLIST,
                    title = str(R.string.favourites_playlist_title),
                    subtitle = str(R.string.detail_tracks_count, 1),
                    coverUrl = updatedTrack.coverUrl,
                    totalTrackCount = 1,
                    ownedTrackCount = 1,
                    isPinned = true,
                    isFavorite = true,
                    isExplicitlyDownloaded = true,
                    lastAccessedEpochMs = System.currentTimeMillis(),
                    tracks = listOf(updatedTrack)
                )
                listOf(createdSmartFav) + mapped
            } else mapped

            val closeEmptyFav = !nowFav && s.selectedCollectionId == SMART_FAVOURITES_PLAYLIST_ID &&
                finalCols.none { it.id == SMART_FAVOURITES_PLAYLIST_ID }

            s.copy(
                collections = finalCols,
                backStack = if (closeEmptyFav && s.backStack.size > 1) s.backStack.dropLast(1) else s.backStack,
                localSearchHits = s.localSearchHits.map { t -> if (t.id == track.id) t.copy(isFavorite = nowFav) else t },
                artistDetail = s.artistDetail?.let { ad ->
                    ad.copy(localTracks = ad.localTracks.map { t -> if (t.id == track.id) t.copy(isFavorite = nowFav) else t })
                }
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            dao.setTrackFavorite(track.id, nowFav)
            val smartFav = _uiState.value.collections.firstOrNull { it.id == SMART_FAVOURITES_PLAYLIST_ID }
            if (smartFav != null) {
                dao.upsertCollections(listOf(smartFav.toEntity()))
                persistCollectionTracks(SMART_FAVOURITES_PLAYLIST_ID, smartFav.tracks)
            } else {
                dao.clearCrossRefsForCollection(SMART_FAVOURITES_PLAYLIST_ID)
                dao.deleteCollectionById(SMART_FAVOURITES_PLAYLIST_ID)
            }
        }

        recomputeOfflinePlan()
        scheduleOfflineSyncDebounced()
        showMessage(
            if (nowFav) str(R.string.msg_favourited, track.title)
            else str(R.string.msg_unfavourited, track.title)
        )

        val session = _uiState.value.session ?: return
        viewModelScope.launch {
            api.setFavorite(session, track.id, nowFav)
        }
    }

    // -------------------------------------------------------------------------
    // Album Editions Picker, Soulseek Candidate Picker & Admin Server Audio
    // -------------------------------------------------------------------------

    fun openAlbumEditionsPicker(album: MusicCollection) {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return
        _uiState.update { it.copy(editionPicker = EditionPickerContext(album = album, isLoading = true)) }
        viewModelScope.launch {
            api.fetchAlbumEditions(session, album)
                .onSuccess { editions ->
                    _uiState.update { s ->
                        val cur = s.editionPicker
                        if (cur?.album?.id == album.id) {
                            s.copy(editionPicker = cur.copy(isLoading = false, editions = editions))
                        } else s
                    }
                }
                .onFailure {
                    _uiState.update { s ->
                        val cur = s.editionPicker
                        if (cur?.album?.id == album.id) s.copy(editionPicker = cur.copy(isLoading = false)) else s
                    }
                }
        }
    }

    fun dismissAlbumEditionsPicker() {
        _uiState.update { it.copy(editionPicker = null) }
    }

    fun selectAlbumEdition(edition: AlbumEdition) {
        val picker = _uiState.value.editionPicker ?: return
        val session = _uiState.value.session ?: return
        val album = picker.album
        _uiState.update { it.copy(editionPicker = null, isLoadingRemoteAlbum = true) }

        viewModelScope.launch {
            api.fetchPartialAlbum(session, album, preferredReleaseId = edition.releaseId)
                .onSuccess { updated ->
                    val mergedTracks = mergeWithLocalPaths(updated.tracks)
                    val finalAlbum = updated.copy(tracks = mergedTracks)
                    if (!album.id.startsWith("ext_")) {
                        persistCollectionTracks(album.id, mergedTracks)
                        withContext(Dispatchers.IO) { dao.upsertCollections(listOf(finalAlbum.toEntity())) }
                    }
                    updateCollectionInState(album.id) { finalAlbum }
                    _uiState.update { it.copy(isLoadingRemoteAlbum = false) }
                    showMessage(str(R.string.msg_edition_updated))
                }
                .onFailure {
                    _uiState.update { it.copy(isLoadingRemoteAlbum = false) }
                    showMessage(it.message ?: "Failed to switch edition")
                }
        }
    }

    fun openTrackSoulseekPicker(track: Track) {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return
        val query = "${track.artist} ${track.title}".trim()
        val ctx = CandidatePickerContext(
            isAlbum = false,
            title = track.title,
            artist = track.artist,
            albumTitle = track.albumTitle.ifBlank { null },
            mbReleaseGroupId = track.musicBrainzReleaseGroupId,
            mbRecordingId = track.musicBrainzRecordingId,
            releaseYear = track.releaseYear,
            isLoading = true
        )
        _uiState.update { it.copy(candidatePicker = ctx) }
        viewModelScope.launch {
            api.searchSoulseekCandidates(
                session = session,
                query = query,
                durationMs = track.durationMs.takeIf { it > 0L }?.toInt()
            ).onSuccess { res ->
                _uiState.update { s ->
                    s.candidatePicker?.let { cur -> s.copy(candidatePicker = cur.copy(isLoading = false, results = res)) } ?: s
                }
            }.onFailure {
                _uiState.update { s ->
                    s.candidatePicker?.let { cur -> s.copy(candidatePicker = cur.copy(isLoading = false)) } ?: s
                }
            }
        }
    }

    fun openAlbumSoulseekPicker(album: MusicCollection) {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return
        val query = "${album.artist.orEmpty()} ${album.title}".trim()
        val ctx = CandidatePickerContext(
            isAlbum = true,
            title = album.title,
            artist = album.artist.orEmpty(),
            albumTitle = album.title,
            mbReleaseGroupId = album.musicBrainzReleaseGroupId,
            releaseYear = album.releaseYear,
            isLoading = true
        )
        _uiState.update { it.copy(candidatePicker = ctx) }
        viewModelScope.launch {
            api.searchSoulseekCandidates(
                session = session,
                query = query,
                expectedTracks = album.totalTrackCount.takeIf { it > 0 }
            ).onSuccess { res ->
                _uiState.update { s ->
                    s.candidatePicker?.let { cur -> s.copy(candidatePicker = cur.copy(isLoading = false, results = res)) } ?: s
                }
            }.onFailure {
                _uiState.update { s ->
                    s.candidatePicker?.let { cur -> s.copy(candidatePicker = cur.copy(isLoading = false)) } ?: s
                }
            }
        }
    }

    fun dismissCandidatePicker() {
        _uiState.update { it.copy(candidatePicker = null) }
    }

    fun selectManualTrackCandidate(file: SlskdCandidateFile) {
        val ctx = _uiState.value.candidatePicker ?: return
        val session = _uiState.value.session ?: return
        _uiState.update { it.copy(candidatePicker = null) }
        viewModelScope.launch {
            api.requestManualCandidateAcquisition(
                session = session,
                kind = AcquisitionKind.SINGLE_TRACK,
                title = ctx.title,
                artist = ctx.artist,
                albumTitle = ctx.albumTitle,
                files = listOf(file),
                mbReleaseGroupId = ctx.mbReleaseGroupId,
                mbRecordingId = ctx.mbRecordingId,
                releaseYear = ctx.releaseYear
            ).onSuccess { jobId ->
                if (!jobId.isNullOrBlank()) pendingTrackedJobIds.add(jobId)
                showMessage(str(R.string.msg_track_queued, ctx.title))
                ensureAcquisitionPollerRunning()
            }.onFailure { showMessage(it.message ?: "Download request failed") }
        }
    }

    fun selectManualFolderCandidate(folder: SlskdFolderCandidate) {
        val ctx = _uiState.value.candidatePicker ?: return
        val session = _uiState.value.session ?: return
        _uiState.update { it.copy(candidatePicker = null) }
        viewModelScope.launch {
            api.requestManualCandidateAcquisition(
                session = session,
                kind = AcquisitionKind.FULL_ALBUM,
                title = ctx.title,
                artist = ctx.artist,
                albumTitle = ctx.albumTitle ?: ctx.title,
                files = folder.files,
                mbReleaseGroupId = ctx.mbReleaseGroupId,
                releaseYear = ctx.releaseYear
            ).onSuccess { jobId ->
                if (!jobId.isNullOrBlank()) pendingTrackedJobIds.add(jobId)
                showMessage(str(R.string.msg_album_requested, ctx.title))
                ensureAcquisitionPollerRunning()
            }.onFailure { showMessage(it.message ?: "Album download request failed") }
        }
    }

    fun updateServerAudioSettings(transform: (ServerAudioSettings) -> ServerAudioSettings) {
        val session = _uiState.value.session ?: return
        if (!session.isAdmin || !session.panaConnectAvailable) return
        val next = transform(_uiState.value.serverAudioSettings)
        _uiState.update { it.copy(serverAudioSettings = next) }
        viewModelScope.launch {
            api.updateServerAudioSettings(session, next)
                .onSuccess { saved ->
                    _uiState.update { it.copy(serverAudioSettings = saved) }
                    showMessage(str(R.string.msg_server_audio_saved))
                }
                .onFailure { showMessage(it.message ?: "Failed to update server settings") }
        }
    }

    // -------------------------------------------------------------------------
    // Playlist Editing & Admin Actions
    // -------------------------------------------------------------------------

    fun openEditPlaylistSheet(playlist: MusicCollection) {
        if (playlist.kind != CollectionKind.PLAYLIST || playlist.id == SMART_FAVOURITES_PLAYLIST_ID) return
        _uiState.update { it.copy(playlistPendingEdit = playlist) }
        val session = _uiState.value.session ?: return
        viewModelScope.launch {
            val isPub = api.fetchPlaylistIsPublic(session, playlist.id)
            _uiState.update { s ->
                val cur = s.playlistPendingEdit
                if (cur?.id == playlist.id) s.copy(playlistPendingEdit = cur.copy(isPublic = isPub)) else s
            }
            updateCollectionInState(playlist.id) { it.copy(isPublic = isPub) }
        }
    }

    fun dismissEditPlaylistSheet() {
        _uiState.update { it.copy(playlistPendingEdit = null) }
    }

    fun savePlaylistEdits(
        playlistId: String,
        newName: String,
        isPublic: Boolean,
        coverJpegBytes: ByteArray?
    ) {
        val cleanName = newName.trim()
        if (cleanName.isBlank()) return
        val session = _uiState.value.session ?: return
        val previousCoverUrl = _uiState.value.collections.firstOrNull { it.id == playlistId }?.coverUrl
        _uiState.update { it.copy(playlistPendingEdit = null) }

        viewModelScope.launch {
            val metaRes = api.updatePlaylist(session, playlistId, cleanName, isPublic)
            if (metaRes.isFailure) {
                showMessage(metaRes.exceptionOrNull()?.message ?: "Failed to update playlist")
                return@launch
            }
            var cacheBustedCover: String? = null
            var coverErrorMsg: String? = null
            if (coverJpegBytes != null && coverJpegBytes.isNotEmpty()) {
                api.uploadPlaylistImage(session, playlistId, coverJpegBytes)
                    .onSuccess { freshUrl ->
                        cacheBustedCover = freshUrl
                        evictCoilCachedCover(previousCoverUrl)
                        evictCoilCachedCover(api.buildImageUrl(session, playlistId))
                    }
                    .onFailure {
                        coverErrorMsg = it.message ?: "Cover upload failed"
                    }
            }
            updateCollectionInState(playlistId) { col ->
                col.copy(
                    title = cleanName,
                    isPublic = isPublic,
                    coverUrl = cacheBustedCover ?: col.coverUrl
                )
            }
            withContext(Dispatchers.IO) {
                dao.updateCollectionMeta(playlistId, cleanName, isPublic, cacheBustedCover)
            }
            if (coverErrorMsg != null) {
                showMessage(coverErrorMsg!!)
            } else {
                showMessage(str(R.string.msg_playlist_updated, cleanName))
            }
        }
    }

    private fun evictCoilCachedCover(url: String?) {
        if (url.isNullOrBlank()) return
        runCatching {
            val loader = SingletonImageLoader.get(appContext)
            loader.memoryCache?.remove(MemoryCache.Key(url))
            loader.diskCache?.remove(url)
        }
    }

    fun refreshAcquisitionJobs() {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return
        viewModelScope.launch {
            api.fetchAcquisitionJobs(session).onSuccess { jobs ->
                val active = jobs.filter { it.state != AcquisitionState.COMPLETED && it.state != AcquisitionState.FAILED }
                active.forEach { pendingTrackedJobIds.add(it.jobId) }
                _uiState.update { it.copy(allJobs = jobs, activeJobs = active) }
                if (active.isNotEmpty()) ensureAcquisitionPollerRunning()
            }
        }
    }

    fun cancelOrDismissJob(job: AcquisitionJob) {
        val session = _uiState.value.session ?: return
        _uiState.update { s ->
            s.copy(
                allJobs = s.allJobs.filterNot { it.jobId == job.jobId },
                activeJobs = s.activeJobs.filterNot { it.jobId == job.jobId }
            )
        }
        viewModelScope.launch {
            api.cancelOrDeleteJob(session, job.jobId)
                .onSuccess { showMessage(str(R.string.msg_job_removed, job.displayTitle)) }
                .onFailure { showMessage(it.message ?: "Failed to remove request") }
        }
    }

    fun clearFinishedJobs() {
        val session = _uiState.value.session ?: return
        _uiState.update { s ->
            val remaining = s.allJobs.filter { it.state != AcquisitionState.COMPLETED && it.state != AcquisitionState.FAILED }
            s.copy(allJobs = remaining, activeJobs = remaining)
        }
        viewModelScope.launch {
            api.clearFinishedJobs(session)
                .onSuccess { showMessage(str(R.string.msg_jobs_cleared)) }
                .onFailure { showMessage(it.message ?: "Failed to clear finished requests") }
        }
    }

    fun refreshAlbumTracklistCache(album: MusicCollection) {
        val session = _uiState.value.session ?: return
        if (!session.isAdmin) return
        viewModelScope.launch {
            api.resetAlbumTracklistCache(session, album)
                .onSuccess {
                    showMessage(str(R.string.msg_tracklist_refreshed, album.title))
                    hydrateCollectionDetails(session, album)
                }
                .onFailure { showMessage(it.message ?: "Failed to refresh tracklist") }
        }
    }

    fun requestDeleteFromServer(target: ServerDeleteTarget) {
        if (_uiState.value.session?.isAdmin != true) return
        _uiState.update { it.copy(pendingServerDelete = target) }
    }

    fun dismissDeleteFromServer() {
        _uiState.update { it.copy(pendingServerDelete = null) }
    }

    fun confirmDeleteFromServer() {
        val target = _uiState.value.pendingServerDelete ?: return
        val session = _uiState.value.session ?: return
        _uiState.update { it.copy(pendingServerDelete = null) }
        if (!session.isAdmin) return

        viewModelScope.launch {
            api.deleteJellyfinItem(session, target.id)
                .onSuccess {
                    if (target.isCollection) {
                        withContext(Dispatchers.IO) {
                            dao.clearCrossRefsForCollection(target.id)
                            dao.deleteCollectionById(target.id)
                        }
                        _uiState.update { s ->
                            val popOpen = s.selectedCollectionId == target.id && s.backStack.size > 1
                            s.copy(
                                collections = s.collections.filterNot { it.id == target.id },
                                recentlyPlayedAlbums = s.recentlyPlayedAlbums.filterNot { it.id == target.id },
                                backStack = if (popOpen) s.backStack.dropLast(1) else s.backStack
                            )
                        }
                    } else {
                        withContext(Dispatchers.IO) {
                            dao.deleteCrossRefsForTrack(target.id)
                            dao.deleteTrackById(target.id)
                        }
                        _uiState.update { s ->
                            s.copy(
                                collections = s.collections.map { col ->
                                    val filtered = col.tracks.filterNot { it.id == target.id }
                                    if (filtered.size == col.tracks.size) col
                                    else col.copy(
                                        tracks = filtered,
                                        ownedTrackCount = filtered.count { it.isAvailableOnJellyfin }
                                    )
                                },
                                localSearchHits = s.localSearchHits.filterNot { it.id == target.id }
                            )
                        }
                    }
                    recomputeOfflinePlan()
                    showMessage(str(R.string.msg_deleted_from_server, target.title))
                }
                .onFailure { showMessage(it.message ?: "Delete failed") }
        }
    }

    fun updateOfflineConfig(transform: (OfflineAudioConfig) -> OfflineAudioConfig) {
        val prev = _uiState.value.offlineConfig
        val next = transform(prev)
        if (next == prev) return
        persistOfflineConfig(next)
        _uiState.update { it.copy(offlineConfig = next) }
        PanaOfflineSyncWorker.enqueuePeriodic(appContext, next.wifiOnly)
        recomputeOfflinePlan()
        val restartNeeded = prev.wifiOnly != next.wifiOnly || prev.downloadMode != next.downloadMode
        scheduleOfflineSyncDebounced(
            policy = if (restartNeeded) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        )
    }

    /**
     * Commits a storage limit change only after the user releases the slider.
     * - Increasing the limit (or lowering it when nothing currently on disk exceeds the cap)
     *   applies immediately without interrupting an active sync or deleting local files.
     * - Lowering the limit below currently cached unpinned storage asks for confirmation first
     *   with the exact number of tracks and bytes that would be freed.
     */
    fun requestStorageLimitChange(newGb: Int) {
        val clamped = newGb.coerceIn(4, 128)
        val prev = _uiState.value.offlineConfig
        if (clamped == prev.maxUnpinnedStorageGb) {
            _uiState.update { it.copy(pendingStorageLimitChange = null) }
            return
        }

        if (clamped > prev.maxUnpinnedStorageGb) {
            applyStorageLimitChange(clamped, needsSync = true)
            return
        }

        viewModelScope.launch {
            val (evictCount, evictBytes) = withContext(Dispatchers.IO) {
                computeStorageLimitEvictionImpact(clamped)
            }
            if (evictCount > 0) {
                _uiState.update {
                    it.copy(
                        pendingStorageLimitChange = PendingStorageLimitChange(
                            targetGb = clamped,
                            tracksToRemove = evictCount,
                            bytesToFree = evictBytes
                        )
                    )
                }
            } else {
                // Nothing currently on disk exceeds the new cap: apply quietly without cancelling active downloads.
                // The running sync worker reads the updated cap between tracks and stops naturally once reached.
                applyStorageLimitChange(clamped, needsSync = false)
            }
        }
    }

    fun confirmStorageLimitChange() {
        val pending = _uiState.value.pendingStorageLimitChange ?: return
        _uiState.update { it.copy(pendingStorageLimitChange = null) }
        applyStorageLimitChange(pending.targetGb, needsSync = true)
    }

    fun dismissStorageLimitChange() {
        _uiState.update { it.copy(pendingStorageLimitChange = null) }
    }

    private fun applyStorageLimitChange(targetGb: Int, needsSync: Boolean) {
        val prev = _uiState.value.offlineConfig
        val next = prev.copy(maxUnpinnedStorageGb = targetGb)
        persistOfflineConfig(next)
        _uiState.update { it.copy(offlineConfig = next, pendingStorageLimitChange = null) }
        recomputeOfflinePlan()
        if (needsSync) {
            // Never REPLACE an actively running sync on a storage-limit change; chain cleanly after it finishes.
            val policy = if (_uiState.value.isOfflineSyncRunning) {
                ExistingWorkPolicy.APPEND_OR_REPLACE
            } else {
                ExistingWorkPolicy.KEEP
            }
            scheduleOfflineSyncDebounced(policy = policy)
        }
        showMessage(str(R.string.msg_storage_limit_updated, targetGb))
    }

    private suspend fun computeStorageLimitEvictionImpact(targetGb: Int): Pair<Int, Long> {
        val allCols = dao.getAllCollections()
        val allTracks = dao.getAllTracks().associateBy { it.id }
        val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }
        val downloadEverything = _uiState.value.offlineConfig.downloadMode == OfflineDownloadMode.EVERYTHING

        val units = allCols.map { col ->
            val colTracks = crossRefs[col.id].orEmpty()
                .mapNotNull { ref -> allTracks[ref.trackId] }
                .filter { it.isAvailableOnJellyfin }
                .map { entity ->
                    val actualSize = entity.localFilePath
                        ?.let { path -> File(path).takeIf { f -> f.exists() }?.length() }
                        ?.takeIf { it > 0L }
                        ?: entity.estimatedSizeBytes.coerceAtLeast(1_000_000L)
                    OfflineTrackSize(entity.id, actualSize)
                }
            val isPinnedUnit = col.isExplicitlyDownloaded ||
                col.id in explicitDownloadIds ||
                col.isFavorite ||
                col.id == SMART_FAVOURITES_PLAYLIST_ID
            OfflineCollectionUnit(
                id = col.id,
                kind = col.toDomain().kind,
                isExplicitlyDownloaded = isPinnedUnit,
                lastAccessedEpochMs = col.lastAccessedEpochMs,
                tracks = colTracks
            )
        }

        if (units.none { it.tracks.isNotEmpty() }) return 0 to 0L

        val onDiskById = allTracks.values
            .filter { !it.localFilePath.isNullOrBlank() && File(it.localFilePath!!).exists() }
            .associateBy { it.id }
        if (onDiskById.isEmpty()) return 0 to 0L

        val plan = AtomicOfflinePlanner.computePlan(
            allCollections = units,
            currentlyOnDiskTrackIds = onDiskById.keys,
            autoDownloadUnpinned = downloadEverything,
            maxUnpinnedBytes = targetGb.toLong() * 1_000_000_000L
        )
        val toDelete = plan.tracksToDeleteFromDisk
        val bytesToFree = toDelete.sumOf { id ->
            onDiskById[id]?.localFilePath?.let { File(it).length() } ?: 0L
        }
        return toDelete.size to bytesToFree
    }

    // -------------------------------------------------------------------------
    // Export to External Storage (Storage Access Framework)
    // -------------------------------------------------------------------------

    fun lastExportTreeUri(): Uri? =
        prefs.getString("last_export_tree_uri", null)?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }

    private fun rememberExportTreeUri(treeUri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        prefs.edit().putString("last_export_tree_uri", treeUri.toString()).apply()
    }

    fun notifyExportInProgress() {
        showMessage(str(R.string.msg_export_in_progress))
    }

    fun cancelExternalExport() {
        externalExportJob?.cancel()
        externalExportJob = null
        _uiState.update { it.copy(exportProgress = null) }
        showMessage(str(R.string.msg_export_cancelled))
    }

    fun exportTrackToExternalStorage(treeUri: Uri, track: Track) {
        if (externalExportJob?.isActive == true) {
            showMessage(str(R.string.msg_export_in_progress))
            return
        }
        rememberExportTreeUri(treeUri)
        val session = _uiState.value.session
        val bitrate = _uiState.value.offlineConfig.clientTranscodeBitrateKbps

        externalExportJob = viewModelScope.launch {
            try {
                val hydratedTrack = mergeWithLocalPaths(listOf(track)).first()
                _uiState.update { it.copy(exportProgress = ExportProgressState(hydratedTrack.title, 0, 1)) }
                val summary = exporter.exportSingleTrack(
                    treeUri = treeUri,
                    track = hydratedTrack,
                    session = session,
                    transcodeBitrateKbps = bitrate
                ) { done, total ->
                    _uiState.update { it.copy(exportProgress = ExportProgressState(hydratedTrack.title, done, total)) }
                }
                _uiState.update { it.copy(exportProgress = null) }
                if (summary.exportedCount > 0) {
                    showMessage(str(R.string.msg_export_track_done, hydratedTrack.title))
                } else {
                    showMessage(str(R.string.msg_export_failed, hydratedTrack.title))
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(exportProgress = null) }
            } catch (ex: Exception) {
                _uiState.update { it.copy(exportProgress = null) }
                showMessage(str(R.string.msg_export_failed, ex.message ?: track.title))
            }
        }
    }

    fun exportCollectionToExternalStorage(treeUri: Uri, collection: MusicCollection) {
        if (externalExportJob?.isActive == true) {
            showMessage(str(R.string.msg_export_in_progress))
            return
        }
        rememberExportTreeUri(treeUri)
        val session = _uiState.value.session
        val bitrate = _uiState.value.offlineConfig.clientTranscodeBitrateKbps

        externalExportJob = viewModelScope.launch {
            try {
                _uiState.update { it.copy(exportProgress = ExportProgressState(collection.title, 0, collection.ownedTrackCount.coerceAtLeast(1))) }

                val rawTracks = resolveExportableCollectionTracks(collection, session)
                if (rawTracks.isEmpty()) {
                    _uiState.update { it.copy(exportProgress = null) }
                    showMessage(str(R.string.msg_export_no_tracks))
                    return@launch
                }

                val ordered = if (collection.kind == CollectionKind.ALBUM) {
                    rawTracks.sortedWith(compareBy<Track> { it.discNumber }.thenBy { it.trackNumber })
                } else {
                    rawTracks
                }

                val summary = exporter.exportCollection(
                    treeUri = treeUri,
                    collection = collection,
                    tracks = ordered,
                    session = session,
                    transcodeBitrateKbps = bitrate
                ) { done, total ->
                    _uiState.update { it.copy(exportProgress = ExportProgressState(collection.title, done, total)) }
                }

                _uiState.update { it.copy(exportProgress = null) }
                when {
                    summary.exportedCount == 0 -> showMessage(str(R.string.msg_export_failed, collection.title))
                    summary.failedCount == 0 -> showMessage(str(R.string.msg_export_collection_done, summary.exportedCount, collection.title))
                    else -> showMessage(str(R.string.msg_export_partial, summary.exportedCount, summary.totalCount, collection.title))
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(exportProgress = null) }
            } catch (ex: Exception) {
                _uiState.update { it.copy(exportProgress = null) }
                showMessage(str(R.string.msg_export_failed, ex.message ?: collection.title))
            }
        }
    }

    private suspend fun resolveExportableCollectionTracks(
        collection: MusicCollection,
        session: JellyfinSession?
    ): List<Track> {
        val inMemory = collection.tracks.filter { it.isAvailableOnJellyfin || !it.localFilePath.isNullOrBlank() }
        if (inMemory.isNotEmpty()) return mergeWithLocalPaths(inMemory)

        val fromRoom = withContext(Dispatchers.IO) {
            dao.getTracksForCollection(collection.id)
                .map { it.toDomain() }
                .filter { it.isAvailableOnJellyfin || !it.localFilePath.isNullOrBlank() }
        }
        if (fromRoom.isNotEmpty()) return mergeWithLocalPaths(fromRoom)

        if (session == null) return emptyList()
        val fetched = if (collection.id == SMART_FAVOURITES_PLAYLIST_ID) {
            api.fetchFavoriteTracks(session)
        } else {
            api.fetchJellyfinCollectionTracks(session, collection)
        }.getOrDefault(emptyList())

        if (fetched.isNotEmpty()) {
            val merged = mergeWithLocalPaths(fetched)
            persistCollectionTracks(collection.id, merged)
            return merged
        }
        return emptyList()
    }

    fun triggerOfflineSyncNow() {
        PanaOfflineSyncWorker.enqueue(
            appContext,
            _uiState.value.offlineConfig.wifiOnly,
            policy = ExistingWorkPolicy.REPLACE
        )
        showMessage(str(R.string.msg_offline_sync_started))
    }

    private fun scheduleOfflineSyncDebounced(
        policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
    ) {
        offlineScheduleJob?.cancel()
        offlineScheduleJob = viewModelScope.launch {
            delay(600L)
            PanaOfflineSyncWorker.enqueue(appContext, _uiState.value.offlineConfig.wifiOnly, policy = policy)
            delay(2000L)
            refreshOfflineStorageStats()
        }
    }

    // -------------------------------------------------------------------------
    // Universal Search
    // -------------------------------------------------------------------------

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        val q = query.trim()

        searchJob?.cancel()
        if (q.isEmpty()) {
            _uiState.update {
                it.copy(
                    localSearchHits = emptyList(),
                    remoteSearchHits = emptyList(),
                    remoteAlbumHits = emptyList(),
                    isSearchingRemote = false
                )
            }
            return
        }

        searchJob = viewModelScope.launch {
            val ftsToken = q.split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .joinToString(" ") { token -> "${token.replace("\"", "")}*" }

            val ftsHits = withContext(Dispatchers.IO) {
                runCatching { dao.searchLocalTracksFts(ftsToken).map { it.toDomain() } }.getOrDefault(emptyList())
            }
            val inMemoryFallback = if (ftsHits.isNotEmpty()) ftsHits else {
                val low = q.lowercase()
                _uiState.value.collections
                    .flatMap { it.tracks }
                    .filter {
                        it.isAvailableOnJellyfin && (
                            it.title.lowercase().contains(low) ||
                                it.artist.lowercase().contains(low) ||
                                it.albumTitle.lowercase().contains(low)
                            )
                    }
                    .distinctBy { it.id }
            }
            _uiState.update { it.copy(localSearchHits = inMemoryFallback) }

            val session = _uiState.value.session ?: return@launch
            if (!session.panaConnectAvailable) return@launch
            delay(250L)
            _uiState.update { it.copy(isSearchingRemote = true) }
            api.universalSearch(session, q)
                .onSuccess { res ->
                    val mergedLocal = (inMemoryFallback + res.localTracks).distinctBy { it.id }
                    _uiState.update {
                        it.copy(
                            localSearchHits = mergedLocal,
                            remoteSearchHits = res.remoteTracks,
                            remoteAlbumHits = res.albums,
                            isSearchingRemote = false
                        )
                    }
                }
                .onFailure {
                    _uiState.update { it.copy(isSearchingRemote = false) }
                }
        }
    }

    fun recordSearchQuery(rawQuery: String) {
        val clean = rawQuery.trim()
        if (clean.length < 2) return
        val updated = (listOf(clean) + _uiState.value.recentSearches.filterNot { it.equals(clean, ignoreCase = true) }).take(8)
        prefs.edit().putString("recent_searches", json.encodeToString(updated)).apply()
        _uiState.update { it.copy(recentSearches = updated) }
    }

    fun removeRecentSearch(query: String) {
        val updated = _uiState.value.recentSearches.filterNot { it.equals(query, ignoreCase = true) }
        prefs.edit().putString("recent_searches", json.encodeToString(updated)).apply()
        _uiState.update { it.copy(recentSearches = updated) }
    }

    fun clearRecentSearches() {
        prefs.edit().remove("recent_searches").apply()
        _uiState.update { it.copy(recentSearches = emptyList()) }
    }

    // -------------------------------------------------------------------------
    // Playlist CRUD
    // -------------------------------------------------------------------------

    fun openAddToPlaylistSheet(track: Track) {
        _uiState.update { it.copy(trackPendingPlaylistAdd = track) }
    }

    fun dismissAddToPlaylistSheet() {
        _uiState.update { it.copy(trackPendingPlaylistAdd = null) }
    }

    fun addTrackToExistingPlaylist(playlistId: String, track: Track) {
        val session = _uiState.value.session ?: return
        _uiState.update { it.copy(trackPendingPlaylistAdd = null) }
        val targetCol = _uiState.value.collections.firstOrNull { it.id == playlistId }
        viewModelScope.launch {
            api.addTracksToPlaylist(session, playlistId, listOf(track.id))
                .onSuccess {
                    showMessage(str(R.string.msg_added_to_playlist, targetCol?.title ?: ""))
                    if (targetCol != null) hydrateCollectionDetails(session, targetCol)
                }
                .onFailure { showMessage(it.message ?: "Failed to add to playlist") }
        }
    }

    fun createPlaylistAndAddTrack(name: String, track: Track?) {
        val clean = name.trim()
        val session = _uiState.value.session ?: return
        if (clean.isBlank()) return
        _uiState.update { it.copy(trackPendingPlaylistAdd = null) }
        viewModelScope.launch {
            val ids = if (track != null && track.isAvailableOnJellyfin) listOf(track.id) else emptyList()
            api.createPlaylist(session, clean, ids)
                .onSuccess {
                    showMessage(str(R.string.msg_playlist_created, clean))
                    refreshRemoteLibrary(session)
                }
                .onFailure { showMessage(it.message ?: "Failed to create playlist") }
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, track: Track) {
        val session = _uiState.value.session ?: return
        val entryId = track.playlistItemId
        if (entryId.isNullOrBlank()) {
            showMessage(str(R.string.msg_remove_playlist_refresh))
            return
        }
        updateCollectionInState(playlistId) { col ->
            val remaining = col.tracks.filterNot { it.playlistItemId == entryId }
            col.copy(
                tracks = remaining,
                ownedTrackCount = remaining.count { it.isAvailableOnJellyfin },
                totalTrackCount = remaining.size
            )
        }
        viewModelScope.launch {
            api.removeTrackFromPlaylist(session, playlistId, entryId)
                .onSuccess {
                    showMessage(str(R.string.msg_removed_from_playlist, track.title))
                    val col = _uiState.value.collections.firstOrNull { it.id == playlistId }
                    if (col != null) hydrateCollectionDetails(session, col)
                }
                .onFailure { showMessage(it.message ?: "Failed to remove track") }
        }
    }

    fun openManualPlaylistImport() {
        _uiState.update { it.copy(incomingShareUrl = "", importedPreview = null, isImportingPlaylist = false) }
    }

    // -------------------------------------------------------------------------
    // Soulseek Acquisitions & Live Job Progress Polling
    // -------------------------------------------------------------------------

    fun requestMissingTrack(track: Track) {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return
        markTrackStateLocally(track.id, AcquisitionState.QUEUED)
        viewModelScope.launch {
            api.requestTrackAcquisition(session, track)
                .onSuccess { jobId ->
                    if (!jobId.isNullOrBlank()) pendingTrackedJobIds.add(jobId)
                    showMessage(str(R.string.msg_track_queued, track.title))
                    ensureAcquisitionPollerRunning()
                }
                .onFailure {
                    markTrackStateLocally(track.id, AcquisitionState.NOT_REQUESTED)
                    showMessage(it.message ?: "Request failed")
                }
        }
    }

    fun requestFullAlbum(album: MusicCollection) {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return
        updateCollectionInState(album.id) { col ->
            col.copy(tracks = col.tracks.map { t ->
                if (t.isAvailableOnJellyfin) t else t.copy(acquisitionState = AcquisitionState.QUEUED)
            })
        }
        _uiState.update { s ->
            val preview = s.previewRemoteAlbum
            if (preview != null && preview.id == album.id) {
                s.copy(
                    previewRemoteAlbum = preview.copy(
                        tracks = preview.tracks.map { t ->
                            if (t.isAvailableOnJellyfin) t else t.copy(acquisitionState = AcquisitionState.QUEUED)
                        }
                    )
                )
            } else s
        }
        viewModelScope.launch {
            api.requestAlbumAcquisition(session, album)
                .onSuccess { jobId ->
                    if (!jobId.isNullOrBlank()) pendingTrackedJobIds.add(jobId)
                    showMessage(str(R.string.msg_album_requested, album.title))
                    ensureAcquisitionPollerRunning()
                }
                .onFailure { showMessage(it.message ?: "Album request failed") }
        }
    }

    private fun ensureAcquisitionPollerRunning() {
        if (acquisitionPollJob?.isActive == true) return
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable) return

        acquisitionPollJob = viewModelScope.launch {
            while (isActive) {
                val activeSession = _uiState.value.session ?: break
                var shouldStopPolling = false
                api.fetchAcquisitionJobs(activeSession).onSuccess { jobs ->
                    val active = jobs.filter { it.state != AcquisitionState.COMPLETED && it.state != AcquisitionState.FAILED }
                    active.forEach { pendingTrackedJobIds.add(it.jobId) }

                    val newlyCompleted = jobs.filter {
                        it.jobId in pendingTrackedJobIds && it.state == AcquisitionState.COMPLETED
                    }
                    val terminalIds = jobs
                        .filter { it.state == AcquisitionState.COMPLETED || it.state == AcquisitionState.FAILED }
                        .map { it.jobId }
                        .toSet()
                    pendingTrackedJobIds.removeAll(terminalIds)

                    _uiState.update { s ->
                        val updatedCollections = applyJobsToCollections(s.collections, jobs)
                        val updatedRecent = applyJobsToCollections(s.recentlyPlayedAlbums, jobs)
                        val updatedRemote = applyJobsToTracks(s.remoteSearchHits, jobs)
                        val updatedPreview = s.previewRemoteAlbum?.let { applyJobsToCollections(listOf(it), jobs).first() }
                        val updatedArtist = s.artistDetail?.let { ad ->
                            ad.copy(remoteTracks = applyJobsToTracks(ad.remoteTracks, jobs))
                        }
                        s.copy(
                            activeJobs = active,
                            allJobs = jobs,
                            collections = updatedCollections,
                            recentlyPlayedAlbums = updatedRecent,
                            remoteSearchHits = updatedRemote,
                            previewRemoteAlbum = updatedPreview,
                            artistDetail = updatedArtist
                        )
                    }

                    if (newlyCompleted.isNotEmpty()) {
                        showMessage(str(R.string.msg_new_tracks_ready))
                        schedulePostAcquisitionRefresh(newlyCompleted)
                    }

                    if (active.isEmpty() && pendingTrackedJobIds.isEmpty()) {
                        shouldStopPolling = true
                    }
                }
                if (shouldStopPolling) break
                delay(2500L)
            }
        }
    }

    /**
     * Refreshes the Jellyfin library and any open Album/Playlist/Artist detail view across
     * multiple passes (`0s`, `+3s`, `+7.5s`) so Jellyfin's asynchronous directory scan is
     * guaranteed to update track availability live without requiring manual reload.
     */
    private fun schedulePostAcquisitionRefresh(completedJobs: List<AcquisitionJob>) {
        val completedTitles = completedJobs.map { it.displayTitle.lowercase() }.toSet()
        postAcquisitionRefreshJob?.cancel()
        postAcquisitionRefreshJob = viewModelScope.launch {
            for (delayMs in listOf(0L, 3000L, 7500L)) {
                if (delayMs > 0L) delay(delayMs)
                val activeSession = _uiState.value.session ?: break
                performRemoteLibraryRefresh(activeSession, enqueueOfflineWorker = delayMs == 0L)

                val openId = _uiState.value.selectedCollectionId
                if (!openId.isNullOrBlank()) {
                    val snap = _uiState.value
                    val openCol = snap.collections.firstOrNull { it.id == openId }
                        ?: snap.recentlyPlayedAlbums.firstOrNull { it.id == openId }
                        ?: snap.previewRemoteAlbum?.takeIf { it.id == openId }

                    if (openCol != null) {
                        val promotedOwned = if (openCol.id.startsWith("ext_")) {
                            snap.collections.firstOrNull { c ->
                                c.kind == CollectionKind.ALBUM &&
                                    c.title.equals(openCol.title, ignoreCase = true) &&
                                    (openCol.artist.isNullOrBlank() || c.artist.equals(openCol.artist, ignoreCase = true))
                            }
                        } else null

                        if (promotedOwned != null) {
                            _uiState.update { s ->
                                s.copy(
                                    previewRemoteAlbum = null,
                                    backStack = s.backStack.map { route ->
                                        if (route is PanaRoute.CollectionDetail && route.collectionId == openId) {
                                            PanaRoute.CollectionDetail(promotedOwned.id)
                                        } else route
                                    }
                                )
                            }
                            hydrateCollectionDetailsSuspend(activeSession, promotedOwned)
                        } else {
                            hydrateCollectionDetailsSuspend(activeSession, openCol)
                        }
                    }
                }

                val affectedInMemory = _uiState.value.collections.filter { col ->
                    col.id != _uiState.value.selectedCollectionId &&
                        col.tracks.isNotEmpty() &&
                        (col.title.lowercase() in completedTitles ||
                            col.tracks.any { !it.isAvailableOnJellyfin && (it.title.lowercase() in completedTitles || it.acquisitionState != AcquisitionState.NOT_REQUESTED) })
                }
                for (alb in affectedInMemory) {
                    hydrateCollectionDetailsSuspend(activeSession, alb)
                }

                val openArtist = _uiState.value.selectedArtistName
                if (!openArtist.isNullOrBlank() && activeSession.panaConnectAvailable) {
                    api.universalSearch(activeSession, openArtist).onSuccess { res ->
                        _uiState.update { s ->
                            val cur = s.artistDetail ?: return@update s
                            if (!cur.artistName.equals(openArtist, ignoreCase = true)) return@update s
                            val matches: (String?, List<String>) -> Boolean = { field, list ->
                                list.any { it.equals(openArtist, ignoreCase = true) } ||
                                    (!field.isNullOrBlank() && (field.equals(openArtist, ignoreCase = true) ||
                                        PanaApiClient.splitArtistsList(field).any { it.equals(openArtist, ignoreCase = true) }))
                            }
                            val ownedAlbums = s.collections.filter { it.kind == CollectionKind.ALBUM && matches(it.artist, emptyList()) }
                            val ownedTitles = ownedAlbums.map { it.title.lowercase() }.toSet()
                            val remoteAlbums = res.albums.filter {
                                (it.artist.isNullOrBlank() || matches(it.artist, emptyList())) &&
                                    it.title.lowercase() !in ownedTitles
                            }
                            val mergedLocal = (cur.localTracks + res.localTracks.filter { matches(it.artist, it.allArtists) }).distinctBy { it.id }
                            val remoteTracks = res.remoteTracks.filter { matches(it.artist, it.allArtists) }
                            s.copy(
                                artistDetail = cur.copy(
                                    ownedAlbums = ownedAlbums,
                                    remoteAlbums = remoteAlbums,
                                    localTracks = mergedLocal,
                                    remoteTracks = applyJobsToTracks(remoteTracks, s.allJobs)
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applyJobsToCollections(
        collections: List<MusicCollection>,
        jobs: List<AcquisitionJob>
    ): List<MusicCollection> {
        if (jobs.isEmpty()) return collections
        return collections.map { col ->
            val albumJob = jobs.firstOrNull {
                (it.kind == AcquisitionKind.FULL_ALBUM || it.kind == AcquisitionKind.MISSING_ALBUM_TRACKS) &&
                    it.displayTitle.equals(col.title, ignoreCase = true) &&
                    it.state != AcquisitionState.FAILED
            }
            val updatedTracks = col.tracks.map { track ->
                if (track.isAvailableOnJellyfin) track
                else {
                    val trackJob = jobs.firstOrNull {
                        it.kind == AcquisitionKind.SINGLE_TRACK &&
                            it.displayTitle.equals(track.title, ignoreCase = true) &&
                            it.state != AcquisitionState.FAILED
                    } ?: jobs.firstOrNull {
                        it.kind == AcquisitionKind.SINGLE_TRACK &&
                            it.displayTitle.equals(track.title, ignoreCase = true)
                    } ?: albumJob
                    if (trackJob != null) track.copy(acquisitionState = trackJob.state) else track
                }
            }
            col.copy(tracks = updatedTracks)
        }
    }

    private fun applyJobsToTracks(tracks: List<Track>, jobs: List<AcquisitionJob>): List<Track> {
        if (jobs.isEmpty()) return tracks
        return tracks.map { t ->
            val job = jobs.firstOrNull { it.displayTitle.equals(t.title, ignoreCase = true) }
            if (job != null && !t.isAvailableOnJellyfin) t.copy(acquisitionState = job.state) else t
        }
    }

    // -------------------------------------------------------------------------
    // Level 2 Share Sheet & Multi-Platform Playlist Import (Preview + Jellyfin Sync)
    // -------------------------------------------------------------------------

    fun onExternalPlaylistUrlReceived(rawText: String) {
        val url = Regex("""https?://\S+""").find(rawText)?.value ?: return
        val supported = listOf("spotify.com/", "music.apple.com/", "deezer.com/", "youtube.com/", "tidal.com/")
            .any { url.contains(it, ignoreCase = true) }
        if (!supported) return
        _uiState.update { it.copy(incomingShareUrl = url, importedPreview = null, isImportingPlaylist = false) }
        if (_uiState.value.session?.panaConnectAvailable == true) {
            previewPlaylistImport(url)
        }
    }

    fun dismissShareImport() {
        if (_uiState.value.isImportingPlaylist) return
        _uiState.update { it.copy(incomingShareUrl = null, importedPreview = null, isImportingPlaylist = false) }
    }

    fun previewPlaylistImport(url: String) {
        val session = _uiState.value.session ?: return
        if (!session.panaConnectAvailable || _uiState.value.isImportingPlaylist) return
        val isM3u = url.trimStart().startsWith("#EXTM3U", ignoreCase = true)
        _uiState.update { it.copy(isImportingPlaylist = true, importedPreview = null) }
        viewModelScope.launch {
            api.importExternalPlaylist(
                session = session,
                url = if (isM3u) null else url.trim(),
                queueMissing = false,
                previewOnly = true,
                syncToJellyfin = false,
                rawM3uContent = if (isM3u) url else null
            ).onSuccess { preview ->
                _uiState.update { it.copy(importedPreview = preview, isImportingPlaylist = false) }
            }.onFailure { err ->
                _uiState.update { it.copy(isImportingPlaylist = false) }
                showMessage(err.message ?: "Could not preview playlist")
            }
        }
    }

    fun confirmPlaylistImport(url: String, customName: String?, queueMissing: Boolean, pinOffline: Boolean) {
        val session = _uiState.value.session ?: return
        if (_uiState.value.isImportingPlaylist) return
        val isM3u = url.trimStart().startsWith("#EXTM3U", ignoreCase = true)
        _uiState.update { it.copy(isImportingPlaylist = true) }

        viewModelScope.launch {
            api.importExternalPlaylist(
                session = session,
                url = if (isM3u) null else url.trim(),
                queueMissing = queueMissing,
                customName = customName,
                previewOnly = false,
                syncToJellyfin = true,
                rawM3uContent = if (isM3u) url else null
            )
                .onSuccess { result ->
                    // Ensure native Jellyfin playlist exists (created by pana or client fallback)
                    val matchedIds = result.tracks.filter { it.isAvailableOnJellyfin }.map { it.id }
                    val resolvedPlaylistId = result.jellyfinPlaylistId
                        ?: api.createPlaylist(session, result.playlistName, matchedIds).getOrNull()
                        ?: "imp_${UUID.randomUUID().toString().take(8)}"

                    if (pinOffline) {
                        explicitDownloadIds = explicitDownloadIds + resolvedPlaylistId
                        prefs.edit().putStringSet("explicit_download_ids", explicitDownloadIds).apply()
                    }

                    val imported = MusicCollection(
                        id = resolvedPlaylistId,
                        kind = CollectionKind.PLAYLIST,
                        title = result.playlistName,
                        subtitle = "${result.matchedCount}/${result.totalTracks} available",
                        coverUrl = result.coverUrl,
                        totalTrackCount = result.totalTracks,
                        ownedTrackCount = result.matchedCount,
                        isExplicitlyDownloaded = pinOffline,
                        lastAccessedEpochMs = System.currentTimeMillis(),
                        tracks = result.tracks
                    )
                    withContext(Dispatchers.IO) {
                        dao.upsertCollections(listOf(imported.toEntity()))
                        persistCollectionTracks(imported.id, result.tracks)
                    }
                    _uiState.update {
                        it.copy(
                            collections = listOf(imported) + it.collections.filterNot { c -> c.id == imported.id },
                            incomingShareUrl = null,
                            importedPreview = null,
                            isImportingPlaylist = false,
                            backStack = it.backStack.filterNot { r -> r == PanaRoute.Tab(PanaTab.LIBRARY) } + PanaRoute.Tab(PanaTab.LIBRARY)
                        )
                    }
                    recomputeOfflinePlan()
                    if (pinOffline) scheduleOfflineSyncDebounced()
                    if (queueMissing) ensureAcquisitionPollerRunning()
                    refreshRemoteLibrary(session)
                    showMessage(str(R.string.msg_playlist_imported, result.playlistName))
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isImportingPlaylist = false) }
                    showMessage(err.message ?: "Import failed")
                }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    // -------------------------------------------------------------------------
    // Room Persistence & Remote Sync Helpers
    // -------------------------------------------------------------------------

    private suspend fun loadLibraryFromRoom() = withContext(Dispatchers.IO) {
        val cols = dao.getAllCollections()
        if (cols.isEmpty()) return@withContext
        val allTracks = dao.getAllTracks().associateBy { it.id }
        val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }

        val hydrated = cols.mapNotNull { col ->
            val seenOwned = mutableSetOf<String>()
            val colTracks = crossRefs[col.id].orEmpty()
                .mapNotNull { allTracks[it.trackId]?.toDomain() }
                .filter { t -> if (!t.isAvailableOnJellyfin) true else seenOwned.add(t.id) }
            if (col.id == SMART_FAVOURITES_PLAYLIST_ID && colTracks.isEmpty()) null
            else col.toDomain(colTracks).copy(
                isPinned = col.isPinned || col.id in pinnedCollectionIds,
                isExplicitlyDownloaded = col.isExplicitlyDownloaded || col.id in explicitDownloadIds
            )
        }
        _uiState.update { it.copy(collections = hydrated) }
        recomputeOfflinePlan()
    }

    private suspend fun refreshOfflineStorageStats() = withContext(Dispatchers.IO) {
        val downloaded = dao.getDownloadedTracks()
            .filter { !it.localFilePath.isNullOrBlank() && File(it.localFilePath!!).exists() }
        val downloadedIds = downloaded.map { it.id }.toSet()
        val totalBytes = downloaded.sumOf { File(it.localFilePath!!).length() }
        val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }
        val cachedPerCol = crossRefs.mapValues { (_, refs) ->
            refs.count { it.trackId in downloadedIds }
        }
        _uiState.update {
            it.copy(
                offlineCachedTrackCount = downloaded.size,
                offlineCachedBytes = totalBytes,
                cachedTrackCountByCollection = cachedPerCol
            )
        }
    }

    private suspend fun syncLocalFilePathsIntoMemory() = withContext(Dispatchers.IO) {
        val pathMap = dao.getDownloadedTracks()
            .filter { !it.localFilePath.isNullOrBlank() && File(it.localFilePath!!).exists() }
            .associate { it.id to it.localFilePath!! }
        _uiState.update { s ->
            s.copy(
                collections = s.collections.map { col ->
                    col.copy(
                        tracks = col.tracks.map { t ->
                            val p = pathMap[t.id]
                            t.copy(localFilePath = p, isCachedOffline = p != null)
                        }
                    )
                }
            )
        }
    }

    private fun handlePlaybackPersistenceAndReporting(playback: PlaybackState) {
        val now = System.currentTimeMillis()
        val currentTrack = playback.currentTrack

        val trackChanged = currentTrack?.id != lastReportedTrackId
        val playStateChanged = playback.isPlaying != lastReportedIsPlaying
        if (playback.queue.isNotEmpty() && (trackChanged || playStateChanged || now - lastSnapshotSaveEpochMs >= 5000L)) {
            lastSnapshotSaveEpochMs = now
            runCatching {
                val snap = PlaybackSnapshot(
                    queue = playback.queue.take(100),
                    currentIndex = playback.currentIndex.coerceIn(0, (playback.queue.size - 1).coerceAtLeast(0)),
                    positionMs = playback.positionMs,
                    shuffleEnabled = playback.shuffleEnabled
                )
                prefs.edit().putString("playback_snapshot", json.encodeToString(snap)).apply()
            }
        }

        val session = _uiState.value.session ?: return
        if (trackChanged) {
            val prevId = lastReportedTrackId
            val startPos = playback.positionMs
            val startPaused = !playback.isPlaying
            lastReportedTrackId = currentTrack?.id
            lastReportedIsPlaying = playback.isPlaying
            lastReportedProgressEpochMs = now
            viewModelScope.launch {
                if (!prevId.isNullOrBlank()) {
                    api.reportPlaybackStopped(session, prevId, 0L)
                }
                if (currentTrack != null && currentTrack.isAvailableOnJellyfin) {
                    api.reportPlaybackStart(session, currentTrack.id, startPos, startPaused)
                }
            }
        } else if (currentTrack != null && currentTrack.isAvailableOnJellyfin &&
            (playStateChanged || (playback.isPlaying && now - lastReportedProgressEpochMs >= 10_000L))
        ) {
            lastReportedIsPlaying = playback.isPlaying
            lastReportedProgressEpochMs = now
            viewModelScope.launch {
                api.reportPlaybackProgress(session, currentTrack.id, playback.positionMs, !playback.isPlaying)
            }
        }
    }

    private fun hydrateCollectionDetails(session: JellyfinSession, col: MusicCollection) {
        viewModelScope.launch {
            hydrateCollectionDetailsSuspend(session, col)
        }
    }

    private suspend fun hydrateCollectionDetailsSuspend(session: JellyfinSession, col: MusicCollection) {
        if (col.id == SMART_FAVOURITES_PLAYLIST_ID) {
            api.fetchFavoriteTracks(session).onSuccess { favTracks ->
                val mergedTracks = mergeWithLocalPaths(favTracks)
                persistCollectionTracks(col.id, mergedTracks)
                updateCollectionInState(col.id) {
                    it.copy(
                        tracks = mergedTracks,
                        ownedTrackCount = mergedTracks.size,
                        totalTrackCount = mergedTracks.size,
                        subtitle = str(R.string.detail_tracks_count, mergedTracks.size),
                        coverUrl = mergedTracks.firstOrNull()?.coverUrl ?: it.coverUrl
                    )
                }
                recomputeOfflinePlan()
            }
            return
        }

        val isRemoteOnly = col.id.startsWith("ext_")
        if (!isRemoteOnly) {
            api.fetchJellyfinCollectionTracks(session, col).onSuccess { ownedTracks ->
                val mergedTracks = mergeWithLocalPaths(ownedTracks)
                persistCollectionTracks(col.id, mergedTracks)
                val ownedByNormTitle = mergedTracks.associateBy { it.title.lowercase().replace(Regex("[^a-z0-9]"), "") }
                updateCollectionInState(col.id) { existing ->
                    val upgradedExisting = if (existing.tracks.size > mergedTracks.size) {
                        existing.tracks.map { slot ->
                            if (slot.isAvailableOnJellyfin) slot
                            else {
                                val norm = slot.title.lowercase().replace(Regex("[^a-z0-9]"), "")
                                val newlyOwned = ownedByNormTitle[norm]
                                newlyOwned?.copy(
                                    discNumber = slot.discNumber,
                                    trackNumber = slot.trackNumber,
                                    acquisitionState = AcquisitionState.COMPLETED
                                ) ?: slot
                            }
                        }
                    } else {
                        mergedTracks
                    }
                    val actualOwnedCount = upgradedExisting.count { it.isAvailableOnJellyfin }.coerceAtLeast(mergedTracks.size)
                    existing.copy(
                        tracks = upgradedExisting,
                        ownedTrackCount = actualOwnedCount,
                        totalTrackCount = maxOf(existing.totalTrackCount, upgradedExisting.size)
                    )
                }
                recomputeOfflinePlan()
            }
        }

        if (col.kind == CollectionKind.ALBUM && session.panaConnectAvailable) {
            api.fetchPartialAlbum(session, col).onSuccess { enriched ->
                val mergedTracks = mergeWithLocalPaths(enriched.tracks)
                val withActiveJobs = applyJobsToCollections(
                    listOf(enriched.copy(tracks = mergedTracks)),
                    _uiState.value.allJobs
                ).first()
                if (!isRemoteOnly) {
                    persistCollectionTracks(col.id, withActiveJobs.tracks)
                    withContext(Dispatchers.IO) { dao.upsertCollections(listOf(withActiveJobs.toEntity())) }
                }
                updateCollectionInState(col.id) { withActiveJobs }
                recomputeOfflinePlan()
            }
        }
    }

    private suspend fun mergeWithLocalPaths(tracks: List<Track>): List<Track> = withContext(Dispatchers.IO) {
        val existingById = dao.getAllTracks().associateBy { it.id }
        tracks.map { t ->
            val localPath = existingById[t.id]?.localFilePath?.takeIf { File(it).exists() }
            t.copy(localFilePath = localPath, isCachedOffline = localPath != null)
        }
    }

    private suspend fun persistCollectionTracks(collectionId: String, tracks: List<Track>) = withContext(Dispatchers.IO) {
        val existingById = dao.getAllTracks().associateBy { it.id }
        val entities = tracks.map { t ->
            val existing = existingById[t.id]
            val entity = t.toEntity(existing?.localFilePath)
            if (!existing?.localFilePath.isNullOrBlank() && existing!!.estimatedSizeBytes > 0L) {
                entity.copy(estimatedSizeBytes = existing.estimatedSizeBytes)
            } else {
                entity
            }
        }
        dao.upsertTracks(entities)
        dao.clearCrossRefsForCollection(collectionId)
        dao.upsertCrossRefs(tracks.mapIndexed { idx, t -> CollectionTrackCrossRef(collectionId, t.id, idx) })
    }

    private fun refreshRemoteLibrary(session: JellyfinSession) {
        viewModelScope.launch {
            performRemoteLibraryRefresh(session, enqueueOfflineWorker = true)
        }
    }

    private suspend fun performRemoteLibraryRefresh(
        session: JellyfinSession,
        enqueueOfflineWorker: Boolean
    ) {
        _uiState.update { it.copy(isLoadingLibrary = true) }
        val bridgeOk = api.checkPanaConnectAvailable(session)
        val isAdmin = api.fetchIsAdmin(session)
        val updatedSession = session.copy(panaConnectAvailable = bridgeOk, isAdmin = isAdmin)
        persistSession(updatedSession)
        _uiState.update { it.copy(session = updatedSession) }

        if (isAdmin && bridgeOk) {
            api.fetchServerAudioSettings(updatedSession).onSuccess { audio ->
                _uiState.update { it.copy(serverAudioSettings = audio) }
            }
        }

        api.fetchLibraryCollections(updatedSession)
            .onSuccess { remoteCols ->
                val existingLocal = withContext(Dispatchers.IO) { dao.getAllCollections().associateBy { it.id } }
                val existingColsById = _uiState.value.collections.associateBy { it.id }

                val merged = remoteCols.map { remote ->
                    val local = existingLocal[remote.id]
                    val inMem = existingColsById[remote.id]
                    val explicit = (remote.id in explicitDownloadIds) || (local?.isExplicitlyDownloaded == true)
                    val keptTracks = inMem?.tracks.orEmpty()
                    val resolvedTotal = if (keptTracks.size > remote.totalTrackCount) keptTracks.size else remote.totalTrackCount
                    val resolvedOwned = maxOf(remote.ownedTrackCount, keptTracks.count { it.isAvailableOnJellyfin })
                    remote.copy(
                        totalTrackCount = resolvedTotal,
                        ownedTrackCount = resolvedOwned,
                        isPinned = (remote.id in pinnedCollectionIds) || (local?.isPinned == true),
                        isFavorite = remote.isFavorite,
                        isExplicitlyDownloaded = explicit,
                        isAutoCachedOffline = local?.isAutoCachedOffline ?: false,
                        lastAccessedEpochMs = local?.lastAccessedEpochMs ?: System.currentTimeMillis(),
                        tracks = keptTracks
                    )
                }

                val favTracks = api.fetchFavoriteTracks(updatedSession).getOrElse {
                    existingColsById[SMART_FAVOURITES_PLAYLIST_ID]?.tracks.orEmpty()
                }
                val mergedFavTracks = mergeWithLocalPaths(favTracks)
                val smartFavouritesList = if (mergedFavTracks.isNotEmpty()) {
                    listOf(
                        MusicCollection(
                            id = SMART_FAVOURITES_PLAYLIST_ID,
                            kind = CollectionKind.PLAYLIST,
                            title = str(R.string.favourites_playlist_title),
                            subtitle = str(R.string.detail_tracks_count, mergedFavTracks.size),
                            coverUrl = mergedFavTracks.firstOrNull()?.coverUrl,
                            totalTrackCount = mergedFavTracks.size,
                            ownedTrackCount = mergedFavTracks.size,
                            isPinned = true,
                            isFavorite = true,
                            isExplicitlyDownloaded = true,
                            lastAccessedEpochMs = System.currentTimeMillis(),
                            tracks = mergedFavTracks
                        )
                    )
                } else emptyList()

                val localImported = _uiState.value.collections.filter { it.id.startsWith("imp_") }
                val finalList = (smartFavouritesList + localImported + merged).distinctBy { it.id }

                withContext(Dispatchers.IO) {
                    dao.upsertCollections(finalList.map { it.toEntity() })
                    if (mergedFavTracks.isNotEmpty()) {
                        persistCollectionTracks(SMART_FAVOURITES_PLAYLIST_ID, mergedFavTracks)
                    } else {
                        dao.clearCrossRefsForCollection(SMART_FAVOURITES_PLAYLIST_ID)
                        dao.deleteCollectionById(SMART_FAVOURITES_PLAYLIST_ID)
                    }
                }
                _uiState.update { it.copy(collections = finalList, isLoadingLibrary = false, isRefreshingLibrary = false) }
                recomputeOfflinePlan()

                if (enqueueOfflineWorker) {
                    PanaOfflineSyncWorker.enqueue(appContext, _uiState.value.offlineConfig.wifiOnly)
                    PanaOfflineSyncWorker.enqueuePeriodic(appContext, _uiState.value.offlineConfig.wifiOnly)
                }

                api.fetchRecentlyPlayedAlbums(updatedSession).onSuccess { recentPlayed ->
                    val enriched = recentPlayed.map { rp ->
                        finalList.firstOrNull { it.id == rp.id } ?: rp
                    }
                    _uiState.update { it.copy(recentlyPlayedAlbums = enriched) }
                }

                if (enqueueOfflineWorker) {
                    val seedArtist = merged.firstOrNull { !it.artist.isNullOrBlank() }?.artist
                    if (!seedArtist.isNullOrBlank() && updatedSession.panaConnectAvailable) {
                        api.universalSearch(updatedSession, seedArtist).onSuccess { res ->
                            val ownedTitles = merged.map { it.title.lowercase() }.toSet()
                            val fresh = res.albums.filterNot { it.title.lowercase() in ownedTitles }
                            _uiState.update { it.copy(discoverAlbums = fresh) }
                        }
                    }
                }
            }
            .onFailure {
                _uiState.update { it.copy(isLoadingLibrary = false, isRefreshingLibrary = false) }
            }
    }

    private fun updateCollectionInState(collectionId: String, transform: (MusicCollection) -> MusicCollection) {
        _uiState.update { s ->
            s.copy(
                collections = s.collections.map { if (it.id == collectionId) transform(it) else it },
                recentlyPlayedAlbums = s.recentlyPlayedAlbums.map { if (it.id == collectionId) transform(it) else it },
                previewRemoteAlbum = s.previewRemoteAlbum?.let { if (it.id == collectionId) transform(it) else it }
            )
        }
    }

    private fun markTrackStateLocally(trackId: String, state: AcquisitionState) {
        _uiState.update { s ->
            s.copy(
                collections = s.collections.map { col ->
                    col.copy(tracks = col.tracks.map { t -> if (t.id == trackId) t.copy(acquisitionState = state) else t })
                },
                previewRemoteAlbum = s.previewRemoteAlbum?.let { col ->
                    col.copy(tracks = col.tracks.map { t -> if (t.id == trackId) t.copy(acquisitionState = state) else t })
                },
                remoteSearchHits = s.remoteSearchHits.map { t ->
                    if (t.id == trackId) t.copy(acquisitionState = state) else t
                },
                artistDetail = s.artistDetail?.let { ad ->
                    ad.copy(remoteTracks = ad.remoteTracks.map { t -> if (t.id == trackId) t.copy(acquisitionState = state) else t })
                }
            )
        }
    }

    private fun restorePersistedState() {
        runCatching {
            val savedSort = prefs.getString("library_sort_mode", null)?.let {
                runCatching { LibrarySortMode.valueOf(it) }.getOrNull()
            } ?: LibrarySortMode.RECENT
            _uiState.update { it.copy(librarySortMode = savedSort) }
            prefs.getString("offline_config", null)?.let { raw ->
                _uiState.update { it.copy(offlineConfig = json.decodeFromString<OfflineAudioConfig>(raw)) }
            }
            SecureSessionStore.readSession(appContext)?.let { savedSession ->
                _uiState.update { it.copy(session = savedSession) }
            }
            prefs.getString("recent_searches", null)?.let { raw ->
                _uiState.update { it.copy(recentSearches = json.decodeFromString<List<String>>(raw)) }
            }
            prefs.getString("playback_snapshot", null)?.let { raw ->
                val snap = json.decodeFromString<PlaybackSnapshot>(raw)
                if (snap.queue.isNotEmpty()) {
                    player.restoreQueue(
                        tracks = refreshStreamUrls(snap.queue),
                        startIndex = snap.currentIndex,
                        positionMs = snap.positionMs,
                        shuffleEnabled = snap.shuffleEnabled
                    )
                }
            }
        }
    }

    private fun persistSession(session: JellyfinSession?) {
        SecureSessionStore.writeSession(appContext, session)
    }

    private fun persistOfflineConfig(config: OfflineAudioConfig) {
        prefs.edit().putString("offline_config", json.encodeToString(config)).apply()
    }

    private fun recomputeOfflinePlan() {
        recomputePlanJob?.cancel()
        recomputePlanJob = viewModelScope.launch {
            val state = _uiState.value
            val downloadEverything = state.offlineConfig.downloadMode == OfflineDownloadMode.EVERYTHING
            val maxBytes = state.offlineConfig.maxUnpinnedStorageGb.toLong() * 1_000_000_000L

            val plan = withContext(Dispatchers.IO) {
                val roomCols = dao.getAllCollections()
                val roomTracks = dao.getAllTracks().associateBy { it.id }
                val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }
                val inMemById = state.collections.associateBy { it.id }

                val units = if (roomCols.isNotEmpty()) {
                    roomCols.map { col ->
                        val colTracks = crossRefs[col.id].orEmpty()
                            .mapNotNull { ref -> roomTracks[ref.trackId] }
                            .filter { it.isAvailableOnJellyfin }
                            .map { entity ->
                                val actualSize = entity.localFilePath
                                    ?.let { path -> File(path).takeIf { f -> f.exists() }?.length() }
                                    ?.takeIf { it > 0L }
                                    ?: entity.estimatedSizeBytes.coerceAtLeast(1_000_000L)
                                OfflineTrackSize(entity.id, actualSize)
                            }
                        val fallbackInMem = if (colTracks.isEmpty()) {
                            inMemById[col.id]?.tracks.orEmpty()
                                .filter { it.isAvailableOnJellyfin }
                                .map { OfflineTrackSize(it.id, it.estimatedSizeBytes.coerceAtLeast(1_000_000L)) }
                        } else colTracks
                        val isPinnedUnit = col.isExplicitlyDownloaded ||
                            col.id in explicitDownloadIds ||
                            col.isFavorite ||
                            col.id == SMART_FAVOURITES_PLAYLIST_ID
                        OfflineCollectionUnit(
                            id = col.id,
                            kind = col.toDomain().kind,
                            isExplicitlyDownloaded = isPinnedUnit,
                            lastAccessedEpochMs = col.lastAccessedEpochMs,
                            tracks = fallbackInMem
                        )
                    }
                } else {
                    state.collections.map { col ->
                        val isPinnedUnit = col.isExplicitlyDownloaded ||
                            col.id in explicitDownloadIds ||
                            col.isFavorite ||
                            col.id == SMART_FAVOURITES_PLAYLIST_ID
                        OfflineCollectionUnit(
                            id = col.id,
                            kind = col.kind,
                            isExplicitlyDownloaded = isPinnedUnit,
                            lastAccessedEpochMs = col.lastAccessedEpochMs,
                            tracks = col.tracks
                                .filter { it.isAvailableOnJellyfin }
                                .map { OfflineTrackSize(it.id, it.estimatedSizeBytes.coerceAtLeast(1_000_000L)) }
                        )
                    }
                }

                AtomicOfflinePlanner.computePlan(
                    allCollections = units,
                    currentlyOnDiskTrackIds = emptySet(),
                    autoDownloadUnpinned = downloadEverything,
                    maxUnpinnedBytes = maxBytes
                )
            }

            _uiState.update { s ->
                s.copy(
                    offlinePlan = plan,
                    collections = s.collections.map { col ->
                        col.copy(
                            isExplicitlyDownloaded = col.isExplicitlyDownloaded || col.id in explicitDownloadIds || col.id == SMART_FAVOURITES_PLAYLIST_ID,
                            isAutoCachedOffline = col.id in plan.autoCachedCollectionIds
                        )
                    }
                )
            }
        }
    }

    override fun onCleared() {
        quickConnectPollJob?.cancel()
        acquisitionPollJob?.cancel()
        postAcquisitionRefreshJob?.cancel()
        offlineScheduleJob?.cancel()
        recomputePlanJob?.cancel()
        externalExportJob?.cancel()
        lyricsFetchJob?.cancel()
        sleepTimerJob?.cancel()
        player.release()
        super.onCleared()
    }
}
