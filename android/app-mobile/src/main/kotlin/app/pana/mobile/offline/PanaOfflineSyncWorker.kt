package app.pana.mobile.offline

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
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
import app.pana.core.network.PanaApiClient
import app.pana.core.offline.AtomicOfflinePlanner
import app.pana.core.offline.OfflineCollectionUnit
import app.pana.core.offline.OfflineTrackSize
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Background WorkManager sync worker that enforces [AtomicOfflinePlanner]:
 * 1. Ensures track metadata for synced playlists/albums is cached in Room.
 * 2. Computes the exact atomic whole-playlist / whole-album retention plan.
 * 3. Deletes evicted tracks from `{filesDir}/offline_audio/` (preserving shared tracks).
 * 4. Downloads missing retained tracks in Opus (default 160 kbps direct play) atomically.
 */
class PanaOfflineSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("pana_prefs", Context.MODE_PRIVATE)
        val sessionRaw = prefs.getString("jellyfin_session", null) ?: return@withContext Result.success()
        val session = runCatching { json.decodeFromString<JellyfinSession>(sessionRaw) }.getOrNull()
            ?: return@withContext Result.success()

        val config = prefs.getString("offline_config", null)?.let { raw ->
            runCatching { json.decodeFromString<OfflineAudioConfig>(raw) }.getOrNull()
        } ?: OfflineAudioConfig()

        val db = PanaDatabase.getInstance(applicationContext)
        val dao = db.panaDao()
        val api = PanaApiClient(http)

        val offlineDir = File(applicationContext.filesDir, "offline_audio").apply { mkdirs() }

        // 1. Ensure collections that are explicitly downloaded or eligible for auto-sync have their tracks hydrated
        val collections = dao.getAllCollections()
        val existingTracksById = dao.getAllTracks().associateBy { it.id }.toMutableMap()

        for (col in collections) {
            if (!col.isExplicitlyDownloaded && !config.autoDownloadUnpinned) continue
            val existingForCol = dao.getTracksForCollection(col.id)
            if (existingForCol.isEmpty() && col.ownedTrackCount > 0) {
                api.fetchJellyfinCollectionTracks(session, col.toDomain()).onSuccess { fetched ->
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

        // 2. Build atomic offline units from Room
        val crossRefs = dao.getAllCrossRefs().groupBy { it.collectionId }
        val units = collections.map { col ->
            val colTracks = crossRefs[col.id].orEmpty()
                .mapNotNull { ref -> existingTracksById[ref.trackId] }
                .filter { it.isAvailableOnJellyfin }
                .map { OfflineTrackSize(it.id, it.estimatedSizeBytes.coerceAtLeast(1_000_000L)) }

            OfflineCollectionUnit(
                id = col.id,
                kind = col.toDomain().kind,
                isExplicitlyDownloaded = col.isExplicitlyDownloaded,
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
            autoDownloadUnpinned = config.autoDownloadUnpinned,
            maxUnpinnedBytes = config.maxUnpinnedStorageGb.toLong() * 1_000_000_000L
        )

        // Persist auto-cached status per collection
        for (col in collections) {
            val isAuto = col.id in plan.autoCachedCollectionIds
            if (col.isAutoCachedOffline != isAuto) {
                dao.setCollectionAutoCached(col.id, isAuto)
            }
        }

        // 3. Evict tracks belonging solely to evicted collections
        for (trackId in plan.tracksToDeleteFromDisk) {
            val entity = existingTracksById[trackId]
            entity?.localFilePath?.let { path ->
                runCatching { File(path).delete() }
            }
            dao.clearTrackLocalFile(trackId)
        }

        // 4. Pre-warm album cover art into Coil disk cache for offline collections
        val retainedCollectionIds = collections
            .filter { it.isExplicitlyDownloaded || it.id in plan.autoCachedCollectionIds }
            .map { it.id }
            .toSet()

        val imageLoader = SingletonImageLoader.get(applicationContext)
        for (col in collections) {
            if (col.id !in retainedCollectionIds) continue
            val url = col.coverUrl ?: continue
            runCatching {
                val imgReq = ImageRequest.Builder(applicationContext)
                    .data(url)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .build()
                imageLoader.execute(imgReq)
            }
        }

        // 5. Download missing retained tracks atomically (.tmp -> .opus) with live progress updates
        val missingTrackIds = plan.retainedTrackIds.filter { trackId ->
            val entity = existingTracksById[trackId]
            entity != null && (entity.localFilePath.isNullOrBlank() || !File(entity.localFilePath!!).exists())
        }
        val totalToDownload = missingTrackIds.size
        var completedCount = 0

        if (totalToDownload > 0) {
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

            val downloadUrl = api.buildAudioStreamUrl(
                session = session,
                itemId = entity.id,
                directPlayServerOpus = config.preferDirectPlayServerOpus,
                transcodeBitrateKbps = config.clientTranscodeBitrateKbps
            )

            val targetFile = File(offlineDir, "${entity.id}.opus")
            val tempFile = File(offlineDir, "${entity.id}.opus.tmp")

            val ok = downloadToFile(session, downloadUrl, tempFile)
            if (ok && tempFile.exists() && tempFile.length() > 0L) {
                if (targetFile.exists()) targetFile.delete()
                if (tempFile.renameTo(targetFile)) {
                    dao.updateTrackLocalFile(entity.id, targetFile.absolutePath, targetFile.length())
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

    private fun downloadToFile(session: JellyfinSession, url: String, destination: File): Boolean {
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
