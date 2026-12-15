package app.pana.core.network

import app.pana.core.model.CollectionKind
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
