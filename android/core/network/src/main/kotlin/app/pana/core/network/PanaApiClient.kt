package app.pana.core.network

import app.pana.core.model.AcquisitionState
import app.pana.core.model.CollectionKind
import app.pana.core.model.ImportedPlaylistPreview
import app.pana.core.model.JellyfinSession
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import app.pana.core.model.UniversalSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Unified single-auth client speaking to Jellyfin 12.4 AND its thin `Pana Connect`
 * bridge plugin (`/PanaConnect/...`) using the user's single Jellyfin session token.
 */
class PanaApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun authenticateJellyfin(
        serverUrl: String,
        username: String,
        password: String,
        deviceId: String
    ): Result<JellyfinSession> = withContext(Dispatchers.IO) {
        runCatching {
            val base = serverUrl.trim().trimEnd('/')
            val authHeader = """MediaBrowser Client="Pana", Device="Android", DeviceId="$deviceId", Version="1.0.0""""
            val payload = json.encodeToString(mapOf("Username" to username, "Pw" to password))
            val req = Request.Builder()
                .url("$base/Users/AuthenticateByName")
                .header("X-Emby-Authorization", authHeader)
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Jellyfin login failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val token = root["AccessToken"]?.jsonPrimitive?.content ?: error("Missing AccessToken")
                val userObj = root["User"]?.jsonObject ?: error("Missing User object")
                val userId = userObj["Id"]?.jsonPrimitive?.content ?: error("Missing User Id")
                val resolvedName = userObj["Name"]?.jsonPrimitive?.content ?: username

                val session = JellyfinSession(
                    serverUrl = base,
                    userId = userId,
                    username = resolvedName,
                    accessToken = token
                )
                val bridgeAvailable = checkPanaConnectAvailable(session)
                session.copy(panaConnectAvailable = bridgeAvailable)
            }
        }
    }

    suspend fun checkPanaConnectAvailable(session: JellyfinSession): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/status").get().build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchLibraryCollections(session: JellyfinSession): Result<List<MusicCollection>> = withContext(Dispatchers.IO) {
        runCatching {
            val albumsUrl = "${session.serverUrl}/Users/${session.userId}/Items?IncludeItemTypes=MusicAlbum&Recursive=true&Fields=ProviderIds,ChildCount&SortBy=DateCreated&SortOrder=Descending&Limit=100"
            val playlistsUrl = "${session.serverUrl}/Users/${session.userId}/Items?IncludeItemTypes=Playlist&Recursive=true&Fields=ChildCount&SortBy=DateCreated&SortOrder=Descending&Limit=100"

            val playlists = fetchJellyfinCollectionList(session, playlistsUrl, CollectionKind.PLAYLIST)
            val albums = fetchJellyfinCollectionList(session, albumsUrl, CollectionKind.ALBUM)
            playlists + albums
        }
    }

    /**
     * Fetches the owned tracks directly from Jellyfin 12.4 for any Album or Playlist.
     * Guarantees playback works even before/without Pana Connect enrichment.
     */
    suspend fun fetchJellyfinCollectionTracks(
        session: JellyfinSession,
        collection: MusicCollection
    ): Result<List<Track>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Users/${session.userId}/Items?ParentId=${enc(collection.id)}&IncludeItemTypes=Audio&Fields=ProviderIds&SortBy=ParentIndexNumber,IndexNumber,SortName&Limit=250"
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Jellyfin tracks fetch failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["Items"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val id = o["Id"]?.jsonPrimitive?.content.orEmpty()
                    val title = o["Name"]?.jsonPrimitive?.content.orEmpty()
                    val artist = o["Artists"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
                        ?: o["AlbumArtist"]?.jsonPrimitive?.content
                        ?: collection.artist.orEmpty()
                    val albumTitle = o["Album"]?.jsonPrimitive?.content ?: collection.title
                    val albumId = o["AlbumId"]?.jsonPrimitive?.content ?: collection.id
                    val disc = o["ParentIndexNumber"]?.jsonPrimitive?.intOrNull ?: 1
                    val trackNum = o["IndexNumber"]?.jsonPrimitive?.intOrNull ?: (idx + 1)
                    val ticks = o["RunTimeTicks"]?.jsonPrimitive?.longOrNull ?: 0L
                    Track(
                        id = id,
                        title = title,
                        artist = artist,
                        albumTitle = albumTitle,
                        albumId = albumId,
                        discNumber = disc,
                        trackNumber = trackNum,
                        durationMs = ticks / 10_000L,
                        coverUrl = "${session.serverUrl}/Items/$albumId/Images/Primary?maxWidth=500&api_key=${session.accessToken}",
                        streamUrl = buildAudioStreamUrl(session, id),
                        isAvailableOnJellyfin = true
                    )
                }
            }
        }
    }

    suspend fun fetchPartialAlbum(
        session: JellyfinSession,
        album: MusicCollection
    ): Result<MusicCollection> = withContext(Dispatchers.IO) {
        runCatching {
            val params = buildList {
                add("jellyfinAlbumId=${enc(album.id)}")
                if (!album.musicBrainzReleaseGroupId.isNullOrBlank()) {
                    add("mbReleaseGroupId=${enc(album.musicBrainzReleaseGroupId!!)}")
                }
                if (!album.artist.isNullOrBlank()) add("artist=${enc(album.artist!!)}")
                add("album=${enc(album.title)}")
            }.joinToString("&")

            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/albums/partial?$params").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Pana Connect partial album failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tracks = root["tracks"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    val available = o["isAvailableOnJellyfin"]?.jsonPrimitive?.content?.toBoolean() ?: false
                    val jfId = o["jellyfinItemId"]?.jsonPrimitive?.content
                    val trackNum = o["trackNumber"]?.jsonPrimitive?.intOrNull ?: 1
                    Track(
                        id = jfId ?: "${album.id}_missing_$trackNum",
                        title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                        artist = o["artist"]?.jsonPrimitive?.content ?: album.artist.orEmpty(),
                        albumTitle = album.title,
                        albumId = album.id,
                        discNumber = o["discNumber"]?.jsonPrimitive?.intOrNull ?: 1,
                        trackNumber = trackNum,
                        durationMs = o["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        coverUrl = album.coverUrl ?: root["coverUrl"]?.jsonPrimitive?.content,
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = available,
                        acquisitionState = parseAcquisitionState(o["acquisitionState"]?.jsonPrimitive?.intOrNull),
                        musicBrainzRecordingId = o["musicBrainzRecordingId"]?.jsonPrimitive?.content
                    )
                }

                album.copy(
                    totalTrackCount = root["totalTrackCount"]?.jsonPrimitive?.intOrNull ?: tracks.size,
                    ownedTrackCount = root["ownedTrackCount"]?.jsonPrimitive?.intOrNull ?: tracks.count { it.isAvailableOnJellyfin },
                    coverUrl = album.coverUrl ?: root["coverUrl"]?.jsonPrimitive?.content,
                    tracks = tracks
                )
            }
        }
    }

    suspend fun universalSearch(session: JellyfinSession, query: String): Result<UniversalSearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/search?q=${enc(query)}&limit=15").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Pana Connect search failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val allTracks = root["tracks"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    val owned = o["isOwnedOnJellyfin"]?.jsonPrimitive?.content?.toBoolean() ?: false
                    val jfId = o["jellyfinItemId"]?.jsonPrimitive?.content
                    Track(
                        id = jfId ?: "ext_${o["externalId"]?.jsonPrimitive?.content.orEmpty()}",
                        title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                        artist = o["artist"]?.jsonPrimitive?.content.orEmpty(),
                        albumTitle = o["albumTitle"]?.jsonPrimitive?.content.orEmpty(),
                        durationMs = o["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        coverUrl = o["coverUrl"]?.jsonPrimitive?.content,
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = owned,
                        acquisitionState = parseAcquisitionState(o["acquisitionState"]?.jsonPrimitive?.intOrNull)
                    )
                }
                UniversalSearchResult(
                    query = query,
                    provider = root["provider"]?.jsonPrimitive?.content ?: "pana",
                    elapsedMs = root["elapsedMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                    localTracks = allTracks.filter { it.isAvailableOnJellyfin },
                    remoteTracks = allTracks.filterNot { it.isAvailableOnJellyfin },
                    albums = emptyList()
                )
            }
        }
    }

    suspend fun requestTrackAcquisition(session: JellyfinSession, track: Track): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            @Serializable
            data class Body(
                val title: String,
                val artist: String,
                val albumTitle: String?,
                val durationMs: Int?
            )
            val payload = json.encodeToString(Body(track.title, track.artist, track.albumTitle, track.durationMs.toInt()))
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/track")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { if (!it.isSuccessful) error("Acquire track failed (${it.code})") }
        }
    }

    suspend fun requestAlbumAcquisition(session: JellyfinSession, album: MusicCollection): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            @Serializable
            data class Body(
                val albumTitle: String,
                val artist: String,
                val musicBrainzReleaseGroupId: String?,
                val jellyfinAlbumId: String?
            )
            val payload = json.encodeToString(
                Body(album.title, album.artist.orEmpty(), album.musicBrainzReleaseGroupId, album.id)
            )
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/album")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { if (!it.isSuccessful) error("Acquire album failed (${it.code})") }
        }
    }

    suspend fun importExternalPlaylist(
        session: JellyfinSession,
        url: String,
        queueMissing: Boolean,
        customName: String? = null
    ): Result<ImportedPlaylistPreview> = withContext(Dispatchers.IO) {
        runCatching {
            @Serializable
            data class Body(val url: String, val queueMissingViaSoulseek: Boolean, val customName: String?)
            val payload = json.encodeToString(Body(url, queueMissing, customName))
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/playlists/import")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Playlist import failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tracks = root["tracks"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    val avail = o["isAvailableOnJellyfin"]?.jsonPrimitive?.content?.toBoolean() ?: false
                    val jfId = o["jellyfinItemId"]?.jsonPrimitive?.content
                    val pos = o["position"]?.jsonPrimitive?.intOrNull ?: 1
                    Track(
                        id = jfId ?: "imp_$pos",
                        title = o["title"]?.jsonPrimitive?.content.orEmpty(),
                        artist = o["artist"]?.jsonPrimitive?.content.orEmpty(),
                        albumTitle = o["albumTitle"]?.jsonPrimitive?.content.orEmpty(),
                        trackNumber = pos,
                        durationMs = o["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = avail,
                        acquisitionState = parseAcquisitionState(o["acquisitionState"]?.jsonPrimitive?.intOrNull)
                    )
                }
                ImportedPlaylistPreview(
                    sourcePlatform = root["sourcePlatform"]?.jsonPrimitive?.content ?: "external",
                    sourceUrl = url,
                    playlistName = root["playlistName"]?.jsonPrimitive?.content ?: "Imported Playlist",
                    coverUrl = root["coverUrl"]?.jsonPrimitive?.content,
                    totalTracks = tracks.size,
                    matchedCount = tracks.count { it.isAvailableOnJellyfin },
                    missingCount = tracks.count { !it.isAvailableOnJellyfin },
                    tracks = tracks
                )
            }
        }
    }

    fun buildAudioStreamUrl(
        session: JellyfinSession,
        itemId: String,
        directPlayServerOpus: Boolean = true,
        transcodeBitrateKbps: Int = 160
    ): String {
        val base = "${session.serverUrl}/Audio/$itemId/universal?UserId=${session.userId}&api_key=${session.accessToken}"
        return if (directPlayServerOpus) {
            "$base&Container=opus,ogg,flac,mp3,aac,m4a&TranscodingContainer=ogg&TranscodingProtocol=http&AudioCodec=opus&MaxStreamingBitrate=${transcodeBitrateKbps * 1000}"
        } else {
            "$base&TranscodingContainer=ogg&TranscodingProtocol=http&AudioCodec=opus&AudioBitRate=${transcodeBitrateKbps * 1000}"
        }
    }

    private fun fetchJellyfinCollectionList(
        session: JellyfinSession,
        url: String,
        kind: CollectionKind
    ): List<MusicCollection> {
        val req = authedRequest(session, url).get().build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            root["Items"]?.jsonArray.orEmpty().map { el ->
                val o = el.jsonObject
                val id = o["Id"]?.jsonPrimitive?.content.orEmpty()
                val title = o["Name"]?.jsonPrimitive?.content.orEmpty()
                val artist = o["AlbumArtist"]?.jsonPrimitive?.content
                val count = o["ChildCount"]?.jsonPrimitive?.intOrNull ?: 0
                val year = o["ProductionYear"]?.jsonPrimitive?.intOrNull
                val mbRg = (o["ProviderIds"] as? JsonObject)?.get("MusicBrainzReleaseGroup")?.jsonPrimitive?.content
                MusicCollection(
                    id = id,
                    kind = kind,
                    title = title,
                    subtitle = artist ?: if (kind == CollectionKind.PLAYLIST) "$count tracks" else "",
                    artist = artist,
                    releaseYear = year,
                    coverUrl = "${session.serverUrl}/Items/$id/Images/Primary?maxWidth=500&api_key=${session.accessToken}",
                    musicBrainzReleaseGroupId = mbRg,
                    totalTrackCount = count,
                    ownedTrackCount = count
                )
            }
        }
    }

    private fun authedRequest(session: JellyfinSession, url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", """MediaBrowser Token="${session.accessToken}"""")
            .header("X-Emby-Token", session.accessToken)
            .header("Accept", "application/json")

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun parseAcquisitionState(raw: Int?): AcquisitionState = when (raw) {
        1 -> AcquisitionState.QUEUED
        2 -> AcquisitionState.SEARCHING_PEERS
        3 -> AcquisitionState.DOWNLOADING
        4 -> AcquisitionState.TRANSCODING
        5 -> AcquisitionState.IMPORTING
        6 -> AcquisitionState.COMPLETED
        7 -> AcquisitionState.FAILED
        else -> AcquisitionState.NOT_REQUESTED
    }
}
