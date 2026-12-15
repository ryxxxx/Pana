package app.pana.core.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession

/**
 * Foreground Media3 MediaLibraryService shared across mobile and future Wear OS.
 * Provides background playback survival, Android lockscreen & notification media controls,
 * Bluetooth/headphone buttons, authenticated Jellyfin HTTP streaming, and gapless Opus/FLAC playback.
 */
class PanaPlaybackService : MediaLibraryService() {
    private var mediaLibrarySession: MediaLibrarySession? = null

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

        // Dynamically attach current Jellyfin auth headers to every HTTP stream request
        // (Jellyfin 12.x requires Authorization / X-Emby-Token headers on /Audio/{id}/universal)
        val authedDataSourceFactory = DataSource.Factory {
            val token = readActiveAccessToken()
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)
            if (!token.isNullOrBlank()) {
                httpFactory.setDefaultRequestProperties(
                    mapOf(
                        "Authorization" to """MediaBrowser Token="$token"""",
                        "X-Emby-Token" to token
                    )
                )
            }
            DefaultDataSource(this, httpFactory.createDataSource())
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

        val builder = MediaLibrarySession.Builder(this, player, object : MediaLibrarySession.Callback {})
        if (sessionActivity != null) {
            builder.setSessionActivity(sessionActivity)
        }
        mediaLibrarySession = builder.build()
    }

    private fun readActiveAccessToken(): String? {
        val raw = getSharedPreferences("pana_prefs", Context.MODE_PRIVATE)
            .getString("jellyfin_session", null) ?: return null
        return Regex(""""accessToken"\s*:\s*"([^"]+)"""").find(raw)?.groupValues?.getOrNull(1)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaLibrarySession?.run {
            player.release()
            release()
            mediaLibrarySession = null
        }
        super.onDestroy()
    }
}
