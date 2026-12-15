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
    val localFilePath: String?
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
    val coverUrl: String?,
    val musicBrainzReleaseGroupId: String?,
    val totalTrackCount: Int,
    val ownedTrackCount: Int,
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

    @Query("SELECT * FROM collections ORDER BY kind DESC, lastAccessedEpochMs DESC")
    fun observeCollections(): Flow<List<CollectionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCollections(collections: List<CollectionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCrossRefs(refs: List<CollectionTrackCrossRef>)

    @Query("UPDATE collections SET isExplicitlyDownloaded = :downloaded WHERE id = :collectionId")
    suspend fun setCollectionExplicitlyDownloaded(collectionId: String, downloaded: Boolean)

    @Query("UPDATE collections SET isAutoCachedOffline = :autoCached WHERE id = :collectionId")
    suspend fun setCollectionAutoCached(collectionId: String, autoCached: Boolean)
}

@Database(
    entities = [
        TrackEntity::class,
        TrackFtsEntity::class,
        CollectionEntity::class,
        CollectionTrackCrossRef::class
    ],
    version = 1,
    exportSchema = false
)
abstract class PanaDatabase : RoomDatabase() {
    abstract fun panaDao(): PanaDao

    companion object {
        fun create(context: Context): PanaDatabase =
            Room.databaseBuilder(context.applicationContext, PanaDatabase::class.java, "pana.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}
