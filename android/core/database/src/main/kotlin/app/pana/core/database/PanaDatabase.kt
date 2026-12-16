package app.pana.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import app.pana.core.model.AcquisitionState
import app.pana.core.model.CollectionKind
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val albumTitle: String,
    val albumId: String?,
    val discNumber: Int,
    val trackNumber: Int,
    val durationMs: Long,
    val coverUrl: String?,
    val streamUrl: String?,
    val estimatedSizeBytes: Long,
    val isAvailableOnJellyfin: Boolean,
    val isFavorite: Boolean = false,
    val acquisitionState: Int = 0,
    val localFilePath: String? = null
)

@Fts4(contentEntity = TrackEntity::class)
@Entity(tableName = "tracks_fts")
data class TrackFtsEntity(
    val title: String,
    val artist: String,
    val albumTitle: String
)

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val id: String,
    val kind: String, // "PLAYLIST" or "ALBUM"
    val title: String,
    val subtitle: String,
    val artist: String?,
    val releaseYear: Int?,
    val coverUrl: String?,
    val musicBrainzReleaseGroupId: String?,
    val totalTrackCount: Int,
    val ownedTrackCount: Int,
    val isPinned: Boolean,
    val isFavorite: Boolean = false,
    val isPublic: Boolean = false,
    val isExplicitlyDownloaded: Boolean,
    val isAutoCachedOffline: Boolean,
    val lastAccessedEpochMs: Long
)

@Entity(tableName = "collection_tracks", primaryKeys = ["collectionId", "trackId"])
data class CollectionTrackCrossRef(
    val collectionId: String,
    val trackId: String,
    val position: Int
)

@Dao
interface PanaDao {
    @Query(
        """
        SELECT tracks.* FROM tracks
        JOIN tracks_fts ON tracks.rowid = tracks_fts.rowid
        WHERE tracks_fts MATCH :ftsQuery
        LIMIT 30
        """
    )
    suspend fun searchLocalTracksFts(ftsQuery: String): List<TrackEntity>

    @Query("SELECT * FROM collections ORDER BY isPinned DESC, lastAccessedEpochMs DESC")
    fun observeCollections(): Flow<List<CollectionEntity>>

    @Query("SELECT * FROM collections ORDER BY isPinned DESC, lastAccessedEpochMs DESC")
    suspend fun getAllCollections(): List<CollectionEntity>

    @Query("SELECT * FROM collections WHERE id = :collectionId LIMIT 1")
    suspend fun getCollectionById(collectionId: String): CollectionEntity?

