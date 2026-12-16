package app.pana.core.network

import app.pana.core.model.CollectionKind
import app.pana.core.model.JellyfinSession
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PanaApiSerializationTest {

    private val client = PanaApiClient()

    @Test
    fun trackAcquisitionPayloadSerializesCleanlyWithoutLocalClassCrash() {
        val track = Track(
            id = "ext_1",
            title = "Prayer to God",
            artist = "Shellac",
            albumTitle = "1000 Hurts",
            durationMs = 170_000L,
            isAvailableOnJellyfin = false
        )
        val json = client.encodeTrackAcquisitionPayload(track)
        assertTrue(json.contains("\"title\":\"Prayer to God\""))
        assertTrue(json.contains("\"artist\":\"Shellac\""))
        assertTrue(json.contains("\"durationMs\":170000"))
    }

    @Test
    fun albumAcquisitionPayloadIncludesMissingTracksAndStripsRemoteExtId() {
        val remoteAlbum = MusicCollection(
            id = "ext_alb_99",
            kind = CollectionKind.ALBUM,
            title = "1000 Hurts",
            subtitle = "Shellac",
            artist = "Shellac",
            totalTrackCount = 2,
            ownedTrackCount = 0,
            tracks = listOf(
                Track("ext_m1", "Prayer to God", "Shellac", "1000 Hurts", isAvailableOnJellyfin = false),
                Track("ext_m2", "Squirrel Song", "Shellac", "1000 Hurts", isAvailableOnJellyfin = false)
            )
        )
        val remoteJson = client.encodeAlbumAcquisitionPayload(remoteAlbum)
        assertTrue(remoteJson.contains("\"albumTitle\":\"1000 Hurts\""))
        assertFalse(remoteJson.contains("ext_alb_99"))

        val partialAlbum = remoteAlbum.copy(
            id = "jf_alb_1",
            ownedTrackCount = 1,
            tracks = listOf(
                Track("jf_t1", "Prayer to God", "Shellac", "1000 Hurts", isAvailableOnJellyfin = true),
                Track("ext_m2", "Squirrel Song", "Shellac", "1000 Hurts", isAvailableOnJellyfin = false)
            )
        )
        val partialJson = client.encodeAlbumAcquisitionPayload(partialAlbum)
        assertTrue(partialJson.contains("\"jellyfinAlbumId\":\"jf_alb_1\""))
        assertTrue(partialJson.contains("\"specificMissingTracks\""))
        assertTrue(partialJson.contains("Squirrel Song"))
    }

    @Test
    fun security_streamAndImageUrlsNeverLeakAccessTokenInQueryString() {
        val session = JellyfinSession(
            serverUrl = "https://music.example.com",
            userId = "u-1",
            username = "henri",
            accessToken = "top-secret-token-999"
        )
        val streamUrl = client.buildAudioStreamUrl(session, "track-42")
        val imageUrl = client.buildImageUrl(session, "album-42", "tag123")

        assertFalse(streamUrl.contains("api_key"))
        assertFalse(streamUrl.contains("top-secret-token-999"))
        assertFalse(imageUrl.contains("api_key"))
        assertFalse(imageUrl.contains("top-secret-token-999"))

        val scrubbed = PanaApiClient.scrubUrlApiKey(
            "https://music.example.com/Items/1/Images/Primary?maxWidth=500&api_key=top-secret-token-999&tag=abc"
        )
        assertEquals("https://music.example.com/Items/1/Images/Primary?maxWidth=500&tag=abc", scrubbed)
    }

    @Test
    fun security_isSameOriginBlocksCrossHostAndProtocolDowngradeTokenLeaks() {
        val server = "https://music.example.com"
        assertTrue(PanaApiClient.isSameOrigin("https://music.example.com/Audio/1/universal", server))
        assertTrue(PanaApiClient.isSameOrigin("https://music.example.com:443/Items/1/Images/Primary", server))
        assertFalse(PanaApiClient.isSameOrigin("http://music.example.com/Audio/1/universal", server))
        assertFalse(PanaApiClient.isSameOrigin("https://attacker.example.com/Audio/1/universal", server))
        assertFalse(PanaApiClient.isSameOrigin("https://music.example.com:8443/Audio/1/universal", server))
    }

    @Test
    fun security_safeOfflineBaseNameBlocksDirectoryTraversal() {
        assertEquals("abc_123-def", PanaApiClient.safeOfflineBaseName("abc_123-def"))
        val hashed = PanaApiClient.safeOfflineBaseName("../../shared_prefs/pana_prefs")
        assertTrue(hashed.startsWith("id_"))
        assertFalse(hashed.contains(".."))
        assertFalse(hashed.contains("/"))
    }

    @Test
    fun security_transportPolicyBlocksPublicCleartextAndBypassEncodings() {
        // Public HTTPS is always permitted
        assertTrue(PanaApiClient.isTransportAllowed("https://music.example.com", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("https://music.example.com:8443", requireHttpsEverywhere = true))

        // Public HTTP is unconditionally blocked
        assertFalse(PanaApiClient.isTransportAllowed("http://music.example.com:8096", requireHttpsEverywhere = false))
        assertFalse(PanaApiClient.isTransportAllowed("http://8.8.8.8:8096", requireHttpsEverywhere = false))
        assertFalse(PanaApiClient.isTransportAllowed("http://[2606:4700:4700::1111]:8096", requireHttpsEverywhere = false))

        // Octal, hex, decimal integer IP & out-of-range octet tricks are blocked
        assertFalse(PanaApiClient.isTransportAllowed("http://012.0.0.1:8096", requireHttpsEverywhere = false))
        assertFalse(PanaApiClient.isTransportAllowed("http://0xd83ad38e:8096", requireHttpsEverywhere = false))
        assertFalse(PanaApiClient.isTransportAllowed("http://2130706433:8096", requireHttpsEverywhere = false))
        assertFalse(PanaApiClient.isTransportAllowed("http://192.168.999.1:8096", requireHttpsEverywhere = false))

        // Private LAN, loopback, and Tailscale HTTP are allowed by default
        assertTrue(PanaApiClient.isTransportAllowed("http://192.168.1.50:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://10.0.0.12:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://172.20.4.2:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://100.88.12.4:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://jellyfin.local:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://box.tail1234.ts.net:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://[::1]:8096", requireHttpsEverywhere = false))
        assertTrue(PanaApiClient.isTransportAllowed("http://[fd7a:115c:a1e0::5]:8096", requireHttpsEverywhere = false))

        // Strict "Require HTTPS Everywhere" mode blocks even LAN/Tailscale/loopback HTTP
        assertFalse(PanaApiClient.isTransportAllowed("http://192.168.1.50:8096", requireHttpsEverywhere = true))
        assertFalse(PanaApiClient.isTransportAllowed("http://100.88.12.4:8096", requireHttpsEverywhere = true))
        assertFalse(PanaApiClient.isTransportAllowed("http://localhost:8096", requireHttpsEverywhere = true))
        assertTrue(PanaApiClient.isTransportAllowed("https://192.168.1.50:8920", requireHttpsEverywhere = true))
    }

    @Test
    fun security_hardenedHttpClientRejectsPublicCleartextBeforeSocketOpenAndUpgradesArtwork() {
        val strictClient = PanaApiClient.buildHardenedHttpClient(requireHttpsProvider = { false })
        val blockedReq = Request.Builder()
            .url("http://jellyfin.public-example.invalid/System/Info/Public")
            .get()
            .build()

        val err = assertThrows(IOException::class.java) {
            strictClient.newCall(blockedReq).execute()
        }
        assertTrue(err.message.orEmpty().contains("https:// required"))

        assertEquals(
            "https://coverartarchive.org/release-group/abc/front-500",
            PanaApiClient.upgradeExternalHttpsUrl("http://coverartarchive.org/release-group/abc/front-500")
        )
        assertEquals(
            "http://192.168.1.50:8096/Items/1/Images/Primary",
            PanaApiClient.upgradeExternalHttpsUrl("http://192.168.1.50:8096/Items/1/Images/Primary")
        )
    }
}
