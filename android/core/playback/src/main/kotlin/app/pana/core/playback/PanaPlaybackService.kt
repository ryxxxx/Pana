package app.pana.core.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import app.pana.core.database.PanaDatabase
import app.pana.core.database.toDomain
import app.pana.core.model.CollectionKind
import app.pana.core.model.SMART_FAVOURITES_PLAYLIST_ID
import app.pana.core.model.Track
import app.pana.core.network.PanaApiClient
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Foreground Media3 MediaLibraryService providing:
 * - Background playback, lockscreen/Bluetooth media controls, and Android Auto browse tree
 * - Caller package/UID verification (preventing untrusted local apps from binding)
 * - Origin-scoped Jellyfin HTTP auth header attachment (blocking redirect/cross-host token leaks)
 */
class PanaPlaybackService : MediaLibraryService() {
    private var mediaLibrarySession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api by lazy {
        PanaApiClient(
            requireHttpsEverywhereProvider = { SecureSessionStore.isHttpsRequiredEverywhere(this) }
        )
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val notificationProvider = DefaultMediaNotificationProvider.Builder(this).build()
        notificationProvider.setSmallIcon(R.drawable.ic_pana_notification)
        setMediaNotificationProvider(notificationProvider)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val authedDataSourceFactory = DataSource.Factory {
            OriginScopedJellyfinDataSource(this)
        }

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(authedDataSourceFactory))
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val sessionActivity = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        val extras = Bundle().apply {
            putInt(EXTRA_AUDIO_SESSION_ID, player.audioSessionId)
        }

