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
    val releaseYear: Int? = null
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
    val isCleartextPublicWarning: Boolean = false,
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
 * `api_key` into URLs, Room rows, or MediaSession metadata) and enforcing strict transport security.
 */
class PanaApiClient(
    private val requireHttpsEverywhereProvider: () -> Boolean = { false },
    private val httpClient: OkHttpClient = buildHardenedHttpClient(
        connectTimeoutSec = 8,
        readTimeoutSec = 20,
        requireHttpsProvider = requireHttpsEverywhereProvider
    )
) {
    constructor(httpClient: OkHttpClient) : this(
        requireHttpsEverywhereProvider = { false },
        httpClient = httpClient
    )
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val emptyPostBody = ByteArray(0).toRequestBody(null)

    private fun clientAuthHeader(deviceId: String): String =
        """MediaBrowser Client="Pana", Device="Android", DeviceId="$deviceId", Version="1.0.0""""

    suspend fun probeServer(
        rawUrl: String,
        requireHttpsOverride: Boolean? = null
    ): ServerProbeResult = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(rawUrl)
        if (base == null) {
            return@withContext ServerProbeResult(
                normalizedUrl = rawUrl.trim(),
                isValidJellyfin = false,
                errorMessage = "Enter a valid https:// (or local LAN http://) server URL"
            )
        }

        val requireHttps = requireHttpsOverride ?: requireHttpsEverywhereProvider()
        val cleartextPublic = isCleartextOverPublicHost(base)
        if (!isTransportAllowed(base, requireHttps)) {
            val reason = if (cleartextPublic) {
                "Public servers must use https:// (unencrypted HTTP is blocked)"
            } else {
                "HTTPS is required (Require HTTPS Everywhere is enabled)"
            }
            return@withContext ServerProbeResult(
                normalizedUrl = base,
                isValidJellyfin = false,
                isCleartextPublicWarning = cleartextPublic,
                isCleartextBlocked = true,
                errorMessage = reason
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
                        isCleartextPublicWarning = cleartextPublic,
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
                        isCleartextPublicWarning = cleartextPublic,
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
                isCleartextPublicWarning = cleartextPublic,
                errorMessage = panaError
            )
        } catch (ex: Exception) {
            ServerProbeResult(
                normalizedUrl = base,
                isValidJellyfin = false,
                isCleartextPublicWarning = cleartextPublic,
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
            val playlistsBase = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=Playlist&Recursive=true&Fields=ChildCount&SortBy=DateCreated&SortOrder=Descending"
            val albumsBase = "${session.serverUrl}/Users/${enc(session.userId)}/Items?IncludeItemTypes=MusicAlbum&Recursive=true&Fields=ProviderIds,ChildCount&SortBy=DateCreated&SortOrder=Descending"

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
            val url = "${session.serverUrl}/Users/${enc(session.userId)}/Items/${enc(itemId)}?Fields=ProviderIds,ChildCount"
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
                val tracks = collapsedDiscs.filter { t ->
                    if (t.isAvailableOnJellyfin) {
                        val idOk = seenOwnedIds.add(t.id)
                        if (idOk) seenNormalizedTitles.add(normTitle(t.title))
                        idOk
                    } else {
                        !preferredReleaseId.isNullOrBlank() || normTitle(t.title) !in seenNormalizedTitles
                    }
                }

                album.copy(
                    releaseYear = resolvedYear,
                    musicBrainzReleaseGroupId = resolvedRgId,
                    musicBrainzReleaseId = resolvedRelId,
                    totalTrackCount = tracks.size,
                    ownedTrackCount = tracks.count { it.isAvailableOnJellyfin },
                    coverUrl = scrubUrlApiKey(album.coverUrl) ?: upgradeExternalHttpsUrl(root.strOrNull("coverUrl")),
                    tracks = tracks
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
    ): Result<Unit> = withContext(Dispatchers.IO) {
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

    suspend fun requestTrackAcquisition(session: JellyfinSession, track: Track): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = encodeTrackAcquisitionPayload(track)
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/track")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val detail = resp.body?.string().orEmpty().take(160)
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
                    val detail = resp.body?.string().orEmpty().take(160)
                    error("Acquire album failed (${resp.code})${if (detail.isNotBlank()) ": $detail" else ""}")
                }
            }
        }
    }

    suspend fun retryAcquisitionJob(session: JellyfinSession, jobId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(session, "${session.serverUrl}/PanaConnect/acquire/jobs/${enc(jobId)}/retry")
                .post("".toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Retry failed (${resp.code})")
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
                releaseYear = track.releaseYear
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
                    releaseYear = album.releaseYear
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

    suspend fun uploadPlaylistImage(
        session: JellyfinSession,
        playlistId: String,
        jpegBytes: ByteArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base64Bytes = Base64.getEncoder().encode(jpegBytes)
            val req = authedRequest(session, "${session.serverUrl}/Items/${enc(playlistId)}/Images/Primary")
                .post(base64Bytes.toRequestBody("image/jpeg".toMediaType()))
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
     */
    fun buildAudioStreamUrl(
        session: JellyfinSession,
        itemId: String,
        directPlayServerOpus: Boolean = true,
        transcodeBitrateKbps: Int = 160
    ): String {
        val base = "${session.serverUrl}/Audio/${enc(itemId)}/universal?UserId=${enc(session.userId)}"
        return if (directPlayServerOpus) {
            "$base&Container=opus,ogg,flac,mp3,aac,m4a&TranscodingContainer=ogg&TranscodingProtocol=http&AudioCodec=opus&MaxStreamingBitrate=${transcodeBitrateKbps * 1000}"
        } else {
            "$base&TranscodingContainer=ogg&TranscodingProtocol=http&AudioCodec=opus&AudioBitRate=${transcodeBitrateKbps * 1000}"
        }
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
         * - TLS 1.3 and TLS 1.2 only (no TLS 1.0/1.1 downgrades)
         * - Cross-protocol HTTPS -> HTTP redirects disabled
         * - Application & Network-hop transport interceptors blocking public cleartext HTTP
         *   (and blocking LAN cleartext HTTP when `requireHttpsProvider()` is true), including on 30x redirects.
         */
        fun buildHardenedHttpClient(
            connectTimeoutSec: Long = 8,
            readTimeoutSec: Long = 20,
            requireHttpsProvider: () -> Boolean = { false },
            extraInterceptor: Interceptor? = null
        ): OkHttpClient {
            val strictModernTls = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
                .build()
            val transportGate = Interceptor { chain ->
                val req = chain.request()
                enforceTransportAllowed(req.url.toString(), requireHttpsProvider())
                chain.proceed(req)
            }
            return OkHttpClient.Builder()
                .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
                .connectionSpecs(listOf(strictModernTls, ConnectionSpec.CLEARTEXT))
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
         * Throws [IOException] before any socket write if [url] violates Pana's transport policy.
         */
        @Throws(IOException::class)
        fun enforceTransportAllowed(url: String, requireHttpsEverywhere: Boolean) {
            if (!isTransportAllowed(url, requireHttpsEverywhere)) {
                val msg = if (isCleartextOverPublicHost(url)) {
                    "Blocked unencrypted HTTP request to public host (https:// required)"
                } else {
                    "Blocked unencrypted HTTP request (Require HTTPS Everywhere is enabled)"
                }
                throw IOException(msg)
            }
        }

        /**
         * Evaluates whether a network [url] is permitted under Pana's transport security policy:
         * - `https://` with a valid host is always permitted.
         * - `http://` is NEVER permitted to public internet hosts.
         * - `http://` to private LAN / Tailscale / loopback hosts is permitted only when [requireHttpsEverywhere] is false.
         */
        fun isTransportAllowed(url: String?, requireHttpsEverywhere: Boolean): Boolean {
            if (url.isNullOrBlank()) return false
            return runCatching {
                val uri = URI(url.trim())
                val scheme = uri.scheme?.lowercase() ?: return false
                val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
                when (scheme) {
                    "https" -> true
                    "http" -> !requireHttpsEverywhere && isPrivateOrLoopbackHost(host)
                    else -> false
                }
            }.getOrDefault(false)
        }

        /**
         * Automatically upgrades external public-host `http://` artwork URLs (e.g. Cover Art Archive)
         * to `https://` while leaving private LAN URLs untouched.
         */
        fun upgradeExternalHttpsUrl(url: String?): String? {
            if (url.isNullOrBlank()) return url
            val trimmed = url.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) && isCleartextOverPublicHost(trimmed)) {
                return "https://" + trimmed.substring(7)
            }
            return trimmed
        }

        /**
         * Returns true if [rawHost] is loopback, RFC1918 private LAN, RFC6598 Tailscale/CGNAT (`100.64.0.0/10`),
         * IPv6 loopback/ULA (`fc00::/7`)/link-local (`fe80::/10`), or a local/Tailscale DNS suffix.
         */
        fun isPrivateOrLoopbackHost(rawHost: String): Boolean {
            val stripped = rawHost.trim().lowercase()
                .removePrefix("[")
                .removeSuffix("]")
                .substringBefore('%')
            if (stripped.isBlank()) return false

            if (stripped == "localhost" || stripped == "::1" || stripped == "0:0:0:0:0:0:0:1") {
                return true
            }

            // IPv6 address checks
            if (stripped.contains(':')) {
                // fc00::/7 Unique Local Addresses (fc00.. - fdff.., includes Tailscale fd7a:115c:a1e0::/48)
                if (stripped.startsWith("fc") || stripped.startsWith("fd")) return true
                // fe80::/10 Link-Local Unicast (fe80.. - febf..)
                if (stripped.length >= 3 && stripped.startsWith("fe") && stripped[2] in charArrayOf('8', '9', 'a', 'b')) {
                    return true
                }
                return false
            }

            // Strict IPv4 check (reject leading-zero octal ambiguity and enforce all 4 octets in 0..255)
            val ipv4Candidate = Regex("""^(\d+)\.(\d+)\.(\d+)\.(\d+)$""").matchEntire(stripped)
            if (ipv4Candidate != null) {
                val octetStrings = (1..4).map { ipv4Candidate.groupValues[it] }
                if (octetStrings.any { it.length > 1 && it.startsWith('0') }) return false
                val octets = octetStrings.map { it.toIntOrNull() ?: return false }
                if (octets.any { it !in 0..255 }) return false
                val (a, b) = octets[0] to octets[1]
                if (a == 10 || a == 127) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
                if (a == 100 && b in 64..127) return true
                return false
            }

            // Reject hex/integer IP literals (e.g. 0xd83ad38e) and malformed trailing-dot host tricks
            val normalizedDns = stripped.trimEnd('.')
            if (normalizedDns.isBlank()) return false
            if (Regex("^0x[0-9a-f]+$").matches(normalizedDns)) return false
            if (!normalizedDns.contains('.')) {
                return Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$").matches(normalizedDns) &&
                    normalizedDns.any { it in 'a'..'z' }
            }

            return normalizedDns.endsWith(".local") ||
                normalizedDns.endsWith(".lan") ||
                normalizedDns.endsWith(".home.arpa") ||
                normalizedDns.endsWith(".internal") ||
                normalizedDns.endsWith(".ts.net")
        }

        /**
         * Flags cleartext `http://` connections targeting non-LAN / non-Tailscale public hosts.
         */
        fun isCleartextOverPublicHost(normalizedUrl: String): Boolean {
            return runCatching {
                val uri = URI(normalizedUrl.trim())
                if (!uri.scheme.equals("http", ignoreCase = true)) return false
                val host = uri.host ?: return true
                !isPrivateOrLoopbackHost(host)
            }.getOrDefault(false)
        }
    }
}
