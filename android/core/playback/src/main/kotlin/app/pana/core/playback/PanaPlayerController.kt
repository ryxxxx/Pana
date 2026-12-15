package app.pana.core.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.pana.core.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

/**
 * Reactive playback controller backed by Media3 ExoPlayer.
 * Automatically filters out grayed-out / unavailable partial-album tracks
 * when enqueuing so playback seamlessly skips missing songs.
 */
class PanaPlayerController(context: Context) {

    private val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = player.currentMediaItemIndex
                _state.update { s ->
                    s.copy(
                        currentIndex = idx,
                        currentTrack = s.queue.getOrNull(idx),
                        durationMs = player.duration.coerceAtLeast(0L)
                    )
                }
            }
        })
    }

    fun playTracks(tracks: List<Track>, startTrackId: String? = null) {
        val playable = tracks.filter { it.isAvailableOnJellyfin }
        if (playable.isEmpty()) return

        val startIndex = startTrackId?.let { id ->
            playable.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        } ?: 0

        val selected = playable[startIndex]

        // Always update UI state immediately (even in preview mode without live stream URLs)
        _state.value = PlaybackState(
            currentTrack = selected,
            queue = playable,
            currentIndex = startIndex,
            isPlaying = true,
            positionMs = 0L,
            durationMs = selected.durationMs
        )

        val streamable = playable.filter { !it.streamUrl.isNullOrBlank() }
        if (streamable.isNotEmpty()) {
            val items = streamable.map { t ->
                MediaItem.Builder()
                    .setMediaId(t.id)
                    .setUri(t.streamUrl)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(t.title)
                            .setArtist(t.artist)
                            .setAlbumTitle(t.albumTitle)
                            .setArtworkUri(t.coverUrl?.let { Uri.parse(it) })
                            .build()
                    )
                    .build()
            }
            val streamIdx = streamable.indexOfFirst { it.id == selected.id }.coerceAtLeast(0)
            player.setMediaItems(items, streamIdx, 0L)
            player.prepare()
            player.play()
        }
    }

    fun togglePlayPause() {
        val current = _state.value
        if (player.mediaItemCount > 0) {
            if (player.isPlaying) player.pause() else player.play()
        } else {
            _state.update { it.copy(isPlaying = !it.isPlaying) }
        }
    }

    fun skipNext() {
        val current = _state.value
        if (current.queue.isEmpty()) return
        if (player.mediaItemCount > 0 && player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        } else {
            val nextIdx = (current.currentIndex + 1) % current.queue.size
            val nextTrack = current.queue[nextIdx]
            _state.update {
                it.copy(
                    currentIndex = nextIdx,
                    currentTrack = nextTrack,
                    durationMs = nextTrack.durationMs,
                    positionMs = 0L,
                    isPlaying = true
                )
            }
        }
    }

    fun skipPrevious() {
        val current = _state.value
        if (current.queue.isEmpty()) return
        if (player.mediaItemCount > 0 && player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else {
            val prevIdx = (current.currentIndex - 1 + current.queue.size) % current.queue.size
            val prevTrack = current.queue[prevIdx]
            _state.update {
                it.copy(
                    currentIndex = prevIdx,
                    currentTrack = prevTrack,
                    durationMs = prevTrack.durationMs,
                    positionMs = 0L,
                    isPlaying = true
                )
            }
        }
    }

    fun seekTo(positionMs: Long) {
        if (player.mediaItemCount > 0) player.seekTo(positionMs)
        _state.update { it.copy(positionMs = positionMs) }
    }

    fun release() {
        player.release()
    }
}