        val builder = MediaLibrarySession.Builder(this, player, PanaLibraryCallback())
            .setSessionExtras(extras)
        if (sessionActivity != null) {
            builder.setSessionActivity(sessionActivity)
        }
        mediaLibrarySession = builder.build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        val session = mediaLibrarySession ?: return null
        if (!isTrustedController(session, controllerInfo)) {
            return null
        }
        return session
    }

    private fun isTrustedController(
        session: MediaLibrarySession,
        info: MediaSession.ControllerInfo
    ): Boolean {
        if (info.uid == Process.myUid() || info.uid == Process.SYSTEM_UID) return true
        if (session.isMediaNotificationController(info)) return true
        return info.packageName in TRUSTED_MEDIA_HOST_PACKAGES
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        mediaLibrarySession?.run {
            player.release()
            release()
            mediaLibrarySession = null
        }
        super.onDestroy()
    }

    /**
     * Attaches Jellyfin auth headers ONLY when the target URI matches the configured Jellyfin
     * server origin, and disables cross-protocol (HTTPS -> HTTP) redirect downgrades.
     */
    @OptIn(UnstableApi::class)
    private inner class OriginScopedJellyfinDataSource(
        private val context: android.content.Context
    ) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var activeDelegate: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners.add(transferListener)
            activeDelegate?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") {
                val requireHttps = SecureSessionStore.isHttpsRequiredEverywhere(context)
                PanaApiClient.enforceTransportAllowed(dataSpec.uri.toString(), requireHttps)
            }
            val session = SecureSessionStore.readSession(context)
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(false)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)

            if ((scheme == "http" || scheme == "https") &&
                session != null &&
                session.accessToken.isNotBlank() &&
                PanaApiClient.isSameOrigin(dataSpec.uri.toString(), session.serverUrl)
            ) {
                httpFactory.setDefaultRequestProperties(
                    mapOf(
                        "Authorization" to """MediaBrowser Token="${session.accessToken}"""",
                        "X-Emby-Token" to session.accessToken
                    )
                )
            }

            val delegate = DefaultDataSource(context, httpFactory.createDataSource())
            listeners.forEach { delegate.addTransferListener(it) }
            activeDelegate = delegate
            return delegate.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            activeDelegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = activeDelegate?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            activeDelegate?.responseHeaders ?: emptyMap()

        override fun close() {
            activeDelegate?.close()
            activeDelegate = null
        }
    }

    /**
     * Android Auto & Automotive OS browse tree backed by Room + Jellyfin.
     */
    private inner class PanaLibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = browsableFolder(NODE_ROOT, "Pana", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = futureIo {
            val dao = PanaDatabase.getInstance(this@PanaPlaybackService).panaDao()
            val items: List<MediaItem> = when (parentId) {
                NODE_ROOT -> listOf(
                    browsableFolder(NODE_FAVOURITES, "Favourites", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                    browsableFolder(NODE_PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                    browsableFolder(NODE_ALBUMS, "Albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                    browsableFolder(NODE_DOWNLOADED, "Downloaded", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                )
                NODE_FAVOURITES -> {
                    val favTracks = dao.getTracksForCollection(SMART_FAVOURITES_PLAYLIST_ID)
                        .ifEmpty { dao.getAllTracks().filter { it.isFavorite } }
                    favTracks.mapNotNull { toPlayableMediaItem(it.toDomain()) }
                }
                NODE_PLAYLISTS -> {
                    dao.getAllCollections()
                        .filter { it.kind == CollectionKind.PLAYLIST.name && it.id != SMART_FAVOURITES_PLAYLIST_ID }
                        .map { col ->
                            browsableFolder(
                                id = "$PREFIX_COLLECTION${col.id}",
                                title = col.title,
                                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                subtitle = col.subtitle,
                                artworkUrl = col.coverUrl
                            )
                        }
                }
                NODE_ALBUMS -> {
                    dao.getAllCollections()
                        .filter { it.kind == CollectionKind.ALBUM.name }
                        .map { col ->
                            browsableFolder(
                                id = "$PREFIX_COLLECTION${col.id}",
                                title = col.title,
                                mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
                                subtitle = col.artist ?: col.subtitle,
                                artworkUrl = col.coverUrl
                            )
                        }
                }
                NODE_DOWNLOADED -> {
                    dao.getDownloadedTracks()
                        .filter { !it.localFilePath.isNullOrBlank() && File(it.localFilePath!!).exists() }
                        .mapNotNull { toPlayableMediaItem(it.toDomain()) }
                }
                else -> {
                    if (parentId.startsWith(PREFIX_COLLECTION)) {
                        val colId = parentId.removePrefix(PREFIX_COLLECTION)
                        val cached = dao.getTracksForCollection(colId).map { it.toDomain() }
                        val resolved = if (cached.isNotEmpty()) {
                            cached
                        } else {
                            val jfSession = SecureSessionStore.readSession(this@PanaPlaybackService)
                            val colEntity = dao.getCollectionById(colId)
                            if (jfSession != null && colEntity != null) {
                                api.fetchJellyfinCollectionTracks(jfSession, colEntity.toDomain()).getOrDefault(emptyList())
                            } else emptyList()
                        }
                        resolved.mapNotNull { toPlayableMediaItem(it) }
                    } else emptyList()
                }
            }
            LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> = futureIo {
            val dao = PanaDatabase.getInstance(this@PanaPlaybackService).panaDao()
            val entity = dao.getTrackById(mediaId)
            val item = entity?.let { toPlayableMediaItem(it.toDomain()) }
            if (item != null) LibraryResult.ofItem(item, null)
            else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> = futureIo {
            val dao = PanaDatabase.getInstance(this@PanaPlaybackService).panaDao()
            mediaItems.map { item ->
                if (item.localConfiguration?.uri != null) {
                    item
                } else {
                    val entity = dao.getTrackById(item.mediaId)
                    entity?.let { toPlayableMediaItem(it.toDomain()) } ?: item
                }
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> = futureIo {
            val hits = searchLocalTracks(query)
            session.notifySearchResultChanged(browser, query, hits.size, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = futureIo {
            val hits = searchLocalTracks(query)
            LibraryResult.ofItemList(ImmutableList.copyOf(hits), params)
        }

        private suspend fun searchLocalTracks(rawQuery: String): List<MediaItem> {
            val q = rawQuery.trim()
            if (q.isEmpty()) return emptyList()
            val dao = PanaDatabase.getInstance(this@PanaPlaybackService).panaDao()
            val ftsToken = q.split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .joinToString(" ") { "${it.replace("\"", "")}*" }
            val entities = runCatching { dao.searchLocalTracksFts(ftsToken) }.getOrDefault(emptyList())
            return entities.mapNotNull { toPlayableMediaItem(it.toDomain()) }
        }

        private fun browsableFolder(
            id: String,
            title: String,
            mediaType: Int,
            subtitle: String? = null,
            artworkUrl: String? = null
        ): MediaItem = MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artworkUrl?.let { Uri.parse(it) })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .build()
            )
            .build()

        private fun toPlayableMediaItem(track: Track): MediaItem? {
            val localExists = !track.localFilePath.isNullOrBlank() && File(track.localFilePath!!).exists()
            val jfSession = SecureSessionStore.readSession(this@PanaPlaybackService)
            val resolvedStreamUrl = track.streamUrl
                ?: if (jfSession != null && track.isAvailableOnJellyfin) api.buildAudioStreamUrl(jfSession, track.id) else null

            val uri: Uri = when {
                localExists -> Uri.fromFile(File(track.localFilePath!!))
                !resolvedStreamUrl.isNullOrBlank() -> Uri.parse(resolvedStreamUrl)
                else -> return null
            }

            return MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.artist)
                        .setAlbumTitle(track.albumTitle)
                        .setArtworkUri(PanaApiClient.scrubUrlApiKey(track.coverUrl)?.let { Uri.parse(it) })
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .build()
                )
                .build()
        }

        private fun <T> futureIo(block: suspend () -> T): ListenableFuture<T> {
            val future = SettableFuture.create<T>()
            serviceScope.launch {
                runCatching { block() }
                    .onSuccess { future.set(it) }
                    .onFailure { future.setException(it) }
            }
            return future
        }
    }

    companion object {
        const val EXTRA_AUDIO_SESSION_ID = "pana_audio_session_id"

        private const val NODE_ROOT = "pana_root"
        private const val NODE_FAVOURITES = "pana_node_favourites"
        private const val NODE_PLAYLISTS = "pana_node_playlists"
        private const val NODE_ALBUMS = "pana_node_albums"
        private const val NODE_DOWNLOADED = "pana_node_downloaded"
        private const val PREFIX_COLLECTION = "pana_col:"

        private val TRUSTED_MEDIA_HOST_PACKAGES = setOf(
            "com.android.systemui",
            "com.android.bluetooth",
            "com.google.android.projection.gearhead", // Android Auto
            "com.google.android.carassistant",
            "com.android.car.media",
            "com.google.android.googlequicksearchbox",
            "com.google.android.wearable.app"
        )
    }
}