    @Query("SELECT * FROM tracks")
    suspend fun getAllTracks(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE localFilePath IS NOT NULL")
    suspend fun getDownloadedTracks(): List<TrackEntity>

    @Query("SELECT * FROM collection_tracks ORDER BY position ASC")
    suspend fun getAllCrossRefs(): List<CollectionTrackCrossRef>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN collection_tracks ct ON t.id = ct.trackId
        WHERE ct.collectionId = :collectionId
        ORDER BY ct.position ASC
        """
    )
    suspend fun getTracksForCollection(collectionId: String): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCollections(collections: List<CollectionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCrossRefs(refs: List<CollectionTrackCrossRef>)

    @Query("DELETE FROM collection_tracks WHERE collectionId = :collectionId")
    suspend fun clearCrossRefsForCollection(collectionId: String)

    @Query("DELETE FROM collections WHERE id = :collectionId")
    suspend fun deleteCollectionById(collectionId: String)

    @Query("DELETE FROM tracks WHERE id = :trackId")
    suspend fun deleteTrackById(trackId: String)

    @Query("DELETE FROM collection_tracks WHERE trackId = :trackId")
    suspend fun deleteCrossRefsForTrack(trackId: String)

    @Query("UPDATE tracks SET localFilePath = :localFilePath, estimatedSizeBytes = :sizeBytes WHERE id = :trackId")
    suspend fun updateTrackLocalFile(trackId: String, localFilePath: String, sizeBytes: Long)

    @Query("UPDATE tracks SET localFilePath = NULL WHERE id = :trackId")
    suspend fun clearTrackLocalFile(trackId: String)

    @Query("UPDATE collections SET isPinned = :pinned WHERE id = :collectionId")
    suspend fun setCollectionPinned(collectionId: String, pinned: Boolean)

    @Query("UPDATE collections SET isFavorite = :favorite WHERE id = :collectionId")
    suspend fun setCollectionFavorite(collectionId: String, favorite: Boolean)

    @Query("UPDATE tracks SET isFavorite = :favorite WHERE id = :trackId")
    suspend fun setTrackFavorite(trackId: String, favorite: Boolean)

    @Query("UPDATE collections SET title = :title, isPublic = :isPublic, coverUrl = COALESCE(:coverUrl, coverUrl) WHERE id = :collectionId")
    suspend fun updateCollectionMeta(collectionId: String, title: String, isPublic: Boolean, coverUrl: String? = null)

    @Query("UPDATE collections SET isExplicitlyDownloaded = :downloaded WHERE id = :collectionId")
    suspend fun setCollectionExplicitlyDownloaded(collectionId: String, downloaded: Boolean)

    @Query("UPDATE collections SET isAutoCachedOffline = :autoCached WHERE id = :collectionId")
    suspend fun setCollectionAutoCached(collectionId: String, autoCached: Boolean)

    @Query("UPDATE collections SET lastAccessedEpochMs = :epochMs WHERE id = :collectionId")
    suspend fun setCollectionLastAccessed(collectionId: String, epochMs: Long)

    @Query("DELETE FROM tracks")
    suspend fun clearTracks()

    @Query("DELETE FROM collections")
    suspend fun clearCollections()

    @Query("DELETE FROM collection_tracks")
    suspend fun clearCrossRefs()
}

private fun scrubLegacyApiKey(url: String?): String? {
    if (url.isNullOrBlank() || !url.contains("api_key=", ignoreCase = true)) return url
    return url
        .replace(Regex("([?&])api_key=[^&]*&?", RegexOption.IGNORE_CASE)) { m ->
            if (m.value.endsWith("&")) m.groupValues[1] else ""
        }
        .trimEnd('?', '&')
}

fun TrackEntity.toDomain(): Track = Track(
    id = id,
    title = title,
    artist = artist,
    albumTitle = albumTitle,
    albumId = albumId,
    discNumber = discNumber,
    trackNumber = trackNumber,
    durationMs = durationMs,
    coverUrl = scrubLegacyApiKey(coverUrl),
    streamUrl = scrubLegacyApiKey(streamUrl),
    localFilePath = localFilePath,
    estimatedSizeBytes = estimatedSizeBytes,
    isAvailableOnJellyfin = isAvailableOnJellyfin,
    isCachedOffline = !localFilePath.isNullOrBlank(),
    isFavorite = isFavorite,
    acquisitionState = AcquisitionState.entries.getOrElse(acquisitionState) { AcquisitionState.NOT_REQUESTED }
)

fun Track.toEntity(existingLocalPath: String? = null): TrackEntity = TrackEntity(
    id = id,
    title = title,
    artist = artist,
    albumTitle = albumTitle,
    albumId = albumId,
    discNumber = discNumber,
    trackNumber = trackNumber,
    durationMs = durationMs,
    coverUrl = scrubLegacyApiKey(coverUrl),
    streamUrl = scrubLegacyApiKey(streamUrl),
    estimatedSizeBytes = estimatedSizeBytes,
    isAvailableOnJellyfin = isAvailableOnJellyfin,
    isFavorite = isFavorite,
    acquisitionState = acquisitionState.ordinal,
    localFilePath = localFilePath ?: existingLocalPath
)

fun CollectionEntity.toDomain(tracks: List<Track> = emptyList()): MusicCollection = MusicCollection(
    id = id,
    kind = if (kind == CollectionKind.PLAYLIST.name) CollectionKind.PLAYLIST else CollectionKind.ALBUM,
    title = title,
    subtitle = subtitle,
    artist = artist,
    releaseYear = releaseYear,
    coverUrl = scrubLegacyApiKey(coverUrl),
    musicBrainzReleaseGroupId = musicBrainzReleaseGroupId,
    totalTrackCount = totalTrackCount,
    ownedTrackCount = ownedTrackCount,
    isPinned = isPinned,
    isFavorite = isFavorite,
    isPublic = isPublic,
    isExplicitlyDownloaded = isExplicitlyDownloaded,
    isAutoCachedOffline = isAutoCachedOffline,
    lastAccessedEpochMs = lastAccessedEpochMs,
    tracks = tracks
)

fun MusicCollection.toEntity(): CollectionEntity = CollectionEntity(
    id = id,
    kind = kind.name,
    title = title,
    subtitle = subtitle,
    artist = artist,
    releaseYear = releaseYear,
    coverUrl = scrubLegacyApiKey(coverUrl),
    musicBrainzReleaseGroupId = musicBrainzReleaseGroupId,
    totalTrackCount = totalTrackCount,
    ownedTrackCount = ownedTrackCount,
    isPinned = isPinned,
    isFavorite = isFavorite,
    isPublic = isPublic,
    isExplicitlyDownloaded = isExplicitlyDownloaded,
    isAutoCachedOffline = isAutoCachedOffline,
    lastAccessedEpochMs = lastAccessedEpochMs
)

@Database(
    entities = [
        TrackEntity::class,
        TrackFtsEntity::class,
        CollectionEntity::class,
        CollectionTrackCrossRef::class
    ],
    version = 3,
    exportSchema = false
)
abstract class PanaDatabase : RoomDatabase() {
    abstract fun panaDao(): PanaDao

    companion object {
        @Volatile
        private var instance: PanaDatabase? = null

        fun getInstance(context: Context): PanaDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PanaDatabase::class.java,
                    "pana.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
