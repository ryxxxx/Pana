package app.pana.mobile.offline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.pana.core.database.CollectionTrackCrossRef
import app.pana.core.database.PanaDatabase
import app.pana.core.database.toDomain
import app.pana.core.database.toEntity
import app.pana.core.model.JellyfinSession
import app.pana.core.model.OfflineAudioConfig
import app.pana.core.model.OfflineDownloadMode
import app.pana.core.model.SMART_FAVOURITES_PLAYLIST_ID
import app.pana.core.network.PanaApiClient
import app.pana.core.offline.AtomicOfflinePlanner
import app.pana.core.offline.OfflineCollectionUnit
import app.pana.core.offline.OfflineTrackSize
import app.pana.core.playback.SecureSessionStore
import app.pana.mobile.R
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Background WorkManager sync worker enforcing Pana's atomic whole-unit offline model:
 * - Explicitly downloaded collections and Favourites are always pinned first.
 * - In [OfflineDownloadMode.EVERYTHING], remaining whole playlists -> albums fill up to the storage cap.
 * - Sanitizes track IDs for filesystem safety, uses origin-scoped auth headers, and caches synced lyrics.
 */
class PanaOfflineSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val json = Json { ignoreUnknownKeys = true }
    private val http = PanaApiClient.buildHardenedHttpClient(
        connectTimeoutSec = 15,
        readTimeoutSec = 60,
        requireHttpsProvider = { SecureSessionStore.isHttpsRequiredEverywhere(appContext) }
    )

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val session = SecureSessionStore.readSession(applicationContext) ?: return@withContext Result.success()
        val prefs = applicationContext.getSharedPreferences("pana_prefs", Context.MODE_PRIVATE)

        val config = prefs.getString("offline_config", null)?.let { raw ->
            runCatching { json.decodeFromString<OfflineAudioConfig>(raw) }.getOrNull()
        } ?: OfflineAudioConfig()

        val explicitIds = prefs.getStringSet("explicit_download_ids", emptySet()).orEmpty()

        val db = PanaDatabase.getInstance(applicationContext)
        val dao = db.panaDao()
        val api = PanaApiClient(http)

        val offlineDir = File(applicationContext.filesDir, "offline_audio").apply { mkdirs() }
        val canonicalOfflineRoot = offlineDir.canonicalFile
        val downloadEverything = config.downloadMode == OfflineDownloadMode.EVERYTHING

        // 1. Hydrate Smart Favourites + eligible collections whose tracks aren't cached in Room yet
        val collections = dao.getAllCollections()
        val existingTracksById = dao.getAllTracks().associateBy { it.id }.toMutableMap()

        for (col in collections) {
            val isExplicitOrFav = col.isExplicitlyDownloaded || col.id in explicitIds || col.isFavorite || col.id == SMART_FAVOURITES_PLAYLIST_ID
            if (!isExplicitOrFav && !downloadEverything) continue
            val existingForCol = dao.getTracksForCollection(col.id)
            if (existingForCol.isEmpty() && col.ownedTrackCount > 0) {
                val fetchResult = if (col.id == SMART_FAVOURITES_PLAYLIST_ID) {
                    api.fetchFavoriteTracks(session)
                } else {
                    api.fetchJellyfinCollectionTracks(session, col.toDomain())
                }
                fetchResult.onSuccess { fetched ->
                    val entities = fetched.map { t -> t.toEntity(existingTracksById[t.id]?.localFilePath) }
                    dao.upsertTracks(entities)
                    dao.clearCrossRefsForCollection(col.id)
                    dao.upsertCrossRefs(
                        fetched.mapIndexed { idx, t -> CollectionTrackCrossRef(col.id, t.id, idx) }
                    )
                    entities.forEach { existingTracksById[it.id] = it }
                }
            }
        }

        // 2. Build atomic offline units according to explicit downloads + download mode
        val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }
        val units = collections.map { col ->
            val colTracks = crossRefs[col.id].orEmpty()
                .mapNotNull { ref -> existingTracksById[ref.trackId] }
                .filter { it.isAvailableOnJellyfin }
                .map { OfflineTrackSize(it.id, it.estimatedSizeBytes.coerceAtLeast(1_000_000L)) }

            val isPinnedUnit = col.isExplicitlyDownloaded ||
                col.id in explicitIds ||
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

        val onDiskIds = existingTracksById.values
            .filter { !it.localFilePath.isNullOrBlank() && File(it.localFilePath!!).exists() }
            .map { it.id }
            .toSet()

        val plan = AtomicOfflinePlanner.computePlan(
            allCollections = units,
            currentlyOnDiskTrackIds = onDiskIds,
            autoDownloadUnpinned = downloadEverything,
            maxUnpinnedBytes = config.maxUnpinnedStorageGb.toLong() * 1_000_000_000L
        )

        for (col in collections) {
            val isAuto = col.id in plan.autoCachedCollectionIds
            if (col.isAutoCachedOffline != isAuto) {
                dao.setCollectionAutoCached(col.id, isAuto)
            }
        }

        // 3. Evict tracks belonging solely to evicted collections (and any cached lyrics sidecars)
        for (trackId in plan.tracksToDeleteFromDisk) {
            val entity = existingTracksById[trackId]
            entity?.localFilePath?.let { path ->
                runCatching {
                    val f = File(path)
                    if (f.canonicalFile.parentFile == canonicalOfflineRoot) {
                        f.delete()
                    }
                }
            }
            val safeBase = PanaApiClient.safeOfflineBaseName(trackId)
            runCatching { File(offlineDir, "$safeBase.lyrics.json").delete() }
            dao.clearTrackLocalFile(trackId)
        }

        // 4. Pre-warm cover art into Coil disk cache for offline collections
        val retainedCollectionIds = plan.explicitlyPinnedCollectionIds + plan.autoCachedCollectionIds
        val imageLoader = SingletonImageLoader.get(applicationContext)
        for (col in collections) {
            if (col.id !in retainedCollectionIds) continue
            val url = PanaApiClient.scrubUrlApiKey(col.coverUrl) ?: continue
            runCatching {
                val imgReq = ImageRequest.Builder(applicationContext)
                    .data(url)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .build()
                imageLoader.execute(imgReq)
            }
        }

        // 5. Download missing retained tracks atomically (.tmp -> .opus) + offline lyrics sidecars
        val missingTrackIds = plan.retainedTrackIds.filter { trackId ->
            val entity = existingTracksById[trackId]
            entity != null && (entity.localFilePath.isNullOrBlank() || !File(entity.localFilePath!!).exists())
        }
        val totalToDownload = missingTrackIds.size
        var completedCount = 0

        if (totalToDownload > 0) {
            runCatching { setForeground(createForegroundInfo(0, totalToDownload, "")) }
            setProgress(
                workDataOf(
                    KEY_COMPLETED to 0,
                    KEY_TOTAL to totalToDownload,
                    KEY_CURRENT_TITLE to ""
                )
            )
        }

        for (trackId in missingTrackIds) {
            if (isStopped) break
            val entity = existingTracksById[trackId] ?: continue

            setProgress(
                workDataOf(
                    KEY_COMPLETED to completedCount,
                    KEY_TOTAL to totalToDownload,
                    KEY_CURRENT_TITLE to entity.title
                )
            )
            runCatching { setForeground(createForegroundInfo(completedCount, totalToDownload, entity.title)) }

            val downloadUrl = api.buildAudioStreamUrl(
                session = session,
                itemId = entity.id,
                directPlayServerOpus = config.preferDirectPlayServerOpus,
                transcodeBitrateKbps = config.clientTranscodeBitrateKbps
            )

            val safeBase = PanaApiClient.safeOfflineBaseName(entity.id)
            val targetFile = File(offlineDir, "$safeBase.opus")
            val tempFile = File(offlineDir, "$safeBase.opus.tmp")

            if (targetFile.canonicalFile.parentFile != canonicalOfflineRoot ||
                tempFile.canonicalFile.parentFile != canonicalOfflineRoot
            ) {
                continue
            }

            val ok = downloadToFile(session, downloadUrl, tempFile)
            if (ok && tempFile.exists() && tempFile.length() > 0L) {
                if (targetFile.exists()) targetFile.delete()
                if (tempFile.renameTo(targetFile)) {
                    dao.updateTrackLocalFile(entity.id, targetFile.absolutePath, targetFile.length())
                    // Best-effort offline lyrics caching
                    val lyricsFile = File(offlineDir, "$safeBase.lyrics.json")
                    if (!lyricsFile.exists()) {
                        runCatching {
                            api.fetchTrackLyrics(session, entity.toDomain()).onSuccess { lyrics ->
                                lyricsFile.writeText(json.encodeToString(lyrics))
                            }
                        }
                    }
                }
            } else {
                tempFile.delete()
            }

            completedCount++
            setProgress(
                workDataOf(
                    KEY_COMPLETED to completedCount,
                    KEY_TOTAL to totalToDownload,
                    KEY_CURRENT_TITLE to entity.title
                )
            )
        }

        Result.success()
    }

    private fun createForegroundInfo(completed: Int, total: Int, currentTitle: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(R.string.notif_offline_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val title = applicationContext.getString(R.string.settings_syncing_progress, completed, total)
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pana_notification)
            .setContentTitle(title)
            .setContentText(currentTitle)
            .setProgress(total.coerceAtLeast(1), completed.coerceIn(0, total.coerceAtLeast(1)), total == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notif)
        }
    }

    private fun downloadToFile(session: JellyfinSession, url: String, destination: File): Boolean {
        if (!PanaApiClient.isSameOrigin(url, session.serverUrl)) return false
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", """MediaBrowser Token="${session.accessToken}"""")
                .header("X-Emby-Token", session.accessToken)
                .get()
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body ?: return false
                body.byteStream().use { input ->
                    destination.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                true
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val WORK_NAME = "pana_atomic_offline_sync"
        private const val PERIODIC_WORK_NAME = "pana_periodic_offline_sync"
        private const val CHANNEL_ID = "pana_offline_sync"
        private const val NOTIFICATION_ID = 4401

        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_CURRENT_TITLE = "current_title"

        fun enqueue(context: Context, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<PanaOfflineSyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun enqueuePeriodic(context: Context, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<PanaOfflineSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun observeWorkInfos(context: Context): Flow<List<WorkInfo>> =
            WorkManager.getInstance(context.applicationContext)
                .getWorkInfosForUniqueWorkFlow(WORK_NAME)
    }
}
