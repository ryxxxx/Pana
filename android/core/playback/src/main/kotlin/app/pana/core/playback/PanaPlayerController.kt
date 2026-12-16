package app.pana.core.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.pana.core.model.Track
import app.pana.core.network.PanaApiClient
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Reactive playback controller bound to background [PanaPlaybackService] via Media3 [MediaController].
 * - Survives app backgrounding with full system media notification & lockscreen artwork.
 * - Prefers local offline `.opus` files (`localFilePath`) when present, falling back to Jellyfin streaming.
 * - Automatically skips grayed-out unavailable tracks and drives a smooth 500ms position ticker.
 */
class PanaPlayerController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingPlayRequest: PendingLoadRequest? = null
    private var tickerJob: Job? = null
    private var originalContextTracks: List<Track> = emptyList()
    private var lastErrorRecoveryTrackId: String? = null

    private data class PendingLoadRequest(
        val tracks: List<Track>,
        val startIndex: Int,
        val startPositionMs: Long,
        val autoPlay: Boolean,
        val shuffleEnabled: Boolean
    )

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncFromPlayer()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            syncFromPlayer()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncFromPlayer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                lastErrorRecoveryTrackId = null
            }
            syncFromPlayer()
        }

        override fun onPlayerError(error: PlaybackException) {
            val mc = controller ?: return
            val currentId = mc.currentMediaItem?.mediaId
            if (mc.playWhenReady && mc.mediaItemCount > 0 && currentId != null && currentId != lastErrorRecoveryTrackId) {
                lastErrorRecoveryTrackId = currentId
                mc.prepare()
                mc.play()
            } else {
                syncFromPlayer()
            }
        }
    }

    init {
        val token = SessionToken(appContext, ComponentName(appContext, PanaPlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching { future.get() }.onSuccess { mc ->
                    controller = mc
                    mc.addListener(listener)
                    val pending = pendingPlayRequest
                    if (pending != null) {
                        pendingPlayRequest = null
                        applyLoadRequest(mc, pending)
                    } else {
                        syncFromPlayer()
                    }
                }
            },
            { runnable -> Handler(Looper.getMainLooper()).post(runnable) }
        )
    }

    fun playTracks(tracks: List<Track>, startTrackId: String? = null) {
        val playable = tracks.filter { it.isAvailableOnJellyfin || hasLocalFile(it) }
        if (playable.isEmpty()) return

        originalContextTracks = playable

        val rawStartIndex = startTrackId?.let { id ->
            playable.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        } ?: 0

        val current = _state.value
        val selected = playable[rawStartIndex]

        val queueToPlay: List<Track>
        val startIndex: Int
        if (current.shuffleEnabled && playable.size > 1) {
            val restShuffled = playable.filterIndexed { i, _ -> i != rawStartIndex }.shuffled()
            queueToPlay = listOf(selected) + restShuffled
            startIndex = 0
        } else {
            queueToPlay = playable
            startIndex = rawStartIndex
        }

        _state.value = current.copy(
            currentTrack = selected,
            queue = queueToPlay,
            currentIndex = startIndex,
            isPlaying = true,
            positionMs = 0L,
            durationMs = selected.durationMs
        )

        val request = PendingLoadRequest(
            tracks = queueToPlay,
            startIndex = startIndex,
            startPositionMs = 0L,
            autoPlay = true,
            shuffleEnabled = current.shuffleEnabled
        )

        val mc = controller
        if (mc == null) {
            pendingPlayRequest = request
            return
        }
        applyLoadRequest(mc, request)
    }

    fun playTracksShuffled(tracks: List<Track>) {
        val playable = tracks.filter { it.isAvailableOnJellyfin || hasLocalFile(it) }
        if (playable.isEmpty()) return

        originalContextTracks = playable
        val shuffled = playable.shuffled()
        val first = shuffled.first()
        val current = _state.value

        _state.value = current.copy(
            currentTrack = first,
            queue = shuffled,
            currentIndex = 0,
            isPlaying = true,
            positionMs = 0L,
            durationMs = first.durationMs,
            shuffleEnabled = true
        )

        val request = PendingLoadRequest(
            tracks = shuffled,
            startIndex = 0,
            startPositionMs = 0L,
            autoPlay = true,
            shuffleEnabled = true
        )

        val mc = controller
        if (mc == null) {
            pendingPlayRequest = request
            return
        }
        applyLoadRequest(mc, request)
    }

    fun restoreQueue(
        tracks: List<Track>,
        startIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean
    ) {
        val playable = tracks.filter { it.isAvailableOnJellyfin || hasLocalFile(it) }
        if (playable.isEmpty()) return
        originalContextTracks = playable
        val safeIdx = startIndex.coerceIn(0, playable.lastIndex)
        val selected = playable[safeIdx]
        val safePos = positionMs.coerceAtLeast(0L)

        _state.update { prev ->
            prev.copy(
                currentTrack = selected,
                queue = playable,
                currentIndex = safeIdx,
                isPlaying = false,
                positionMs = safePos,
                durationMs = selected.durationMs,
                shuffleEnabled = shuffleEnabled
            )
        }

        val request = PendingLoadRequest(
            tracks = playable,
            startIndex = safeIdx,
            startPositionMs = safePos,
            autoPlay = false,
            shuffleEnabled = shuffleEnabled
        )

        val mc = controller
        if (mc == null) {
            pendingPlayRequest = request
            return
        }
        if (mc.mediaItemCount == 0) {
            applyLoadRequest(mc, request)
        }
    }

    private fun applyLoadRequest(mc: MediaController, req: PendingLoadRequest) {
        val mediaItems = req.tracks.mapNotNull { buildMediaItemOrNull(it) }
        if (mediaItems.isEmpty()) return

        val resolvedIndex = req.startIndex.coerceIn(0, mediaItems.lastIndex)
        mc.shuffleModeEnabled = false
        mc.repeatMode = Player.REPEAT_MODE_OFF
        mc.volume = 1f
        mc.setMediaItems(mediaItems, resolvedIndex, req.startPositionMs)
        mc.prepare()
        if (req.autoPlay) {
            mc.play()
            startPositionTicker()
        } else {
            mc.pause()
        }
    }

    fun toggleShuffle() {
        val current = _state.value
        val nextShuffle = !current.shuffleEnabled
        val currentTrack = current.currentTrack
        val curIdx = current.currentIndex

        if (currentTrack == null || curIdx !in current.queue.indices) {
            _state.update { it.copy(shuffleEnabled = nextShuffle) }
            return
        }

        val context = originalContextTracks.ifEmpty { current.queue }
        val keptPrefix = current.queue.subList(0, curIdx + 1)

        val newUpcoming: List<Track> = if (nextShuffle) {
            val others = context.filterNot { it.id == currentTrack.id }
            others.shuffled()
        } else {
            val origIdx = context.indexOfFirst { it.id == currentTrack.id }
            if (origIdx >= 0 && origIdx < context.lastIndex) {
                context.subList(origIdx + 1, context.size)
            } else {
                emptyList()
            }
        }

        val updatedQueue = keptPrefix + newUpcoming
        _state.update { it.copy(shuffleEnabled = nextShuffle, queue = updatedQueue) }

        val mc = controller ?: return
        val removeFrom = (curIdx + 1).coerceAtMost(mc.mediaItemCount)
        if (removeFrom < mc.mediaItemCount) {
            mc.removeMediaItems(removeFrom, mc.mediaItemCount)
        }
        val upcomingItems = newUpcoming.mapNotNull { buildMediaItemOrNull(it) }
        if (upcomingItems.isNotEmpty()) {
            mc.addMediaItems(upcomingItems)
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val current = _state.value
        if (fromIndex !in current.queue.indices || toIndex !in current.queue.indices || fromIndex == toIndex) return
        val updated = current.queue.toMutableList()
        val moved = updated.removeAt(fromIndex)
        updated.add(toIndex, moved)

        val curIdx = current.currentIndex
        val newCurIdx = when {
            curIdx == fromIndex -> toIndex
            fromIndex < curIdx && toIndex >= curIdx -> curIdx - 1
            fromIndex > curIdx && toIndex <= curIdx -> curIdx + 1
            else -> curIdx
        }

        _state.update { it.copy(queue = updated, currentIndex = newCurIdx) }
        val mc = controller
        if (mc != null && fromIndex < mc.mediaItemCount && toIndex < mc.mediaItemCount) {
            mc.moveMediaItem(fromIndex, toIndex)
        }
    }

    private fun isActivelyPlaying(mc: MediaController): Boolean =
        mc.isPlaying || (mc.playWhenReady && mc.playbackState == Player.STATE_BUFFERING)

    fun togglePlayPause() {
        val mc = controller ?: return
        if (isActivelyPlaying(mc)) {
            mc.pause()
        } else {
            mc.volume = 1f
            if (mc.playbackState == Player.STATE_IDLE) {
                mc.prepare()
            } else if (mc.playbackState == Player.STATE_ENDED) {
                mc.seekTo(mc.currentMediaItemIndex.coerceAtLeast(0), 0L)
            }
            mc.play()
        }
        syncFromPlayer()
    }

    fun pause() {
        controller?.pause()
    }

    fun setVolume(volume: Float) {
        controller?.volume = volume.coerceIn(0f, 1f)
    }

    fun clearUpcomingQueue() {
        val current = _state.value
        val curIdx = current.currentIndex
        if (curIdx !in current.queue.indices) return
        val kept = current.queue.subList(0, curIdx + 1).toList()
        _state.update { it.copy(queue = kept) }
        val mc = controller ?: return
        val removeFrom = (curIdx + 1).coerceAtMost(mc.mediaItemCount)
        if (removeFrom < mc.mediaItemCount) {
            mc.removeMediaItems(removeFrom, mc.mediaItemCount)
        }
    }

    fun stopAndClearAll() {
        stopPositionTicker()
        pendingPlayRequest = null
        originalContextTracks = emptyList()
        controller?.let { mc ->
            mc.stop()
            mc.clearMediaItems()
        }
        _state.value = PlaybackState()
    }

    fun skipNext() {
        val mc = controller ?: return
        if (mc.mediaItemCount == 0) return
        mc.volume = 1f
        if (mc.hasNextMediaItem()) {
            mc.seekToNextMediaItem()
        } else {
            mc.seekTo(0, 0L)
        }
        if (mc.playbackState == Player.STATE_IDLE) {
            mc.prepare()
        }
        mc.play()
        syncFromPlayer()
    }

    fun skipPrevious() {
        val mc = controller ?: return
        if (mc.mediaItemCount == 0) return
        mc.volume = 1f
        if (mc.currentPosition > 3500L) {
            mc.seekTo(0L)
        } else if (mc.hasPreviousMediaItem()) {
            mc.seekToPreviousMediaItem()
        } else {
            mc.seekTo(0L)
        }
        if (mc.playbackState == Player.STATE_IDLE) {
            mc.prepare()
        }
        mc.play()
        syncFromPlayer()
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        controller?.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun skipToQueueIndex(index: Int) {
        val current = _state.value
        if (index !in current.queue.indices) return
        val mc = controller ?: return
        if (index < mc.mediaItemCount) {
            mc.volume = 1f
            mc.seekTo(index, 0L)
            if (mc.playbackState == Player.STATE_IDLE) {
                mc.prepare()
            }
            mc.play()
            syncFromPlayer()
        }
    }

    fun playNext(track: Track) {
        if (!track.isAvailableOnJellyfin && !hasLocalFile(track)) return
        val current = _state.value
        val mc = controller
        if (current.queue.isEmpty() || mc == null || mc.mediaItemCount == 0) {
            playTracks(listOf(track), track.id)
            return
        }
        val insertIndex = (current.currentIndex + 1).coerceIn(0, current.queue.size)
        val item = buildMediaItemOrNull(track) ?: return
        _state.update { it.copy(queue = current.queue.toMutableList().apply { add(insertIndex, track) }) }
        mc.addMediaItem(insertIndex.coerceAtMost(mc.mediaItemCount), item)
    }

    fun addToQueue(track: Track) {
        if (!track.isAvailableOnJellyfin && !hasLocalFile(track)) return
        val current = _state.value
        val mc = controller
        if (current.queue.isEmpty() || mc == null || mc.mediaItemCount == 0) {
            playTracks(listOf(track), track.id)
            return
        }
        val item = buildMediaItemOrNull(track) ?: return
        _state.update { it.copy(queue = current.queue + track) }
        mc.addMediaItem(item)
    }

    fun removeFromQueue(index: Int) {
        val current = _state.value
        if (index !in current.queue.indices || index == current.currentIndex) return
        val updatedQueue = current.queue.toMutableList().apply { removeAt(index) }
        val newIndex = if (index < current.currentIndex) current.currentIndex - 1 else current.currentIndex
        _state.update { it.copy(queue = updatedQueue, currentIndex = newIndex) }
        val mc = controller
        if (mc != null && index < mc.mediaItemCount) {
            mc.removeMediaItem(index)
        }
    }

    fun updateTrackFavoriteFlag(trackId: String, isFavorite: Boolean) {
        _state.update { s ->
            s.copy(
                currentTrack = s.currentTrack?.let { if (it.id == trackId) it.copy(isFavorite = isFavorite) else it },
                queue = s.queue.map { if (it.id == trackId) it.copy(isFavorite = isFavorite) else it }
            )
        }
    }

    private fun syncFromPlayer() {
        val mc = controller ?: return
        val idx = mc.currentMediaItemIndex
        val duration = mc.duration.takeIf { it > 0L } ?: _state.value.queue.getOrNull(idx)?.durationMs ?: 0L
        val pos = mc.currentPosition.coerceAtLeast(0L)
        val playing = isActivelyPlaying(mc)
        _state.update { s ->
            val resolvedTrack = s.queue.getOrNull(idx) ?: s.currentTrack
            s.copy(
                currentIndex = idx,
                currentTrack = resolvedTrack,
                isPlaying = playing,
                positionMs = pos,
                durationMs = duration
            )
        }
        if (playing) startPositionTicker() else stopPositionTicker()
    }

    private fun startPositionTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive) {
                val mc = controller
                if (mc != null) {
                    val dur = mc.duration.takeIf { it > 0L } ?: _state.value.durationMs
                    val playing = isActivelyPlaying(mc)
                    _state.update {
                        it.copy(
                            positionMs = mc.currentPosition.coerceAtLeast(0L),
                            durationMs = dur,
                            isPlaying = playing
                        )
                    }
                    if (!playing) break
                }
                delay(500L)
            }
        }
    }

    private fun stopPositionTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun hasLocalFile(track: Track): Boolean =
        !track.localFilePath.isNullOrBlank() && File(track.localFilePath!!).exists()

    private fun buildMediaItemOrNull(t: Track): MediaItem? {
        val uri: Uri = when {
            hasLocalFile(t) -> Uri.fromFile(File(t.localFilePath!!))
            !t.streamUrl.isNullOrBlank() -> Uri.parse(PanaApiClient.scrubUrlApiKey(t.streamUrl))
            else -> return null
        }

        val cleanArtUrl = PanaApiClient.scrubUrlApiKey(t.coverUrl)

        return MediaItem.Builder()
            .setMediaId(t.id)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.albumTitle)
                    .setArtworkUri(cleanArtUrl?.let { Uri.parse(it) })
                    .build()
            )
            .build()
    }

    fun release() {
        stopPositionTicker()
        controller?.removeListener(listener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        scope.cancel()
    }
}
