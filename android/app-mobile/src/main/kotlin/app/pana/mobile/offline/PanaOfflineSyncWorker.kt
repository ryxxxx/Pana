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
import app.pana.core.database.TrackEntity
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * High-throughput WorkManager offline sync worker enforcing Pana's atomic whole-unit offline model:
 * - Parallelizes tracklist hydration (6x) and audio file streaming (4x concurrent HTTP/2 streams, 64 KB I/O buffers).
 * - Decouples cover-art and lyrics pre-warming so audio downloads begin immediately and are never blocked by LRCLIB.
 * - Throttles foreground notification / WorkProgress IPC to eliminate per-track Binder overhead.
 */
class PanaOfflineSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val json = Json { ignoreUnknownKeys = true }
    private val http = PanaApiClient.buildHardenedHttpClient(
        connectTimeoutSec = 12,
        readTimeoutSec = 60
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

        // 1. Hydrate Smart Favourites + eligible unhydrated collections in parallel (6x concurrency)
        val collections = dao.getAllCollections()
        val existingTracksById = ConcurrentHashMap<String, TrackEntity>(
            dao.getAllTracks().associateBy { it.id }
        )
        val existingRefsByCol = dao.getAllCrossRefs().groupBy { it.collectionId }

        val toHydrate = collections.filter { col ->
            val isExplicitOrFav = col.isExplicitlyDownloaded ||
                col.id in explicitIds ||
                col.isFavorite ||
                col.id == SMART_FAVOURITES_PLAYLIST_ID
            (isExplicitOrFav || downloadEverything) &&
                existingRefsByCol[col.id].isNullOrEmpty() &&
                col.ownedTrackCount > 0
        }

        if (toHydrate.isNotEmpty()) {
            val hydrateSem = Semaphore(HYDRATE_CONCURRENCY)
            val dbMutex = Mutex()
            coroutineScope {
                toHydrate.map { col ->
                    async {
                        if (isStopped) return@async
                        hydrateSem.withPermit {
                            val fetchResult = if (col.id == SMART_FAVOURITES_PLAYLIST_ID) {
                                api.fetchFavoriteTracks(session)
                            } else {
                                api.fetchJellyfinCollectionTracks(session, col.toDomain())
                            }
                            fetchResult.onSuccess { fetched ->
                                dbMutex.withLock {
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
                    }
                }.awaitAll()
            }
        }

        // 2. Build atomic offline units according to explicit downloads + download mode
        val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }
        val units = collections.map { col ->
            val colTracks = crossRefs[col.id].orEmpty()
                .mapNotNull { ref -> existingTracksById[ref.trackId] }
                .filter { it.isAvailableOnJellyfin }
                .map { entity ->
                    val actualSize = entity.localFilePath
                        ?.let { path -> File(path).takeIf { f -> f.exists() }?.length() }
                        ?.takeIf { it > 0L }
                        ?: entity.estimatedSizeBytes.coerceAtLeast(1_000_000L)
                    OfflineTrackSize(entity.id, actualSize)
                }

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
        // Guard: never wipe on-disk files if collections exist in Room but none were hydrated yet (e.g. offline start)
        val hasHydratedUnits = units.any { it.tracks.isNotEmpty() }
        if (hasHydratedUnits || !downloadEverything) {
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
                existingTracksById[trackId]?.let { existingTracksById[trackId] = it.copy(localFilePath = null) }
            }
        }

        // 4. Download missing retained audio tracks FIRST using 4x parallel HTTP streams & 64 KB buffers
        val pinnedTrackIds = units
            .filter { it.id in plan.explicitlyPinnedCollectionIds }
            .flatMap { it.tracks }
            .map { it.trackId }
            .toSet()

        val initialUnpinnedBytesOnDisk = existingTracksById.values
            .filter { it.id !in pinnedTrackIds && !it.localFilePath.isNullOrBlank() }
            .sumOf { File(it.localFilePath!!).takeIf { f -> f.exists() }?.length() ?: 0L }
        val liveUnpinnedBytes = AtomicLong(initialUnpinnedBytesOnDisk)

        val missingTrackIds = plan.retainedTrackIds.filter { trackId ->
            val entity = existingTracksById[trackId]
            entity != null && (entity.localFilePath.isNullOrBlank() || !File(entity.localFilePath!!).exists())
        }
        val totalToDownload = missingTrackIds.size
        val completedCount = AtomicInteger(0)
        val lastProgressReportMs = AtomicLong(0L)
        val newlyDownloadedEntities = ConcurrentHashMap.newKeySet<TrackEntity>()

        if (totalToDownload > 0) {
            pushProgress(0, totalToDownload, "")
            val downloadSem = Semaphore(AUDIO_DOWNLOAD_CONCURRENCY)
            val daoMutex = Mutex()

            coroutineScope {
                missingTrackIds.map { trackId ->
                    async {
                        if (isStopped) return@async
                        downloadSem.withPermit {
                            if (isStopped) return@withPermit
                            val entity = existingTracksById[trackId] ?: return@withPermit

                            // Re-check live storage cap between tracks so lowering the slider mid-sync
                            // stops further unpinned downloads gracefully without resetting or wiping progress.
                            val isPinnedTrack = trackId in pinnedTrackIds
                            if (!isPinnedTrack) {
                                val liveConfig = prefs.getString("offline_config", null)?.let { raw ->
                                    runCatching { json.decodeFromString<OfflineAudioConfig>(raw) }.getOrNull()
                                } ?: config
                                val liveCapBytes = liveConfig.maxUnpinnedStorageGb.toLong() * 1_000_000_000L
                                if (liveConfig.downloadMode != OfflineDownloadMode.EVERYTHING ||
                                    liveUnpinnedBytes.get() >= liveCapBytes
                                ) {
                                    val done = completedCount.incrementAndGet()
                                    maybePushThrottledProgress(
                                        completed = done,
                                        total = totalToDownload,
                                        currentTitle = entity.title,
                                        lastEpochRef = lastProgressReportMs,
                                        force = done >= totalToDownload
                                    )
                                    return@withPermit
                                }
                            }

                            maybePushThrottledProgress(
                                completed = completedCount.get(),
                                total = totalToDownload,
                                currentTitle = entity.title,
                                lastEpochRef = lastProgressReportMs
                            )

                            val downloadUrl = api.buildAudioStreamUrl(
                                session = session,
                                itemId = entity.id,
                                transcodeBitrateKbps = config.clientTranscodeBitrateKbps
                            )

                            val safeBase = PanaApiClient.safeOfflineBaseName(entity.id)
                            val targetFile = File(offlineDir, "$safeBase.opus")
                            val tempFile = File(offlineDir, "$safeBase.opus.tmp")

                            if (targetFile.canonicalFile.parentFile != canonicalOfflineRoot ||
                                tempFile.canonicalFile.parentFile != canonicalOfflineRoot
                            ) {
                                return@withPermit
                            }

                            val ok = downloadToFile(session, downloadUrl, tempFile)
                            if (ok && tempFile.exists() && tempFile.length() > 0L) {
                                if (targetFile.exists()) targetFile.delete()
                                if (tempFile.renameTo(targetFile)) {
                                    val fileLen = targetFile.length()
                                    if (!isPinnedTrack) {
                                        liveUnpinnedBytes.addAndGet(fileLen)
                                    }
                                    daoMutex.withLock {
                                        dao.updateTrackLocalFile(entity.id, targetFile.absolutePath, fileLen)
                                    }
                                    newlyDownloadedEntities.add(entity)
                                }
                            } else {
                                tempFile.delete()
                            }

                            val done = completedCount.incrementAndGet()
                            maybePushThrottledProgress(
                                completed = done,
                                total = totalToDownload,
                                currentTitle = entity.title,
                                lastEpochRef = lastProgressReportMs,
                                force = done >= totalToDownload
                            )
                        }
                    }
                }.awaitAll()
            }
        }

        // 5. Post-audio background enrichment: pre-warm cover art & offline lyrics in parallel without delaying audio
        if (!isStopped) {
            val retainedCollectionIds = plan.explicitlyPinnedCollectionIds + plan.autoCachedCollectionIds
            val imageLoader = SingletonImageLoader.get(applicationContext)
            val auxSem = Semaphore(AUX_PREWARM_CONCURRENCY)

            coroutineScope {
                val coverJobs = collections
                    .filter { it.id in retainedCollectionIds }
                    .mapNotNull { PanaApiClient.scrubUrlApiKey(it.coverUrl) }
                    .distinct()
                    .map { url ->
                        async {
                            if (isStopped) return@async
                            auxSem.withPermit {
                                runCatching {
                                    val imgReq = ImageRequest.Builder(applicationContext)
                                        .data(url)
                                        .memoryCachePolicy(CachePolicy.DISABLED)
                                        .diskCachePolicy(CachePolicy.ENABLED)
                                        .build()
                                    imageLoader.execute(imgReq)
                                }
                            }
                        }
                    }

                val lyricsJobs = newlyDownloadedEntities.map { entity ->
                    async {
                        if (isStopped) return@async
                        auxSem.withPermit {
                            val safeBase = PanaApiClient.safeOfflineBaseName(entity.id)
                            val lyricsFile = File(offlineDir, "$safeBase.lyrics.json")
                            if (!lyricsFile.exists()) {
                                runCatching {
                                    api.fetchTrackLyrics(session, entity.toDomain()).onSuccess { lyrics ->
                                        lyricsFile.writeText(json.encodeToString(lyrics))
                                    }
                                }
                            }
                        }
                    }
                }

                (coverJobs + lyricsJobs).awaitAll()
            }
        }

        Result.success()
    }

    private suspend fun maybePushThrottledProgress(
        completed: Int,
        total: Int,
        currentTitle: String,
        lastEpochRef: AtomicLong,
        force: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val prev = lastEpochRef.get()
        if (!force && now - prev < PROGRESS_THROTTLE_MS) return
        if (force || lastEpochRef.compareAndSet(prev, now)) {
            if (force) lastEpochRef.set(now)
            pushProgress(completed, total, currentTitle)
        }
    }

    private suspend fun pushProgress(completed: Int, total: Int, currentTitle: String) {
        runCatching { setForeground(createForegroundInfo(completed, total, currentTitle)) }
        runCatching {
            setProgress(
                workDataOf(
                    KEY_COMPLETED to completed,
                    KEY_TOTAL to total,
                    KEY_CURRENT_TITLE to currentTitle
                )
            )
        }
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
                    destination.outputStream().buffered(IO_BUFFER_BYTES).use { output ->
                        input.copyTo(output, bufferSize = IO_BUFFER_BYTES)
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

        private const val HYDRATE_CONCURRENCY = 6
        private const val AUDIO_DOWNLOAD_CONCURRENCY = 4
        private const val AUX_PREWARM_CONCURRENCY = 4
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_THROTTLE_MS = 300L

        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_CURRENT_TITLE = "current_title"

        fun enqueue(
            context: Context,
            wifiOnly: Boolean,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<PanaOfflineSyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                WORK_NAME,
                policy,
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
