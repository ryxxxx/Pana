package app.pana.core.network

import app.pana.core.model.AcquisitionJob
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
internal data class AcquireTrackPayload(
    val title: String,
    val artist: String,
    val albumTitle: String? = null,
    val durationMs: Int? = null,
    val musicBrainzRecordingId: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val isrc: String? = null
)

@Serializable
internal data class AcquireAlbumPayload(
    val albumTitle: String,
    val artist: String,
    val musicBrainzReleaseGroupId: String? = null,
    val jellyfinAlbumId: String? = null,
    val specificMissingTracks: List<AcquireTrackPayload>? = null
)

@Serializable
internal data class PlaybackReportPayload(
    val ItemId: String,
    val PositionTicks: Long,
    val IsPaused: Boolean,
    val PlayMethod: String = "DirectPlay",
    val CanSeek: Boolean = true
)

@Serializable
internal data class PlaybackStoppedPayload(
    val ItemId: String,
    val PositionTicks: Long
)

@Serializable
internal data class CreatePlaylistPayload(
    val Name: String,
    val UserId: String,
    val MediaType: String = "Audio",
    val Ids: List<String> = emptyList(),
    val IsPublic: Boolean = false
)

@Serializable
internal data class UpdatePlaylistPayload(
    val Name: String,
    val IsPublic: Boolean
)

@Serializable
internal data class ImportPlaylistPayload(
    val url: String,
    val queueMissingViaSoulseek: Boolean,
    val customName: String? = null
)

data class ServerProbeResult(
    val normalizedUrl: String,
    val isValidJellyfin: Boolean,
    val serverName: String? = null,
    val jellyfinVersion: String? = null,
    val quickConnectEnabled: Boolean = false,
    val panaConnectDetected: Boolean = false,
    val panaConnectConfigured: Boolean? = null,
    val errorMessage: String? = null
) {
    val canProceed: Boolean
        get() = isValidJellyfin && panaConnectDetected && (panaConnectConfigured != false)
}

data class QuickConnectChallenge(
    val code: String,
    val secret: String
)

/**
 * Unified single-auth client speaking to Jellyfin 12.4 AND its thin `Pana Connect`
 * bridge plugin (`/PanaConnect/...`) using the user's single Jellyfin session token.
 */
class PanaApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val emptyPostBody = ByteArray(0).toRequestBody(null)

    private fun clientAuthHeader(deviceId: String): String =
        """MediaBrowser Client="Pana", Device="Android", DeviceId="$deviceId", Version="1.0.0""""

    /**
     * Live server probe for Step 1 of onboarding:
     * 1. Verifies valid Jellyfin server via `/System/Info/Public`
     * 2. Checks `/QuickConnect/Enabled`
     * 3. Verifies `Pana Connect` plugin is installed via `/PanaConnect/status`
     *    (200 OK checks `configured`; 401 Unauthorized confirms the authorized plugin route exists on 1.0.0.0)
     */
    suspend fun probeServer(rawUrl: String): ServerProbeResult = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(rawUrl)
        if (base == null) {
            return@withContext ServerProbeResult(
                normalizedUrl = rawUrl.trim(),
                isValidJellyfin = false,
                errorMessage = "Enter a valid http:// or https:// server URL"
            )
        }

        try {
            // 1. Verify Jellyfin public info
            val infoReq = Request.Builder()
                .url("$base/System/Info/Public")
                .header("Accept", "application/json")
                .get()
                .build()

            val (serverName, version) = httpClient.newCall(infoReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ServerProbeResult(
                        normalizedUrl = base,
                        isValidJellyfin = false,
                        errorMessage = "Server responded with HTTP ${resp.code} (not a Jellyfin server)"
                    )
                }
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                val name = root["ServerName"]?.jsonPrimitive?.content
                val ver = root["Version"]?.jsonPrimitive?.content
                if (name.isNullOrBlank() && ver.isNullOrBlank()) {
                    return@withContext ServerProbeResult(
                        normalizedUrl = base,
                        isValidJellyfin = false,
                        errorMessage = "Endpoint did not return valid Jellyfin server metadata"
                    )
                }
                (name ?: "Jellyfin") to (ver ?: "")
            }

            // 2. Check if Quick Connect is enabled
            val qcEnabled = runCatching {
                val qcReq = Request.Builder().url("$base/QuickConnect/Enabled").get().build()
                httpClient.newCall(qcReq).execute().use { resp ->
                    resp.isSuccessful && resp.body?.string()?.trim().equals("true", ignoreCase = true)
                }
            }.getOrDefault(false)

            // 3. Check Pana Connect plugin presence
            val panaReq = Request.Builder()
                .url("$base/PanaConnect/status")
                .header("Accept", "application/json")
                .get()
                .build()

            val (panaDetected, panaConfigured, panaError) = httpClient.newCall(panaReq).execute().use { resp ->
                when (resp.code) {
                    200 -> {
                        val root = runCatching {
                            json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                        }.getOrNull()
                        val configured = root?.get("configured")?.jsonPrimitive?.booleanOrNull ?: true
                        val err = if (!configured) "Pana Connect is installed, but not configured with a pana URL" else null
                        Triple(true, configured, err)
                    }
                    401 -> {
                        // On Pana Connect 1.0.0.0, /PanaConnect/status requires auth -> 401 proves the plugin route is mounted!
                        Triple(true, null, null)
                    }
                    404 -> Triple(false, false, "Jellyfin found, but Pana Connect plugin is not installed")
                    else -> Triple(false, false, "Unexpected Pana Connect response (HTTP ${resp.code})")
                }
            }

            ServerProbeResult(
                normalizedUrl = base,
                isValidJellyfin = true,
                serverName = serverName,
                jellyfinVersion = version,
                quickConnectEnabled = qcEnabled,
                panaConnectDetected = panaDetected,
                panaConnectConfigured = panaConfigured,
                errorMessage = panaError
            )
        } catch (ex: Exception) {
            ServerProbeResult(
                normalizedUrl = base,
                isValidJellyfin = false,
                errorMessage = ex.message ?: "Unable to reach server"
            )
        }
    }

    suspend fun initiateQuickConnect(
        serverUrl: String,
        deviceId: String
    ): Result<QuickConnectChallenge> = withContext(Dispatchers.IO) {
        runCatching {
            val base = serverUrl.trim().trimEnd('/')
            val req = Request.Builder()
                .url("$base/QuickConnect/Initiate")
                .header("Authorization", clientAuthHeader(deviceId))
                .header("Accept", "application/json")
                .post(emptyPostBody)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Quick Connect unavailable (HTTP ${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val code = root["Code"]?.jsonPrimitive?.content ?: error("Missing Quick Connect code")
                val secret = root["Secret"]?.jsonPrimitive?.content ?: error("Missing Quick Connect secret")
                QuickConnectChallenge(code = code, secret = secret)
            }
        }
    }

    suspend fun isQuickConnectApproved(
        serverUrl: String,
        secret: String,
        deviceId: String
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val base = serverUrl.trim().trimEnd('/')
            val req = Request.Builder()
                .url("$base/QuickConnect/Connect?secret=${enc(secret)}")
                .header("Authorization", clientAuthHeader(deviceId))
                .header("Accept", "application/json")
                .get()
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["Authenticated"]?.jsonPrimitive?.booleanOrNull == true
            }
        }.getOrDefault(false)
    }

    suspend fun authenticateWithQuickConnect(
        serverUrl: String,
        secret: String,
        deviceId: String,
        serverName: String
    ): Result<JellyfinSession> = withContext(Dispatchers.IO) {
        runCatching {
            val base = serverUrl.trim().trimEnd('/')
            val payload = json.encodeToString(mapOf("Secret" to secret))
            val req = Request.Builder()
                .url("$base/Users/AuthenticateWithQuickConnect")
                .header("Authorization", clientAuthHeader(deviceId))
                .header("Accept", "application/json")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            parseAuthResponse(req, base, serverName)
        }
    }

    suspend fun authenticateJellyfin(
        serverUrl: String,
        username: String,
        password: String,
        deviceId: String,
        serverName: String = "Jellyfin"
    ): Result<JellyfinSession> = withContext(Dispatchers.IO) {
        runCatching {
            val base = serverUrl.trim().trimEnd('/')
            val payload = json.encodeToString(mapOf("Username" to username, "Pw" to password))
            val req = Request.Builder()
                .url("$base/Users/AuthenticateByName")
                .header("Authorization", clientAuthHeader(deviceId))
                .header("X-Emby-Authorization", clientAuthHeader(deviceId))
                .header("Accept", "application/json")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            parseAuthResponse(req, base, serverName)
        }
    }

    private suspend fun parseAuthResponse(
        req: Request,
        base: String,
        serverName: String
    ): JellyfinSession {
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Authentication failed (HTTP ${resp.code})")
            val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val token = root["AccessToken"]?.jsonPrimitive?.content ?: error("Missing AccessToken")
            val userObj = root["User"]?.jsonObject ?: error("Missing User object")
            val userId = userObj["Id"]?.jsonPrimitive?.content ?: error("Missing User Id")
            val resolvedName = userObj["Name"]?.jsonPrimitive?.content ?: "User"

            val session = JellyfinSession(
                serverUrl = base,
                userId = userId,
                username = resolvedName,
                accessToken = token,
                serverName = serverName
            )

            // Verify authenticated Pana Connect + pana container health
            val bridgeOk = verifyPanaBackendHealthy(session)
            if (!bridgeOk) {
                error("Logged into Jellyfin, but Pana Connect -> pana health check failed")
            }
            session.copy(panaConnectAvailable = true)
        }
    }

    suspend fun verifyPanaBackendHealthy(session: JellyfinSession): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/health").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["service"]?.jsonPrimitive?.content.equals("pana", ignoreCase = true)
            }
        }.getOrDefault(false)
    }

    suspend fun checkPanaConnectAvailable(session: JellyfinSession): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/status").get().build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchLibraryCollections(session: JellyfinSession): Result<List<MusicCollection>> = withContext(Dispatchers.IO) {
        runCatching {
            val playlistsBase = "${session.serverUrl}/Users/${session.userId}/Items?IncludeItemTypes=Playlist&Recursive=true&Fields=ChildCount&SortBy=DateCreated&SortOrder=Descending"
            val albumsBase = "${session.serverUrl}/Users/${session.userId}/Items?IncludeItemTypes=MusicAlbum&Recursive=true&Fields=ProviderIds,ChildCount&SortBy=DateCreated&SortOrder=Descending"

            val playlists = fetchAllPagedCollections(session, playlistsBase, CollectionKind.PLAYLIST)
            val albums = fetchAllPagedCollections(session, albumsBase, CollectionKind.ALBUM)
            playlists + albums
        }
    }

    suspend fun fetchSingleCollection(
        session: JellyfinSession,
        itemId: String
    ): Result<MusicCollection> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Users/${session.userId}/Items/${enc(itemId)}?Fields=ProviderIds,ChildCount"
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Jellyfin item fetch failed (${resp.code})")
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val type = o.strOrNull("Type")
                val kind = if (type.equals("Playlist", ignoreCase = true)) CollectionKind.PLAYLIST else CollectionKind.ALBUM
                parseCollectionObject(session, o, kind)
            }
        }
    }

    suspend fun fetchRecentlyPlayedAlbums(session: JellyfinSession): Result<List<MusicCollection>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Users/${session.userId}/Items?IncludeItemTypes=MusicAlbum&Recursive=true&Fields=ProviderIds,ChildCount&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&Limit=20"
            fetchJellyfinCollectionList(session, url, CollectionKind.ALBUM)
        }
    }

    suspend fun fetchJellyfinCollectionTracks(
        session: JellyfinSession,
        collection: MusicCollection
    ): Result<List<Track>> = withContext(Dispatchers.IO) {
        runCatching {
            val isPlaylist = collection.kind == CollectionKind.PLAYLIST
            val url = if (isPlaylist) {
                "${session.serverUrl}/Playlists/${enc(collection.id)}/Items?UserId=${enc(session.userId)}&Fields=ProviderIds&Limit=250"
            } else {
                "${session.serverUrl}/Users/${session.userId}/Items?ParentId=${enc(collection.id)}&IncludeItemTypes=Audio&Fields=ProviderIds&SortBy=ParentIndexNumber,IndexNumber,SortName&Limit=250"
            }
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Jellyfin tracks fetch failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["Items"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val id = o.strOrNull("Id").orEmpty()
                    val title = o.strOrNull("Name").orEmpty()
                    val artist = o["Artists"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
                        ?: o.strOrNull("AlbumArtist")
                        ?: collection.artist.orEmpty()
                    val albumTitle = o.strOrNull("Album") ?: collection.title
                    val albumId = o.strOrNull("AlbumId") ?: collection.id
                    val disc = if (isPlaylist) 1 else (o.intOrNull("ParentIndexNumber") ?: 1)
                    // Playlists use sequential 1..N order; albums use their true disc track number
                    val trackNum = if (isPlaylist) (idx + 1) else (o.intOrNull("IndexNumber") ?: (idx + 1))
                    val ticks = o.longOrNull("RunTimeTicks") ?: 0L
                    val playlistItemId = o.strOrNull("PlaylistItemId")
                    val isFav = (o["UserData"] as? JsonObject)?.boolOrFalse("IsFavorite") ?: false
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
                        isAvailableOnJellyfin = true,
                        isFavorite = isFav,
                        playlistItemId = playlistItemId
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
            val isRemoteOnly = album.id.startsWith("ext_")
            val params = buildList {
                if (!isRemoteOnly) add("jellyfinAlbumId=${enc(album.id)}")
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
                val rawTracks = root["tracks"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val available = o.boolOrFalse("isAvailableOnJellyfin")
                    val jfId = o.strOrNull("jellyfinItemId")
                    val trackNum = o.intOrNull("trackNumber") ?: (idx + 1)
                    val discNum = o.intOrNull("discNumber") ?: 1
                    Track(
                        id = jfId ?: "${album.id}_missing_${discNum}_${trackNum}_$idx",
                        title = o.strOrNull("title").orEmpty(),
                        artist = o.strOrNull("artist") ?: album.artist.orEmpty(),
                        albumTitle = album.title,
                        albumId = album.id,
                        discNumber = discNum,
                        trackNumber = trackNum,
                        durationMs = o.longOrNull("durationMs") ?: 0L,
                        coverUrl = album.coverUrl ?: o.strOrNull("coverUrl") ?: root.strOrNull("coverUrl"),
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = available,
                        acquisitionState = parseAcquisitionState(o.intOrNull("acquisitionState")),
                        musicBrainzRecordingId = o.strOrNull("musicBrainzRecordingId")
                    )
                }

                // Guard against multi-disc MB releases (e.g. CD+Vinyl / CD+DVD) duplicating the same album tracks
                fun normTitle(s: String): String = s.lowercase().replace(Regex("[^a-z0-9]"), "")
                val byDisc = rawTracks.groupBy { it.discNumber }
                val disc1Titles = byDisc[1].orEmpty().map { normTitle(it.title) }.filter { it.isNotBlank() }.toSet()
                val collapsedDiscs = if (byDisc.size > 1 && disc1Titles.isNotEmpty()) {
                    byDisc.toSortedMap().flatMap { (discNum, discTracks) ->
                        if (discNum == 1) {
                            discTracks
                        } else {
                            val overlap = discTracks.count { normTitle(it.title) in disc1Titles }
                            if (discTracks.isNotEmpty() && overlap * 2 >= discTracks.size) emptyList() else discTracks
                        }
                    }
                } else {
                    rawTracks
                }

                // Also ensure no single Jellyfin track ID or identical (disc, track, title) is ever emitted twice
                val seenOwnedIds = mutableSetOf<String>()
                val seenNormalizedTitles = mutableSetOf<String>()
                val tracks = collapsedDiscs.filter { t ->
                    if (t.isAvailableOnJellyfin) {
                        val idOk = seenOwnedIds.add(t.id)
                        if (idOk) seenNormalizedTitles.add(normTitle(t.title))
                        idOk
                    } else {
                        // Drop a missing slot if an identical normalized title is already present as an owned track
                        normTitle(t.title) !in seenNormalizedTitles
                    }
                }

                album.copy(
                    totalTrackCount = tracks.size,
                    ownedTrackCount = tracks.count { it.isAvailableOnJellyfin },
                    coverUrl = album.coverUrl ?: root.strOrNull("coverUrl"),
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
                val allTracks = root["tracks"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val owned = o.boolOrFalse("isOwnedOnJellyfin")
                    val jfId = o.strOrNull("jellyfinItemId")
                    val extId = o.strOrNull("externalId") ?: "idx_$idx"
                    Track(
                        id = jfId ?: "ext_${extId}_$idx",
                        title = o.strOrNull("title").orEmpty(),
                        artist = o.strOrNull("artist").orEmpty(),
                        albumTitle = o.strOrNull("albumTitle").orEmpty(),
                        durationMs = o.longOrNull("durationMs") ?: 0L,
                        coverUrl = o.strOrNull("coverUrl"),
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = owned,
                        acquisitionState = parseAcquisitionState(o.intOrNull("acquisitionState"))
                    )
                }
                val albums = root["albums"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val jfAlbId = o.strOrNull("jellyfinAlbumId")
                    val extId = o.strOrNull("externalId") ?: "alb_$idx"
                    val artist = o.strOrNull("artist").orEmpty()
                    MusicCollection(
                        id = jfAlbId ?: "ext_alb_${extId}_$idx",
                        kind = CollectionKind.ALBUM,
                        title = o.strOrNull("title").orEmpty(),
                        subtitle = artist,
                        artist = artist,
                        releaseYear = o.intOrNull("releaseYear"),
                        coverUrl = o.strOrNull("coverUrl"),
                        musicBrainzReleaseGroupId = o.strOrNull("musicBrainzReleaseGroupId"),
                        totalTrackCount = o.intOrNull("totalTracks") ?: 0,
                        ownedTrackCount = o.intOrNull("ownedTracks") ?: 0
                    )
                }
                UniversalSearchResult(
                    query = query,
                    provider = root.strOrNull("provider") ?: "pana",
                    elapsedMs = root.longOrNull("elapsedMs") ?: 0L,
                    localTracks = allTracks.filter { it.isAvailableOnJellyfin },
                    remoteTracks = allTracks.filterNot { it.isAvailableOnJellyfin },
                    albums = albums
                )
            }
        }
    }

    suspend fun requestTrackAcquisition(session: JellyfinSession, track: Track): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = encodeTrackAcquisitionPayload(track)
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/track")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val detail = resp.body?.string().orEmpty().take(180)
                    error("Acquire track failed (${resp.code})${if (detail.isNotBlank()) ": $detail" else ""}")
                }
            }
        }
    }

    suspend fun requestAlbumAcquisition(session: JellyfinSession, album: MusicCollection): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = encodeAlbumAcquisitionPayload(album)
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/album")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val detail = resp.body?.string().orEmpty().take(180)
                    error("Acquire album failed (${resp.code})${if (detail.isNotBlank()) ": $detail" else ""}")
                }
            }
        }
    }

    internal fun encodeTrackAcquisitionPayload(track: Track): String =
        json.encodeToString(
            AcquireTrackPayload(
                title = track.title,
                artist = track.artist,
                albumTitle = track.albumTitle.ifBlank { null },
                durationMs = track.durationMs.takeIf { it > 0L }?.toInt(),
                musicBrainzRecordingId = track.musicBrainzRecordingId,
                musicBrainzReleaseGroupId = track.musicBrainzReleaseGroupId
            )
        )

    internal fun encodeAlbumAcquisitionPayload(album: MusicCollection): String {
        val missing = album.tracks
            .filter { !it.isAvailableOnJellyfin }
            .takeIf { it.isNotEmpty() && album.ownedTrackCount > 0 }
            ?.map { t ->
                AcquireTrackPayload(
                    title = t.title,
                    artist = t.artist.ifBlank { album.artist.orEmpty() },
                    albumTitle = album.title,
                    durationMs = t.durationMs.takeIf { it > 0L }?.toInt(),
                    musicBrainzRecordingId = t.musicBrainzRecordingId,
                    musicBrainzReleaseGroupId = album.musicBrainzReleaseGroupId
                )
            }
        return json.encodeToString(
            AcquireAlbumPayload(
                albumTitle = album.title,
                artist = album.artist.orEmpty(),
                musicBrainzReleaseGroupId = album.musicBrainzReleaseGroupId,
                jellyfinAlbumId = album.id.takeUnless { it.startsWith("ext_") },
                specificMissingTracks = missing
            )
        )
    }

    suspend fun fetchAcquisitionJobs(session: JellyfinSession): Result<List<AcquisitionJob>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/jobs").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Jobs fetch failed (${resp.code})")
                val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                arr.map { el ->
                    val o = el.jsonObject
                    AcquisitionJob(
                        jobId = o.strOrNull("jobId").orEmpty(),
                        displayTitle = o.strOrNull("displayTitle").orEmpty(),
                        displayArtist = o.strOrNull("displayArtist").orEmpty(),
                        state = parseAcquisitionState(o.intOrNull("state")),
                        progressPercent = o.intOrNull("progressPercent") ?: 0,
                        statusDetail = o.strOrNull("statusDetail"),
                        outputCodecSummary = o.strOrNull("outputCodecSummary")
                    )
                }
            }
        }
    }

    suspend fun reportPlaybackStart(
        session: JellyfinSession,
        itemId: String,
        positionMs: Long,
        isPaused: Boolean = false
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(PlaybackReportPayload(itemId, positionMs * 10_000L, isPaused))
            val req = authedRequest(session, "${session.serverUrl}/Sessions/Playing")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun reportPlaybackProgress(
        session: JellyfinSession,
        itemId: String,
        positionMs: Long,
        isPaused: Boolean
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(PlaybackReportPayload(itemId, positionMs * 10_000L, isPaused))
            val req = authedRequest(session, "${session.serverUrl}/Sessions/Playing/Progress")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun reportPlaybackStopped(
        session: JellyfinSession,
        itemId: String,
        positionMs: Long
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(PlaybackStoppedPayload(itemId, positionMs * 10_000L))
            val req = authedRequest(session, "${session.serverUrl}/Sessions/Playing/Stopped")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    // -------------------------------------------------------------------------
    // Jellyfin Favourites (Native UserData.IsFavorite) & Smart Favourites Tracks
    // -------------------------------------------------------------------------

    suspend fun setFavorite(
        session: JellyfinSession,
        itemId: String,
        favorite: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Users/${enc(session.userId)}/FavoriteItems/${enc(itemId)}"
            val builder = authedRequest(session, url)
            val req = if (favorite) builder.post("".toRequestBody(jsonMediaType)).build()
            else builder.delete().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Favorite update failed (${resp.code})")
            }
        }
    }

    suspend fun fetchFavoriteTracks(session: JellyfinSession): Result<List<Track>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=Audio&Filters=IsFavorite&Recursive=true&Fields=ProviderIds&SortBy=DateCreated&SortOrder=Descending&Limit=500"
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Fetch favorite tracks failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["Items"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val id = o.strOrNull("Id").orEmpty()
                    val title = o.strOrNull("Name").orEmpty()
                    val artist = o["Artists"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
                        ?: o.strOrNull("AlbumArtist").orEmpty()
                    val albumTitle = o.strOrNull("Album").orEmpty()
                    val albumId = o.strOrNull("AlbumId") ?: id
                    val ticks = o.longOrNull("RunTimeTicks") ?: 0L
                    Track(
                        id = id,
                        title = title,
                        artist = artist,
                        albumTitle = albumTitle,
                        albumId = albumId,
                        discNumber = 1,
                        trackNumber = idx + 1,
                        durationMs = ticks / 10_000L,
                        coverUrl = "${session.serverUrl}/Items/$albumId/Images/Primary?maxWidth=500&api_key=${session.accessToken}",
                        streamUrl = buildAudioStreamUrl(session, id),
                        isAvailableOnJellyfin = true,
                        isFavorite = true
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Jellyfin Playlist CRUD (Create, Edit Name/Public, Upload Cover, Items)
    // -------------------------------------------------------------------------

    suspend fun createPlaylist(
        session: JellyfinSession,
        name: String,
        trackIds: List<String> = emptyList(),
        isPublic: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(
                CreatePlaylistPayload(
                    Name = name.trim(),
                    UserId = session.userId,
                    MediaType = "Audio",
                    Ids = trackIds,
                    IsPublic = isPublic
                )
            )
            val req = authedRequest(session, "${session.serverUrl}/Playlists")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Create playlist failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root.strOrNull("Id") ?: error("Missing created playlist Id")
            }
        }
    }

    suspend fun fetchPlaylistIsPublic(session: JellyfinSession, playlistId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/Playlists/${enc(playlistId)}").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root.boolOrFalse("OpenAccess")
            }
        }.getOrDefault(false)
    }

    suspend fun updatePlaylist(
        session: JellyfinSession,
        playlistId: String,
        name: String,
        isPublic: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(UpdatePlaylistPayload(Name = name.trim(), IsPublic = isPublic))
            val req = authedRequest(session, "${session.serverUrl}/Playlists/${enc(playlistId)}")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Update playlist failed (${resp.code})")
            }
        }
    }

    suspend fun uploadPlaylistImage(
        session: JellyfinSession,
        playlistId: String,
        jpegBytes: ByteArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base64 = Base64.getEncoder().encodeToString(jpegBytes)
            val req = authedRequest(session, "${session.serverUrl}/Items/${enc(playlistId)}/Images/Primary")
                .post(base64.toRequestBody("image/jpeg".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Upload cover failed (${resp.code})")
            }
        }
    }

    suspend fun addTracksToPlaylist(
        session: JellyfinSession,
        playlistId: String,
        trackIds: List<String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (trackIds.isEmpty()) return@runCatching
            val idsParam = trackIds.joinToString(",")
            val url = "${session.serverUrl}/Playlists/${enc(playlistId)}/Items?Ids=${enc(idsParam)}&UserId=${enc(session.userId)}"
            val req = authedRequest(session, url)
                .post("".toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Add to playlist failed (${resp.code})")
            }
        }
    }

    suspend fun removeTrackFromPlaylist(
        session: JellyfinSession,
        playlistId: String,
        playlistItemId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Playlists/${enc(playlistId)}/Items?EntryIds=${enc(playlistItemId)}"
            val req = authedRequest(session, url)
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Remove from playlist failed (${resp.code})")
            }
        }
    }

    suspend fun importExternalPlaylist(
        session: JellyfinSession,
        url: String,
        queueMissing: Boolean,
        customName: String? = null
    ): Result<ImportedPlaylistPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(ImportPlaylistPayload(url, queueMissing, customName))
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/playlists/import")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Playlist import failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tracks = root["tracks"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val avail = o.boolOrFalse("isAvailableOnJellyfin")
                    val jfId = o.strOrNull("jellyfinItemId")
                    val pos = o.intOrNull("position") ?: (idx + 1)
                    Track(
                        id = jfId ?: "imp_${pos}_$idx",
                        title = o.strOrNull("title").orEmpty(),
                        artist = o.strOrNull("artist").orEmpty(),
                        albumTitle = o.strOrNull("albumTitle").orEmpty(),
                        trackNumber = pos,
                        durationMs = o.longOrNull("durationMs") ?: 0L,
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = avail,
                        acquisitionState = parseAcquisitionState(o.intOrNull("acquisitionState"))
                    )
                }
                ImportedPlaylistPreview(
                    sourcePlatform = root.strOrNull("sourcePlatform") ?: "external",
                    sourceUrl = url,
                    playlistName = root.strOrNull("playlistName") ?: "Imported Playlist",
                    coverUrl = root.strOrNull("coverUrl"),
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

    private fun fetchAllPagedCollections(
        session: JellyfinSession,
        baseUrl: String,
        kind: CollectionKind
    ): List<MusicCollection> {
        val pageSize = 500
        var startIndex = 0
        val all = mutableListOf<MusicCollection>()
        while (true) {
            val pageUrl = "$baseUrl&StartIndex=$startIndex&Limit=$pageSize"
            val req = authedRequest(session, pageUrl).get().build()
            val (items, totalCount) = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return all
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val total = root.intOrNull("TotalRecordCount") ?: 0
                val parsed = root["Items"]?.jsonArray.orEmpty().map { el ->
                    parseCollectionObject(session, el.jsonObject, kind)
                }
                parsed to total
            }
            all.addAll(items)
            startIndex += items.size
            if (items.isEmpty() || startIndex >= totalCount) break
        }
        return all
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
                parseCollectionObject(session, el.jsonObject, kind)
            }
        }
    }

    private fun parseCollectionObject(
        session: JellyfinSession,
        o: JsonObject,
        kind: CollectionKind
    ): MusicCollection {
        val id = o.strOrNull("Id").orEmpty()
        val title = o.strOrNull("Name").orEmpty()
        val artist = o.strOrNull("AlbumArtist")
            ?: o["Artists"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
        val count = o.intOrNull("ChildCount") ?: 0
        val year = o.intOrNull("ProductionYear")
        val mbRg = (o["ProviderIds"] as? JsonObject)?.strOrNull("MusicBrainzReleaseGroup")
        val isFav = (o["UserData"] as? JsonObject)?.boolOrFalse("IsFavorite") ?: false
        val isPub = o.boolOrFalse("OpenAccess")
        return MusicCollection(
            id = id,
            kind = kind,
            title = title,
            subtitle = artist ?: if (kind == CollectionKind.PLAYLIST) "$count tracks" else "",
            artist = artist,
            releaseYear = year,
            coverUrl = "${session.serverUrl}/Items/$id/Images/Primary?maxWidth=500&api_key=${session.accessToken}",
            musicBrainzReleaseGroupId = mbRg,
            totalTrackCount = count,
            ownedTrackCount = count,
            isFavorite = isFav,
            isPublic = isPub
        )
    }

    private fun normalizeServerUrl(raw: String): String? {
        var cleaned = raw.trim().trimEnd('/')
        if (cleaned.isBlank()) return null
        if (!cleaned.startsWith("http://", ignoreCase = true) && !cleaned.startsWith("https://", ignoreCase = true)) {
            cleaned = "https://$cleaned"
        }
        return runCatching {
            val uri = java.net.URI(cleaned)
            if (uri.host.isNullOrBlank()) null else cleaned
        }.getOrNull()
    }

    private fun authedRequest(session: JellyfinSession, url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", """MediaBrowser Token="${session.accessToken}"""")
            .header("X-Emby-Token", session.accessToken)
            .header("Accept", "application/json")

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.intOrNull(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.longOrNull

    private fun JsonObject.boolOrFalse(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.booleanOrNull == true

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
