package app.pana.core.network

import app.pana.core.model.AcquisitionJob
import app.pana.core.model.AcquisitionKind
import app.pana.core.model.AcquisitionState
import app.pana.core.model.AlbumEdition
import app.pana.core.model.ArtistProfile
import app.pana.core.model.CollectionKind
import app.pana.core.model.ImportedPlaylistPreview
import app.pana.core.model.JellyfinSession
import app.pana.core.model.LyricLine
import app.pana.core.model.MusicCollection
import app.pana.core.model.ServerAudioSettings
import app.pana.core.model.SlskdCandidateFile
import app.pana.core.model.SlskdCandidateResults
import app.pana.core.model.SlskdFolderCandidate
import app.pana.core.model.Track
import app.pana.core.model.TrackLyrics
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
import okhttp3.ConnectionSpec
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.TlsVersion
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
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
    val isrc: String? = null,
    val releaseYear: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null
)

@Serializable
internal data class AcquireAlbumPayload(
    val albumTitle: String,
    val artist: String,
    val musicBrainzReleaseGroupId: String? = null,
    val jellyfinAlbumId: String? = null,
    val specificMissingTracks: List<AcquireTrackPayload>? = null,
    val releaseYear: Int? = null
)

@Serializable
internal data class ManualCandidateFilePayload(
    val username: String,
    val filename: String,
    val sizeBytes: Long,
    val bitRate: Int? = null,
    val lengthSeconds: Int? = null,
    val score: Int,
    val hasFreeSlot: Boolean = false,
    val uploadSpeed: Long = 0L
)

