package app.pana.mobile.offline

import app.pana.core.model.CollectionKind
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class PanaExternalExporterTest {

    @Test
    fun detectsAudioContainerExtensionsFromMagicBytes() {
        assertEquals("flac", PanaExternalExporter.detectAudioExtension("fLaC\u0000\u0000".toByteArray(), null, null))
        assertEquals(
            "opus",
            PanaExternalExporter.detectAudioExtension(("OggS" + " ".repeat(24) + "OpusHead").toByteArray(), null, null)
        )
        assertEquals("ogg", PanaExternalExporter.detectAudioExtension("OggS\u0000\u0002vorbis".toByteArray(), null, null))
        assertEquals("mp3", PanaExternalExporter.detectAudioExtension("ID3\u0003\u0000".toByteArray(), null, null))
        assertEquals(
            "mp3",
            PanaExternalExporter.detectAudioExtension(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00), null, null)
        )
        assertEquals(
            "m4a",
            PanaExternalExporter.detectAudioExtension(byteArrayOf(0x00, 0x00, 0x00, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()), null, null)
        )
        assertEquals("wav", PanaExternalExporter.detectAudioExtension("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(), null, null))
    }

    @Test
    fun fallsBackToHeadersWhenMagicBytesUnknown() {
        assertEquals(
            "flac",
            PanaExternalExporter.detectAudioExtension(ByteArray(0), "application/octet-stream", """attachment; filename="01 - Song.flac"""")
        )
        assertEquals(
            "mp3",
            PanaExternalExporter.detectAudioExtension(ByteArray(0), "audio/mpeg", null)
        )
    }

    @Test
    fun sanitizesAndDeduplicatesExportNames() {
        assertEquals("Artist_Name - Song_Title", PanaExternalExporter.sanitizeName("Artist:Name - Song/Title?."))
        val used = mutableSetOf<String>()
        assertEquals("01 - Song.flac", PanaExternalExporter.deduplicateFileName("01 - Song", "flac", used))
        assertEquals("01 - Song (2).flac", PanaExternalExporter.deduplicateFileName("01 - Song", "FLAC", used))
        assertEquals("01 - Song (3).flac", PanaExternalExporter.deduplicateFileName("01 - Song", "flac", used))
    }

    @Test
    fun buildsAlbumAndPlaylistTrackNamesCleanly() {
        val track = Track(
            id = "t1",
            title = "Windowlicker",
            artist = "Aphex Twin",
            albumTitle = "Windowlicker EP",
            discNumber = 2,
            trackNumber = 3
        )
        assertEquals("Aphex Twin - Windowlicker", PanaExternalExporter.buildSingleTrackBaseName(track))
        assertEquals("03 - Windowlicker", PanaExternalExporter.buildAlbumTrackBaseName(track, 1, hasMultiDisc = false, padWidth = 2))
        assertEquals("2-03 - Windowlicker", PanaExternalExporter.buildAlbumTrackBaseName(track, 1, hasMultiDisc = true, padWidth = 2))
        assertEquals("05 - Aphex Twin - Windowlicker", PanaExternalExporter.buildPlaylistTrackBaseName(track, 5, padWidth = 2))

        val album = MusicCollection(
            id = "a1",
            kind = CollectionKind.ALBUM,
            title = "Selected Ambient Works",
            subtitle = "Aphex Twin",
            artist = "Aphex Twin",
            totalTrackCount = 13,
            ownedTrackCount = 13
        )
        assertEquals("Aphex Twin - Selected Ambient Works", PanaExternalExporter.buildCollectionFolderName(album))
    }
}