@Serializable
internal data class AcquireManualCandidatePayload(
    val kind: Int,
    val title: String,
    val artist: String,
    val albumTitle: String? = null,
    val files: List<ManualCandidateFilePayload>,
    val musicBrainzReleaseGroupId: String? = null,
    val musicBrainzRecordingId: String? = null,
    val releaseYear: Int? = null,
    val isrc: String? = null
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
internal data class UploadPlaylistCoverPayload(
    val jpegBase64: String
)

@Serializable
internal data class ImportPlaylistPayload(
    val url: String? = null,
    val queueMissingViaSoulseek: Boolean,
    val customName: String? = null,
    val previewOnly: Boolean = false,
    val syncToJellyfin: Boolean = true,
    val rawM3uContent: String? = null
)

@Serializable
internal data class ServerAudioSettingsPayload(
    val targetCodec: String,
    val targetBitrateKbps: Int,
    val keepOriginalLossless: Boolean
)

data class ServerProbeResult(
    val normalizedUrl: String,
    val isValidJellyfin: Boolean,
    val serverName: String? = null,
    val jellyfinVersion: String? = null,
    val quickConnectEnabled: Boolean = false,
    val panaConnectDetected: Boolean = false,
    val panaConnectConfigured: Boolean? = null,
    val isCleartextBlocked: Boolean = false,
    val errorMessage: String? = null
) {
    /** Allows signing into Jellyfin even if Pana Connect is absent/offline (graceful Jellyfin-only mode). */
    val canProceed: Boolean
        get() = isValidJellyfin && !isCleartextBlocked

    val isJellyfinOnlyMode: Boolean
        get() = isValidJellyfin && (!panaConnectDetected || panaConnectConfigured == false)
}

data class QuickConnectChallenge(
    val code: String,
    val secret: String
)

/**
 * Unified single-auth client speaking to Jellyfin 12.4 AND its thin `Pana Connect`
 * bridge plugin (`/PanaConnect/...`) using header-only authentication (never embedding
 * `api_key` into URLs, Room rows, or MediaSession metadata) and enforcing strict HTTPS-only transport.
 */
class PanaApiClient(
    private val httpClient: OkHttpClient = buildHardenedHttpClient(
        connectTimeoutSec = 8,
        readTimeoutSec = 20
    )
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val emptyPostBody = ByteArray(0).toRequestBody(null)

    private fun clientAuthHeader(deviceId: String): String =
        """MediaBrowser Client="Pana", Device="Android", DeviceId="$deviceId", Version="1.0.0""""

    suspend fun probeServer(
        rawUrl: String
    ): ServerProbeResult = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(rawUrl)
        if (base == null) {
            return@withContext ServerProbeResult(
                normalizedUrl = rawUrl.trim(),
                isValidJellyfin = false,
                errorMessage = "Enter a valid https:// server URL"
            )
        }

        if (!isTransportAllowed(base)) {
            return@withContext ServerProbeResult(
                normalizedUrl = base,
                isValidJellyfin = false,
                isCleartextBlocked = true,
                errorMessage = "HTTPS is required (unencrypted http:// is not supported)"
            )
        }

        try {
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

            val qcEnabled = runCatching {
                val qcReq = Request.Builder().url("$base/QuickConnect/Enabled").get().build()
                httpClient.newCall(qcReq).execute().use { resp ->
                    resp.isSuccessful && resp.body?.string()?.trim().equals("true", ignoreCase = true)
                }
            }.getOrDefault(false)

            val panaReq = Request.Builder()
                .url("$base/PanaConnect/status")
                .header("Accept", "application/json")
                .get()
                .build()

            val (panaDetected, panaConfigured, panaError) = runCatching {
                httpClient.newCall(panaReq).execute().use { resp ->
                    when (resp.code) {
                        200 -> {
                            val root = runCatching {
                                json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                            }.getOrNull()
                            val configured = root?.get("configured")?.jsonPrimitive?.booleanOrNull ?: true
                            val err = if (!configured) "Pana Connect unconfigured (Jellyfin-only playback available)" else null
                            Triple(true, configured, err)
                        }
                        401 -> Triple(true, null, null)
                        404 -> Triple(false, false, "Pana Connect not installed (Jellyfin-only playback available)")
                        else -> Triple(false, false, "Pana Connect unavailable (HTTP ${resp.code})")
                    }
                }
            }.getOrDefault(Triple(false, false, null))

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
            val isAdmin = (userObj["Policy"] as? JsonObject)?.boolOrFalse("IsAdministrator") ?: false

            val session = JellyfinSession(
                serverUrl = base,
                userId = userId,
                username = resolvedName,
                accessToken = token,
                serverName = serverName,
                isAdmin = isAdmin
            )

            // Probe Pana Connect health without locking out standard Jellyfin playback if offline
            val bridgeOk = verifyPanaBackendHealthy(session)
            session.copy(panaConnectAvailable = bridgeOk)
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

    suspend fun checkPanaConnectAvailable(session: JellyfinSession): Boolean =
        verifyPanaBackendHealthy(session)

    suspend fun fetchLibraryCollections(session: JellyfinSession): Result<List<MusicCollection>> = withContext(Dispatchers.IO) {
        runCatching {
            val playlistsBase = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=Playlist&Recursive=true&Fields=ChildCount&EnableImages=true&EnableImageTypes=Primary&SortBy=DateCreated&SortOrder=Descending"
            val albumsBase = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=MusicAlbum&Recursive=true&Fields=ProviderIds,ChildCount&EnableImages=true&EnableImageTypes=Primary&SortBy=DateCreated&SortOrder=Descending"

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
            val url = "${session.serverUrl}/Users/${enc(session.userId)}/Items/${enc(itemId)}?Fields=ProviderIds,ChildCount&EnableImages=true&EnableImageTypes=Primary"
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
            val url = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=MusicAlbum&Recursive=true&Fields=ProviderIds,ChildCount&Filters=IsPlayed&SortBy=DatePlayed&SortOrder=Descending&Limit=20"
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
                "${session.serverUrl}/Users/${enc(session.userId)}/Items?ParentId=${enc(collection.id)}&IncludeItemTypes=Audio&Fields=ProviderIds&SortBy=ParentIndexNumber,IndexNumber,SortName&Limit=250"
            }
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Jellyfin tracks fetch failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["Items"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    parseJellyfinAudioTrack(session, el.jsonObject, idx, isPlaylist, collection)
                }
            }
        }
    }

    suspend fun fetchInstantMix(
        session: JellyfinSession,
        itemId: String,
        limit: Int = 40
    ): Result<List<Track>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${session.serverUrl}/Items/${enc(itemId)}/InstantMix?UserId=${enc(session.userId)}&Fields=ProviderIds&Limit=${limit.coerceIn(5, 100)}"
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Radio mix unavailable (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["Items"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    parseJellyfinAudioTrack(session, el.jsonObject, idx, isPlaylist = true, fallbackCollection = null)
                }
            }
        }
    }

    suspend fun fetchArtistProfile(
        session: JellyfinSession,
        artistName: String
    ): Result<ArtistProfile> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = artistName.trim()
            val url = "${session.serverUrl}/Artists/${enc(clean)}?UserId=${enc(session.userId)}"
            val req = authedRequest(session, url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Artist lookup failed (${resp.code})")
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val id = o.strOrNull("Id")
                val overview = o.strOrNull("Overview")
                val genres = o["Genres"]?.jsonArray?.mapNotNull { it.jsonPrimitive.content.takeIf { g -> g.isNotBlank() } }.orEmpty()
                val primaryTag = (o["ImageTags"] as? JsonObject)?.strOrNull("Primary")
                val imgUrl = if (!id.isNullOrBlank() && !primaryTag.isNullOrBlank()) {
                    buildImageUrl(session, id, primaryTag)
                } else null
                ArtistProfile(
                    id = id,
                    name = o.strOrNull("Name") ?: clean,
                    overview = overview,
                    imageUrl = imgUrl,
                    genres = genres
                )
            }
        }
    }

    suspend fun fetchTrackLyrics(
        session: JellyfinSession,
        track: Track
    ): Result<TrackLyrics> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Try native Jellyfin 12.x /Audio/{itemId}/Lyrics endpoint first
            if (track.isAvailableOnJellyfin && !track.id.startsWith("ext_") && !track.id.startsWith("imp_")) {
                val jfReq = authedRequest(session, "${session.serverUrl}/Audio/${enc(track.id)}/Lyrics").get().build()
                val jfLyrics = runCatching {
                    httpClient.newCall(jfReq).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                        val rawList = root["Lyrics"]?.jsonArray ?: return@use null
                        if (rawList.isEmpty()) return@use null
                        val lines = rawList.mapNotNull { el ->
                            val o = el.jsonObject
                            val text = (o["Text"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: return@mapNotNull null
                            val startTicks = o.longOrNull("Start")
                            LyricLine(startMs = startTicks?.let { it / 10_000L }, text = text)
                        }
                        if (lines.isEmpty()) null
                        else TrackLyrics(
                            source = "jellyfin",
                            isSynced = lines.any { it.startMs != null },
                            lines = lines
                        )
                    }
                }.getOrNull()
                if (jfLyrics != null) return@runCatching jfLyrics
            }

            // 2. Fallback to Pana Connect LRCLIB endpoint
            if (!session.panaConnectAvailable) error("No lyrics available")
            val params = buildList {
                add("title=${enc(track.title)}")
                add("artist=${enc(track.artist)}")
                if (track.albumTitle.isNotBlank()) add("album=${enc(track.albumTitle)}")
                if (track.durationMs > 0L) add("durationMs=${track.durationMs}")
            }.joinToString("&")

            val panaReq = authedRequest(session, "${session.serverUrl}/PanaConnect/lyrics?$params").get().build()
            httpClient.newCall(panaReq).execute().use { resp ->
                if (!resp.isSuccessful) error("No lyrics found")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val isSynced = root.boolOrFalse("isSynced")
                val lines = root["lines"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    LyricLine(
                        startMs = o.longOrNull("startMs"),
                        text = (o["text"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
                    )
                }
                if (lines.isEmpty()) error("No lyrics found")
                TrackLyrics(
                    source = root.strOrNull("source") ?: "lrclib",
                    isSynced = isSynced,
                    lines = lines
                )
            }
        }
    }

    suspend fun fetchPartialAlbum(
        session: JellyfinSession,
        album: MusicCollection,
        preferredReleaseId: String? = null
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
                if (!preferredReleaseId.isNullOrBlank()) add("preferredReleaseId=${enc(preferredReleaseId)}")
            }.joinToString("&")

            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/albums/partial?$params").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Pana Connect partial album failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val resolvedYear = root.intOrNull("releaseYear") ?: album.releaseYear
                val resolvedRgId = root.strOrNull("musicBrainzReleaseGroupId") ?: album.musicBrainzReleaseGroupId
                val resolvedRelId = root.strOrNull("musicBrainzReleaseId") ?: preferredReleaseId ?: album.musicBrainzReleaseId
                val rawTracks = root["tracks"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val available = o.boolOrFalse("isAvailableOnJellyfin")
                    val jfId = o.strOrNull("jellyfinItemId")
                    val trackNum = o.intOrNull("trackNumber") ?: (idx + 1)
                    val discNum = o.intOrNull("discNumber") ?: 1
                    val trkArtist = o.strOrNull("artist") ?: album.artist.orEmpty()
                    Track(
                        id = jfId ?: "${album.id}_missing_${discNum}_${trackNum}_$idx",
                        title = o.strOrNull("title").orEmpty(),
                        artist = trkArtist,
                        artists = splitArtistsList(trkArtist),
                        albumTitle = album.title,
                        albumId = album.id,
                        discNumber = discNum,
                        trackNumber = trackNum,
                        durationMs = o.longOrNull("durationMs") ?: 0L,
                        releaseYear = resolvedYear,
                        isrc = o.strOrNull("isrc"),
                        coverUrl = scrubUrlApiKey(album.coverUrl) ?: upgradeExternalHttpsUrl(o.strOrNull("coverUrl") ?: root.strOrNull("coverUrl")),
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = available,
                        acquisitionState = parseAcquisitionState(o.intOrNull("acquisitionState")),
                        musicBrainzRecordingId = o.strOrNull("musicBrainzRecordingId"),
                        musicBrainzReleaseGroupId = resolvedRgId
                    )
                }

                // Collapse duplicate combo discs only when no explicit edition override was requested
                fun normTitle(s: String): String = s.lowercase().replace(Regex("[^a-z0-9]"), "")
                val collapsedDiscs = if (preferredReleaseId.isNullOrBlank()) {
                    val byDisc = rawTracks.groupBy { it.discNumber }
                    val disc1Titles = byDisc[1].orEmpty().map { normTitle(it.title) }.filter { it.isNotBlank() }.toSet()
                    if (byDisc.size > 1 && disc1Titles.isNotEmpty()) {
                        byDisc.toSortedMap().flatMap { (discNum, discTracks) ->
                            if (discNum == 1) {
                                discTracks
                            } else {
                                val overlap = discTracks.count { normTitle(it.title) in disc1Titles }
                                if (discTracks.isNotEmpty() && overlap * 2 >= discTracks.size) emptyList() else discTracks
                            }
                        }
                    } else rawTracks
                } else rawTracks

                val seenOwnedIds = mutableSetOf<String>()
                val seenNormalizedTitles = mutableSetOf<String>()
                val dedupedTracks = collapsedDiscs.filter { t ->
                    if (t.isAvailableOnJellyfin) {
                        val idOk = seenOwnedIds.add(t.id)
                        if (idOk) seenNormalizedTitles.add(normTitle(t.title))
                        idOk
                    } else {
                        !preferredReleaseId.isNullOrBlank() || normTitle(t.title) !in seenNormalizedTitles
                    }
                }

                // Direct Jellyfin reconciliation so newly scanned single-song acquisitions (even under featured-artist AlbumIds) show up immediately
                val reconciledTracks = if (dedupedTracks.any { !it.isAvailableOnJellyfin } && album.title.isNotBlank()) {
                    val targetNormAlbum = normTitle(album.title)
                    val directOwnedByTitle = runCatching {
                        val searchUrl = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=Audio&Recursive=true&SearchTerm=${enc(album.title)}&Fields=ProviderIds&Limit=100"
                        val searchReq = authedRequest(session, searchUrl).get().build()
                        httpClient.newCall(searchReq).execute().use { sResp ->
                            if (!sResp.isSuccessful) emptyMap()
                            else {
                                val sRoot = json.parseToJsonElement(sResp.body?.string().orEmpty()).jsonObject
                                sRoot["Items"]?.jsonArray.orEmpty()
                                    .mapIndexed { idx, el ->
                                        parseJellyfinAudioTrack(session, el.jsonObject, idx, isPlaylist = false, fallbackCollection = album)
                                    }
                                    .filter { jfTrack ->
                                        normTitle(jfTrack.albumTitle) == targetNormAlbum && jfTrack.id !in seenOwnedIds
                                    }
                                    .associateBy { normTitle(it.title) }
                            }
                        }
                    }.getOrDefault(emptyMap())

                    if (directOwnedByTitle.isEmpty()) {
                        dedupedTracks
                    } else {
                        dedupedTracks.map { slot ->
                            if (slot.isAvailableOnJellyfin) slot
                            else {
                                val matched = directOwnedByTitle[normTitle(slot.title)]
                                if (matched != null) {
                                    matched.copy(
                                        discNumber = slot.discNumber,
                                        trackNumber = slot.trackNumber,
                                        albumId = matched.albumId ?: album.id,
                                        coverUrl = slot.coverUrl ?: matched.coverUrl,
                                        acquisitionState = AcquisitionState.COMPLETED
                                    )
                                } else slot
                            }
                        }
                    }
                } else {
                    dedupedTracks
                }

                album.copy(
                    releaseYear = resolvedYear,
                    musicBrainzReleaseGroupId = resolvedRgId,
                    musicBrainzReleaseId = resolvedRelId,
                    totalTrackCount = reconciledTracks.size,
                    ownedTrackCount = reconciledTracks.count { it.isAvailableOnJellyfin },
                    coverUrl = scrubUrlApiKey(album.coverUrl) ?: upgradeExternalHttpsUrl(root.strOrNull("coverUrl")),
                    tracks = reconciledTracks
                )
            }
        }
    }

    suspend fun fetchAlbumEditions(
        session: JellyfinSession,
        album: MusicCollection
    ): Result<List<AlbumEdition>> = withContext(Dispatchers.IO) {
        runCatching {
            val params = buildList {
                if (!album.musicBrainzReleaseGroupId.isNullOrBlank()) {
                    add("mbReleaseGroupId=${enc(album.musicBrainzReleaseGroupId!!)}")
                }
                if (!album.artist.isNullOrBlank()) add("artist=${enc(album.artist!!)}")
                add("album=${enc(album.title)}")
            }.joinToString("&")
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/albums/editions?$params").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Failed to fetch editions (${resp.code})")
                val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                arr.map { el ->
                    val o = el.jsonObject
                    AlbumEdition(
                        releaseId = o.strOrNull("releaseId").orEmpty(),
                        releaseGroupId = o.strOrNull("releaseGroupId").orEmpty(),
                        title = o.strOrNull("title").orEmpty(),
                        disambiguation = o.strOrNull("disambiguation"),
                        country = o.strOrNull("country"),
                        releaseYear = o.intOrNull("releaseYear"),
                        formatSummary = o.strOrNull("formatSummary") ?: "Digital / CD",
                        trackCount = o.intOrNull("trackCount") ?: 0,
                        isOfficial = o.boolOrFalse("isOfficial")
                    )
                }
            }
        }
    }

    suspend fun searchSoulseekCandidates(
        session: JellyfinSession,
        query: String,
        durationMs: Int? = null,
        expectedTracks: Int? = null
    ): Result<SlskdCandidateResults> = withContext(Dispatchers.IO) {
        runCatching {
            val params = buildList {
                add("q=${enc(query)}")
                if (durationMs != null && durationMs > 0) add("durationMs=$durationMs")
                if (expectedTracks != null && expectedTracks > 0) add("expectedTracks=$expectedTracks")
            }.joinToString("&")
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/candidates?$params").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Soulseek peer search failed (${resp.code})")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tracks = root["trackCandidates"]?.jsonArray.orEmpty().map { parseCandidateFile(it.jsonObject) }
                val folders = root["albumFolders"]?.jsonArray.orEmpty().map { el ->
                    val o = el.jsonObject
                    SlskdFolderCandidate(
                        username = o.strOrNull("username").orEmpty(),
                        directory = o.strOrNull("directory").orEmpty(),
                        fileCount = o.intOrNull("fileCount") ?: 0,
                        formatSummary = o.strOrNull("formatSummary") ?: "AUDIO",
                        folderScore = o.intOrNull("folderScore") ?: 0,
                        hasFreeSlot = o.boolOrFalse("hasFreeSlot"),
                        files = o["files"]?.jsonArray.orEmpty().map { parseCandidateFile(it.jsonObject) }
                    )
                }
                SlskdCandidateResults(
                    query = root.strOrNull("query") ?: query,
                    trackCandidates = tracks,
                    albumFolders = folders
                )
            }
        }
    }

    private fun parseCandidateFile(o: JsonObject): SlskdCandidateFile = SlskdCandidateFile(
        username = o.strOrNull("username").orEmpty(),
        filename = o.strOrNull("filename").orEmpty(),
        sizeBytes = o.longOrNull("sizeBytes") ?: 0L,
        bitRate = o.intOrNull("bitRate"),
        lengthSeconds = o.intOrNull("lengthSeconds"),
        score = o.intOrNull("score") ?: 0,
        hasFreeSlot = o.boolOrFalse("hasFreeSlot"),
        uploadSpeed = o.longOrNull("uploadSpeed") ?: 0L
    )

    suspend fun requestManualCandidateAcquisition(
        session: JellyfinSession,
        kind: AcquisitionKind,
        title: String,
        artist: String,
        albumTitle: String?,
        files: List<SlskdCandidateFile>,
        mbReleaseGroupId: String? = null,
        mbRecordingId: String? = null,
        releaseYear: Int? = null
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(
                AcquireManualCandidatePayload(
                    kind = kind.ordinal,
                    title = title,
                    artist = artist,
                    albumTitle = albumTitle,
                    files = files.map {
                        ManualCandidateFilePayload(
                            username = it.username,
                            filename = it.filename,
                            sizeBytes = it.sizeBytes,
                            bitRate = it.bitRate,
                            lengthSeconds = it.lengthSeconds,
                            score = it.score,
                            hasFreeSlot = it.hasFreeSlot,
                            uploadSpeed = it.uploadSpeed
                        )
                    },
                    musicBrainzReleaseGroupId = mbReleaseGroupId,
                    musicBrainzRecordingId = mbRecordingId,
                    releaseYear = releaseYear
                )
            )
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/candidate")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Manual acquisition failed (${resp.code})")
                val body = resp.body?.string().orEmpty()
                runCatching { json.parseToJsonElement(body).jsonObject.strOrNull("jobId") }.getOrNull()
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
                    val artist = o.strOrNull("artist").orEmpty()
                    Track(
                        id = jfId ?: "ext_${extId}_$idx",
                        title = o.strOrNull("title").orEmpty(),
                        artist = artist,
                        artists = splitArtistsList(artist),
                        albumTitle = o.strOrNull("albumTitle").orEmpty(),
                        durationMs = o.longOrNull("durationMs") ?: 0L,
                        isrc = o.strOrNull("isrc"),
                        coverUrl = upgradeExternalHttpsUrl(o.strOrNull("coverUrl")),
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
                        coverUrl = upgradeExternalHttpsUrl(o.strOrNull("coverUrl")),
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

    suspend fun requestTrackAcquisition(session: JellyfinSession, track: Track): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = encodeTrackAcquisitionPayload(track)
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/track")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = body.take(160)
                    error("Acquire track failed (${resp.code})${if (detail.isNotBlank()) ": $detail" else ""}")
                }
                runCatching { json.parseToJsonElement(body).jsonObject.strOrNull("jobId") }.getOrNull()
            }
        }
    }

    suspend fun requestAlbumAcquisition(session: JellyfinSession, album: MusicCollection): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = encodeAlbumAcquisitionPayload(album)
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/album")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = body.take(160)
                    error("Acquire album failed (${resp.code})${if (detail.isNotBlank()) ": $detail" else ""}")
                }
                runCatching { json.parseToJsonElement(body).jsonObject.strOrNull("jobId") }.getOrNull()
            }
        }
    }

    suspend fun retryAcquisitionJob(session: JellyfinSession, jobId: String): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/jobs/${enc(jobId)}/retry")
                .post("".toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Retry failed (${resp.code})")
                val body = resp.body?.string().orEmpty()
                runCatching { json.parseToJsonElement(body).jsonObject.strOrNull("jobId") }.getOrNull() ?: jobId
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
                musicBrainzReleaseGroupId = track.musicBrainzReleaseGroupId,
                isrc = track.isrc,
                releaseYear = track.releaseYear,
                trackNumber = track.trackNumber.takeIf { it > 0 },
                discNumber = track.discNumber.takeIf { it > 0 }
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
                    musicBrainzReleaseGroupId = album.musicBrainzReleaseGroupId,
                    isrc = t.isrc,
                    releaseYear = album.releaseYear,
                    trackNumber = t.trackNumber.takeIf { it > 0 },
                    discNumber = t.discNumber.takeIf { it > 0 }
                )
            }
        return json.encodeToString(
            AcquireAlbumPayload(
                albumTitle = album.title,
                artist = album.artist.orEmpty(),
                musicBrainzReleaseGroupId = album.musicBrainzReleaseGroupId,
                jellyfinAlbumId = album.id.takeUnless { it.startsWith("ext_") },
                specificMissingTracks = missing,
                releaseYear = album.releaseYear
            )
        )
    }

    suspend fun fetchServerAudioSettings(session: JellyfinSession): Result<ServerAudioSettings> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/settings/audio").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Audio settings fetch failed (${resp.code})")
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                ServerAudioSettings(
                    targetCodec = o.strOrNull("targetCodec") ?: "opus",
                    targetBitrateKbps = o.intOrNull("targetBitrateKbps") ?: 160,
                    keepOriginalLossless = o.boolOrFalse("keepOriginalLossless")
                )
            }
        }
    }

    suspend fun updateServerAudioSettings(
        session: JellyfinSession,
        settings: ServerAudioSettings
    ): Result<ServerAudioSettings> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(
                ServerAudioSettingsPayload(
                    targetCodec = settings.targetCodec,
                    targetBitrateKbps = settings.targetBitrateKbps,
                    keepOriginalLossless = settings.keepOriginalLossless
                )
            )
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/settings/audio")
                .put(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Audio settings update failed (${resp.code})")
                val o = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                ServerAudioSettings(
                    targetCodec = o.strOrNull("targetCodec") ?: settings.targetCodec,
                    targetBitrateKbps = o.intOrNull("targetBitrateKbps") ?: settings.targetBitrateKbps,
                    keepOriginalLossless = o.boolOrFalse("keepOriginalLossless")
                )
            }
        }
    }

    suspend fun fetchIsAdmin(session: JellyfinSession): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/Users/${enc(session.userId)}").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use session.isAdmin
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                (root["Policy"] as? JsonObject)?.boolOrFalse("IsAdministrator") ?: false
            }
        }.getOrDefault(session.isAdmin)
    }

    suspend fun cancelOrDeleteJob(session: JellyfinSession, jobId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/jobs/${enc(jobId)}")
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 404) error("Cancel job failed (${resp.code})")
            }
        }
    }

    suspend fun clearFinishedJobs(session: JellyfinSession): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/jobs/finished")
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Clear finished jobs failed (${resp.code})")
            }
        }
    }

    suspend fun resetAlbumTracklistCache(session: JellyfinSession, album: MusicCollection): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val params = buildList {
                if (!album.musicBrainzReleaseGroupId.isNullOrBlank()) {
                    add("mbReleaseGroupId=${enc(album.musicBrainzReleaseGroupId!!)}")
                }
                if (!album.artist.isNullOrBlank()) add("artist=${enc(album.artist!!)}")
                add("album=${enc(album.title)}")
            }.joinToString("&")
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/albums/cache?$params")
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Cache reset failed (${resp.code})")
            }
        }
    }

    suspend fun deleteJellyfinItem(session: JellyfinSession, itemId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/Items/${enc(itemId)}")
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 204) error("Delete from server failed (${resp.code})")
            }
        }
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
                        kind = parseAcquisitionKind(o.intOrNull("kind")),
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
                    parseJellyfinAudioTrack(session, el.jsonObject, idx, isPlaylist = true, fallbackCollection = null)
                        .copy(isFavorite = true)
                }
            }
        }
    }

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

    /**
     * Replaces a playlist's Primary image at index 0 (clearing any auto-generated 2x2 collage first)
     * and returns the fresh cache-busted cover URL.
     * For non-admin accounts when Pana Connect is active, delegates through `/PanaConnect/playlists/{id}/cover`
     * so regular users can update covers on their own playlists without requiring full Jellyfin elevation.
     */
    suspend fun uploadPlaylistImage(
        session: JellyfinSession,
        playlistId: String,
        jpegBytes: ByteArray
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base64String = Base64.getEncoder().encodeToString(jpegBytes)
            var resolvedTag: String? = null

            val usePanaConnectFirst = !session.isAdmin && session.panaConnectAvailable
            if (usePanaConnectFirst) {
                resolvedTag = uploadPlaylistImageViaPanaConnect(session, playlistId, base64String)
            } else {
                val primaryImageEndpoint = "${session.serverUrl}/Items/${enc(playlistId)}/Images/Primary"
                runCatching {
                    val delReq = authedRequest(session, primaryImageEndpoint).delete().build()
                    httpClient.newCall(delReq).execute().close()
                }

                val postReq = authedRequest(session, primaryImageEndpoint)
                    .post(base64String.toByteArray(Charsets.US_ASCII).toRequestBody("image/jpeg".toMediaType()))
                    .build()

                val directCode = httpClient.newCall(postReq).execute().use { it.code }
                if (directCode !in 200..299) {
                    if (directCode == 403 && session.panaConnectAvailable) {
                        resolvedTag = uploadPlaylistImageViaPanaConnect(session, playlistId, base64String)
                    } else if (directCode == 403) {
                        error("Jellyfin requires Pana Connect or an administrator account to change playlist covers (HTTP 403)")
                    } else {
                        error("Upload cover failed (HTTP $directCode)")
                    }
                }
            }

            val freshTag = resolvedTag ?: runCatching {
                val itemUrl = "${session.serverUrl}/Users/${enc(session.userId)}/Items/${enc(playlistId)}?EnableImages=true&EnableImageTypes=Primary"
                val getReq = authedRequest(session, itemUrl).get().build()
                httpClient.newCall(getReq).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else {
                        val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                        (obj["ImageTags"] as? JsonObject)?.strOrNull("Primary")
                    }
                }
            }.getOrNull()

            buildImageUrl(
                session = session,
                itemId = playlistId,
                primaryTag = freshTag,
                cacheBustMillis = System.currentTimeMillis()
            )
        }
    }

    private fun uploadPlaylistImageViaPanaConnect(
        session: JellyfinSession,
        playlistId: String,
        base64String: String
    ): String? {
        val payload = json.encodeToString(UploadPlaylistCoverPayload(jpegBase64 = base64String))
        val req = authedRequest(session, "${session.serverUrl}/PanaConnect/playlists/${enc(playlistId)}/cover")
            .post(payload.toRequestBody(jsonMediaType))
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (resp.code == 403) {
                    error("You can only change covers on playlists you own")
                }
                if (resp.code == 404) {
                    error("Update Pana.Server to enable non-admin playlist cover uploads")
                }
                val detail = runCatching { json.parseToJsonElement(body).jsonObject.strOrNull("error") }.getOrNull()
                error(detail ?: "Upload cover failed (HTTP ${resp.code})")
            }
            runCatching { json.parseToJsonElement(body).jsonObject.strOrNull("primaryImageTag") }.getOrNull()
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
        url: String?,
        queueMissing: Boolean,
        customName: String? = null,
        previewOnly: Boolean = false,
        syncToJellyfin: Boolean = true,
        rawM3uContent: String? = null
    ): Result<ImportedPlaylistPreview> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(
                ImportPlaylistPayload(
                    url = url?.takeIf { it.isNotBlank() },
                    queueMissingViaSoulseek = queueMissing,
                    customName = customName,
                    previewOnly = previewOnly,
                    syncToJellyfin = syncToJellyfin,
                    rawM3uContent = rawM3uContent?.takeIf { it.isNotBlank() }
                )
            )
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/playlists/import")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val detail = resp.body?.string().orEmpty().take(160)
                    error("Playlist import failed (${resp.code})${if (detail.isNotBlank()) ": $detail" else ""}")
                }
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val tracks = root["tracks"]?.jsonArray.orEmpty().mapIndexed { idx, el ->
                    val o = el.jsonObject
                    val avail = o.boolOrFalse("isAvailableOnJellyfin")
                    val jfId = o.strOrNull("jellyfinItemId")
                    val pos = o.intOrNull("position") ?: (idx + 1)
                    val trkArtist = o.strOrNull("artist").orEmpty()
                    Track(
                        id = jfId ?: "imp_${pos}_$idx",
                        title = o.strOrNull("title").orEmpty(),
                        artist = trkArtist,
                        artists = splitArtistsList(trkArtist),
                        albumTitle = o.strOrNull("albumTitle").orEmpty(),
                        trackNumber = pos,
                        durationMs = o.longOrNull("durationMs") ?: 0L,
                        isrc = o.strOrNull("isrc"),
                        streamUrl = jfId?.let { buildAudioStreamUrl(session, it) },
                        isAvailableOnJellyfin = avail,
                        acquisitionState = parseAcquisitionState(o.intOrNull("acquisitionState"))
                    )
                }
                ImportedPlaylistPreview(
                    sourcePlatform = root.strOrNull("sourcePlatform") ?: "external",
                    sourceUrl = root.strOrNull("sourceUrl") ?: url.orEmpty(),
                    playlistName = root.strOrNull("playlistName") ?: "Imported Playlist",
                    coverUrl = upgradeExternalHttpsUrl(root.strOrNull("coverUrl")),
                    totalTracks = tracks.size,
                    matchedCount = tracks.count { it.isAvailableOnJellyfin },
                    missingCount = tracks.count { !it.isAvailableOnJellyfin },
                    tracks = tracks,
                    jellyfinPlaylistId = root.strOrNull("jellyfinPlaylistId")
                )
            }
        }
    }

    /**
     * Header-authenticated audio stream URL — NEVER embeds `api_key` in the query string!
     * - When [transcodeBitrateKbps] <= 0 ("Original"), direct-plays untouched source audio via `/stream?static=true`.
     * - When [transcodeBitrateKbps] > 0 (128..320), caps/transcodes to Opus with an isolated `PlaySessionId`
     *   so track-skip stop reports never kill the newly opened stream.
     */
    fun buildAudioStreamUrl(
        session: JellyfinSession,
        itemId: String,
        transcodeBitrateKbps: Int = 0
    ): String {
        if (transcodeBitrateKbps <= 0) {
            return "${session.serverUrl}/Audio/${enc(itemId)}/stream?static=true"
        }
        val bps = transcodeBitrateKbps * 1000
        val playSessionId = "pana_${itemId.filter { it.isLetterOrDigit() }.take(16)}_${System.nanoTime()}"
        val base = "${session.serverUrl}/Audio/${enc(itemId)}/universal?UserId=${enc(session.userId)}"
        return "$base&DeviceId=pana-android&PlaySessionId=${enc(playSessionId)}&Container=opus,ogg,flac,mp3,aac,m4a&TranscodingContainer=ogg&TranscodingProtocol=http&AudioCodec=opus&AudioBitRate=$bps&MaxStreamingBitrate=$bps"
    }

    /**
     * Token-free cover image URL safe for Room persistence, Coil disk cache, and MediaSession IPC.
     */
    fun buildImageUrl(
        session: JellyfinSession,
        itemId: String,
        primaryTag: String? = null,
        cacheBustMillis: Long? = null
    ): String {
        val tagPart = if (!primaryTag.isNullOrBlank()) "&tag=${enc(primaryTag)}" else ""
        val bustPart = if (cacheBustMillis != null) "&t=$cacheBustMillis" else ""
        return "${session.serverUrl}/Items/${enc(itemId)}/Images/Primary?maxWidth=500$tagPart$bustPart"
    }

    private fun parseJellyfinAudioTrack(
        session: JellyfinSession,
        o: JsonObject,
        idx: Int,
        isPlaylist: Boolean,
        fallbackCollection: MusicCollection?
    ): Track {
        val id = o.strOrNull("Id").orEmpty()
        val title = o.strOrNull("Name").orEmpty()
        val artistList = o["Artists"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.content.takeIf { a -> a.isNotBlank() } }
            .orEmpty()
        val artistDisplay = when {
            artistList.isNotEmpty() -> artistList.joinToString(", ")
            else -> o.strOrNull("AlbumArtist") ?: fallbackCollection?.artist.orEmpty()
        }
        val albumTitle = o.strOrNull("Album") ?: fallbackCollection?.title.orEmpty()
        val albumId = o.strOrNull("AlbumId") ?: fallbackCollection?.id ?: id
        val disc = if (isPlaylist) 1 else (o.intOrNull("ParentIndexNumber") ?: 1)
        val trackNum = if (isPlaylist) (idx + 1) else (o.intOrNull("IndexNumber") ?: (idx + 1))
        val ticks = o.longOrNull("RunTimeTicks") ?: 0L
        val year = o.intOrNull("ProductionYear") ?: fallbackCollection?.releaseYear
        val playlistItemId = o.strOrNull("PlaylistItemId")
        val isFav = (o["UserData"] as? JsonObject)?.boolOrFalse("IsFavorite") ?: false
        val albumTag = o.strOrNull("AlbumPrimaryImageTag") ?: (o["ImageTags"] as? JsonObject)?.strOrNull("Primary")

        return Track(
            id = id,
            title = title,
            artist = artistDisplay,
            artists = if (artistList.isNotEmpty()) artistList else splitArtistsList(artistDisplay),
            albumTitle = albumTitle,
            albumId = albumId,
            discNumber = disc,
            trackNumber = trackNum,
            durationMs = ticks / 10_000L,
            releaseYear = year,
            coverUrl = buildImageUrl(session, albumId, albumTag),
            streamUrl = buildAudioStreamUrl(session, id),
            isAvailableOnJellyfin = true,
            isFavorite = isFav,
            playlistItemId = playlistItemId
        )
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
        val artistList = o["Artists"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.content.takeIf { a -> a.isNotBlank() } }
            .orEmpty()
        val artist = o.strOrNull("AlbumArtist")
            ?: artistList.takeIf { it.isNotEmpty() }?.joinToString(", ")
        val count = o.intOrNull("ChildCount") ?: 0
        val year = o.intOrNull("ProductionYear")
        val mbRg = (o["ProviderIds"] as? JsonObject)?.strOrNull("MusicBrainzReleaseGroup")
        val isFav = (o["UserData"] as? JsonObject)?.boolOrFalse("IsFavorite") ?: false
        val isPub = o.boolOrFalse("OpenAccess")
        val primaryTag = (o["ImageTags"] as? JsonObject)?.strOrNull("Primary")
        return MusicCollection(
            id = id,
            kind = kind,
            title = title,
            subtitle = artist ?: if (kind == CollectionKind.PLAYLIST) "$count tracks" else "",
            artist = artist,
            releaseYear = year,
            coverUrl = buildImageUrl(session, id, primaryTag),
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
            val uri = URI(cleaned)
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

    private fun parseAcquisitionKind(raw: Int?): AcquisitionKind = when (raw) {
        1 -> AcquisitionKind.FULL_ALBUM
        2 -> AcquisitionKind.MISSING_ALBUM_TRACKS
        3 -> AcquisitionKind.PLAYLIST_MISSING_TRACKS
        else -> AcquisitionKind.SINGLE_TRACK
    }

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

    companion object {
        private val SafeFileIdRegex = Regex("^[A-Za-z0-9_-]{1,80}$")

        fun splitArtistsList(raw: String): List<String> =
            raw.split(", ", " & ", " feat. ", " ft. ")
                .map { it.trim() }
                .filter { it.isNotBlank() }

        /**
         * Strips any legacy `api_key=...` query parameter from persisted Room URLs.
         */
        fun scrubUrlApiKey(url: String?): String? {
            if (url.isNullOrBlank()) return url
            if (!url.contains("api_key=", ignoreCase = true)) return url
            return url
                .replace(Regex("([?&])api_key=[^&]*&?", RegexOption.IGNORE_CASE)) { m ->
                    if (m.value.endsWith("&")) m.groupValues[1] else ""
                }
                .trimEnd('?', '&')
        }

        /**
         * Verifies exact scheme + host + effective port origin match before forwarding Jellyfin auth headers.
         */
        fun isSameOrigin(targetUrl: String?, configuredServerUrl: String?): Boolean {
            if (targetUrl.isNullOrBlank() || configuredServerUrl.isNullOrBlank()) return false
            return runCatching {
                val target = URI(targetUrl)
                val server = URI(configuredServerUrl)
                val tScheme = target.scheme?.lowercase() ?: return false
                val sScheme = server.scheme?.lowercase() ?: return false
                if (tScheme != sScheme) return false

                val tHost = target.host?.lowercase() ?: return false
                val sHost = server.host?.lowercase() ?: return false
                if (tHost != sHost) return false

                val tPort = if (target.port != -1) target.port else defaultPort(tScheme)
                val sPort = if (server.port != -1) server.port else defaultPort(sScheme)
                tPort == sPort
            }.getOrDefault(false)
        }

        private fun defaultPort(scheme: String): Int = when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }

        /**
         * Sanitizes server-supplied track IDs into traversal-proof local filenames.
         */
        fun safeOfflineBaseName(rawId: String): String {
            val trimmed = rawId.trim()
            if (SafeFileIdRegex.matches(trimmed)) return trimmed
            val digest = MessageDigest.getInstance("SHA-256").digest(trimmed.toByteArray(Charsets.UTF_8))
            return "id_" + digest.take(16).joinToString("") { "%02x".format(it) }
        }

        /**
         * Builds an OkHttpClient hardened with:
         * - TLS 1.3 and TLS 1.2 only (no cleartext spec, no TLS 1.0/1.1 downgrades)
         * - Cross-protocol HTTPS -> HTTP redirects disabled
         * - Application & Network-hop transport interceptors strictly enforcing `https://` on every request and redirect.
         */
        fun buildHardenedHttpClient(
            connectTimeoutSec: Long = 8,
            readTimeoutSec: Long = 20,
            extraInterceptor: Interceptor? = null
        ): OkHttpClient {
            val strictModernTls = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
                .build()
            val transportGate = Interceptor { chain ->
                val req = chain.request()
                enforceTransportAllowed(req.url.toString())
                chain.proceed(req)
            }
            return OkHttpClient.Builder()
                .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
                .connectionSpecs(listOf(strictModernTls))
                .followSslRedirects(false)
                .addInterceptor(transportGate)
                .apply {
                    if (extraInterceptor != null) {
                        addInterceptor(extraInterceptor)
                    }
                }
                .addNetworkInterceptor(transportGate)
                .build()
        }

        /**
         * Throws [IOException] before any socket write if [url] is not `https://`.
         */
        @Throws(IOException::class)
        fun enforceTransportAllowed(url: String) {
            if (!isTransportAllowed(url)) {
                throw IOException("Blocked non-HTTPS request (https:// required)")
            }
        }

        /**
         * Evaluates whether a network [url] is permitted under Pana's strict HTTPS-only transport policy.
         */
        fun isTransportAllowed(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            return runCatching {
                val uri = URI(url.trim())
                val scheme = uri.scheme?.lowercase() ?: return false
                val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
                scheme == "https" && host.isNotBlank()
            }.getOrDefault(false)
        }

        /**
         * Automatically upgrades any external `http://` artwork/metadata URLs (e.g. Cover Art Archive) to `https://`.
         */
        fun upgradeExternalHttpsUrl(url: String?): String? {
            if (url.isNullOrBlank()) return url
            val trimmed = url.trim()
            if (trimmed.startsWith("http://", ignoreCase = true)) {
                return "https://" + trimmed.substring(7)
            }
            return trimmed
        }
    }
}
