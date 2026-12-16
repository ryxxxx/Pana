package app.pana.mobile.offline

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import app.pana.core.model.CollectionKind
import app.pana.core.model.JellyfinSession
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import app.pana.core.network.PanaApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.util.Locale

data class ExportResultSummary(
    val exportedCount: Int,
    val totalCount: Int,
    val failedCount: Int
)

/**
 * Exports single tracks, albums, or playlists to any user-selected external storage folder
 * using Android's Storage Access Framework (`DocumentsContract`) with zero legacy storage
 * permissions required (API 26–35).
 *
 * - Copies directly from local offline cache when available (instant & works offline).
 * - Streams from Jellyfin over HTTPS into a temporary cache file otherwise, verifying real
 *   audio format magic bytes before creating the destination file so extensions are always accurate.
 */
class PanaExternalExporter(
    private val context: Context,
    private val api: PanaApiClient,
    private val http: OkHttpClient = PanaApiClient.buildHardenedHttpClient(
        connectTimeoutSec = 15,
        readTimeoutSec = 60
    )
) {

    suspend fun exportSingleTrack(
        treeUri: Uri,
        track: Track,
        session: JellyfinSession?,
        transcodeBitrateKbps: Int,
        onProgress: (completed: Int, total: Int) -> Unit
    ): ExportResultSummary = withContext(Dispatchers.IO) {
        onProgress(0, 1)
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val baseName = buildSingleTrackBaseName(track)
        val ok = exportOneTrack(
            treeUri = treeUri,
            parentDocId = rootDocId,
            parentDocUri = rootDocUri,
            baseName = baseName,
            usedNamesLower = mutableSetOf(),
            track = track,
            session = session,
            transcodeBitrateKbps = transcodeBitrateKbps
        )
        onProgress(1, 1)
        ExportResultSummary(
            exportedCount = if (ok) 1 else 0,
            totalCount = 1,
            failedCount = if (ok) 0 else 1
        )
    }

    suspend fun exportCollection(
        treeUri: Uri,
        collection: MusicCollection,
        tracks: List<Track>,
        session: JellyfinSession?,
        transcodeBitrateKbps: Int,
        onProgress: (completed: Int, total: Int) -> Unit
    ): ExportResultSummary = withContext(Dispatchers.IO) {
        val total = tracks.size
        if (total == 0) return@withContext ExportResultSummary(0, 0, 0)
        onProgress(0, total)

        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)

        val folderName = buildCollectionFolderName(collection)
        val (targetDocId, targetDocUri) = findOrCreateSubdirectory(
            treeUri = treeUri,
            parentDocId = rootDocId,
            parentDocUri = rootDocUri,
            displayName = folderName
        )

        val isAlbum = collection.kind == CollectionKind.ALBUM
        val hasMultiDisc = isAlbum && tracks.map { it.discNumber }.distinct().size > 1
        val padWidth = if (total >= 100) 3 else 2
        val usedNamesLower = mutableSetOf<String>()

        var exported = 0
        var failed = 0

        tracks.forEachIndexed { idx, track ->
            currentCoroutineContext().ensureActive()
            val baseName = if (isAlbum) {
                buildAlbumTrackBaseName(track, idx + 1, hasMultiDisc, padWidth)
            } else {
                buildPlaylistTrackBaseName(track, idx + 1, padWidth)
            }

            val ok = exportOneTrack(
                treeUri = treeUri,
                parentDocId = targetDocId,
                parentDocUri = targetDocUri,
                baseName = baseName,
                usedNamesLower = usedNamesLower,
                track = track,
                session = session,
                transcodeBitrateKbps = transcodeBitrateKbps
            )
            if (ok) exported++ else failed++
            onProgress(idx + 1, total)
        }

        ExportResultSummary(
            exportedCount = exported,
            totalCount = total,
            failedCount = failed
        )
    }

    private suspend fun exportOneTrack(
        treeUri: Uri,
        parentDocId: String,
        parentDocUri: Uri,
        baseName: String,
        usedNamesLower: MutableSet<String>,
        track: Track,
        session: JellyfinSession?,
        transcodeBitrateKbps: Int
    ): Boolean {
        currentCoroutineContext().ensureActive()

        val localFile = track.localFilePath
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 0L }

        if (localFile != null) {
            val header = readFileHeader(localFile)
            val ext = detectAudioExtension(header, null, null)
            val fileName = deduplicateFileName(baseName, ext, usedNamesLower)
            return writeFileToDocumentTree(
                treeUri = treeUri,
                parentDocId = parentDocId,
                parentDocUri = parentDocUri,
                displayName = fileName,
                extension = ext,
                sourceFile = localFile
            )
        }

        if (session == null || !track.isAvailableOnJellyfin) return false

        val tmpDir = File(context.cacheDir, "export_tmp").apply { mkdirs() }
        val safeTmpName = PanaApiClient.safeOfflineBaseName(track.id) + "_" + System.nanoTime() + ".tmp"
        val tmpFile = File(tmpDir, safeTmpName)
        return try {
            val url = api.buildAudioStreamUrl(
                session = session,
                itemId = track.id,
                transcodeBitrateKbps = transcodeBitrateKbps
            )
            if (!PanaApiClient.isSameOrigin(url, session.serverUrl)) return false

            val downloadMeta = downloadToTempFile(session, url, tmpFile) ?: return false
            currentCoroutineContext().ensureActive()

            val header = readFileHeader(tmpFile)
            val ext = detectAudioExtension(
                headerBytes = header,
                contentType = downloadMeta.contentType,
                contentDisposition = downloadMeta.contentDisposition
            )
            val fileName = deduplicateFileName(baseName, ext, usedNamesLower)
            writeFileToDocumentTree(
                treeUri = treeUri,
                parentDocId = parentDocId,
                parentDocUri = parentDocUri,
                displayName = fileName,
                extension = ext,
                sourceFile = tmpFile
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    private data class DownloadMeta(
        val contentType: String?,
        val contentDisposition: String?
    )

    private fun downloadToTempFile(
        session: JellyfinSession,
        url: String,
        dest: File
    ): DownloadMeta? {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", """MediaBrowser Token="${session.accessToken}"""")
            .header("X-Emby-Token", session.accessToken)
            .get()
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            body.byteStream().use { input ->
                dest.outputStream().buffered(IO_BUFFER_BYTES).use { output ->
                    input.copyTo(output, bufferSize = IO_BUFFER_BYTES)
                }
            }
            if (!dest.exists() || dest.length() <= 0L) return null
            return DownloadMeta(
                contentType = resp.header("Content-Type"),
                contentDisposition = resp.header("Content-Disposition")
            )
        }
    }

    private fun findOrCreateSubdirectory(
        treeUri: Uri,
        parentDocId: String,
        parentDocUri: Uri,
        displayName: String
    ): Pair<String, Uri> {
        val existingId = findChildDocumentId(
            treeUri = treeUri,
            parentDocId = parentDocId,
            displayName = displayName,
            requireDirectory = true
        )
        if (existingId != null) {
            return existingId to DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId)
        }
        val createdUri = DocumentsContract.createDocument(
            context.contentResolver,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            displayName
        ) ?: error("Could not create folder \"$displayName\"")
        val createdId = DocumentsContract.getDocumentId(createdUri)
        return createdId to createdUri
    }

    private fun writeFileToDocumentTree(
        treeUri: Uri,
        parentDocId: String,
        parentDocUri: Uri,
        displayName: String,
        extension: String,
        sourceFile: File
    ): Boolean {
        val resolver = context.contentResolver
        val existingId = findChildDocumentId(
            treeUri = treeUri,
            parentDocId = parentDocId,
            displayName = displayName,
            requireDirectory = false
        )

        var createdFresh = false
        val targetUri: Uri = if (existingId != null) {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId)
        } else {
            val safeMime = resolveSafeSafMimeType(extension)
            createdFresh = true
            DocumentsContract.createDocument(resolver, parentDocUri, safeMime, displayName)
                ?: return false
        }

        return try {
            val mode = if (createdFresh) "w" else "wt"
            val output = resolver.openOutputStream(targetUri, mode)
                ?: resolver.openOutputStream(targetUri)
                ?: return false
            output.buffered(IO_BUFFER_BYTES).use { out ->
                sourceFile.inputStream().buffered(IO_BUFFER_BYTES).use { inp ->
                    inp.copyTo(out, bufferSize = IO_BUFFER_BYTES)
                }
                out.flush()
            }
            true
        } catch (ce: CancellationException) {
            if (createdFresh) runCatching { DocumentsContract.deleteDocument(resolver, targetUri) }
            throw ce
        } catch (_: Exception) {
            if (createdFresh) runCatching { DocumentsContract.deleteDocument(resolver, targetUri) }
            false
        }
    }

    private fun findChildDocumentId(
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
        requireDirectory: Boolean
    ): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if (idIdx < 0 || nameIdx < 0 || mimeIdx < 0) return@use null
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx) ?: continue
                    if (!name.equals(displayName, ignoreCase = true)) continue
                    val mime = cursor.getString(mimeIdx)
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    if (isDir == requireDirectory) {
                        return@use cursor.getString(idIdx)
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun readFileHeader(file: File): ByteArray {
        val buf = ByteArray(64)
        return runCatching {
            file.inputStream().use { inp -> readUpTo(inp, buf) }
        }.getOrDefault(ByteArray(0))
    }

    private fun readUpTo(input: InputStream, buf: ByteArray): ByteArray {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == buf.size) buf else buf.copyOf(offset)
    }

    private fun resolveSafeSafMimeType(extension: String): String {
        val ext = extension.lowercase(Locale.US)
        val map = MimeTypeMap.getSingleton()
        val candidate = map.getMimeTypeFromExtension(ext)
        // Only pass a specific MIME type if Android maps it back to the exact same extension;
        // otherwise ExternalStorageProvider may append a duplicate extension (e.g. .opus.ogg).
        return if (candidate != null && map.getExtensionFromMimeType(candidate).equals(ext, ignoreCase = true)) {
            candidate
        } else {
            "application/octet-stream"
        }
    }

    companion object {
        private const val IO_BUFFER_BYTES = 64 * 1024
        private val INVALID_FILENAME_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
        private val MULTI_WHITESPACE = Regex("""\s+""")
        private val CONTENT_DISP_FILENAME = Regex("""filename\*?=(?:UTF-8'')?"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)

        fun sanitizeName(raw: String, fallback: String = "Untitled", maxLength: Int = 110): String {
            val cleaned = raw
                .replace(INVALID_FILENAME_CHARS, "_")
                .replace(MULTI_WHITESPACE, " ")
                .trim(' ', '.', '_')
            val bounded = if (cleaned.length > maxLength) cleaned.take(maxLength).trimEnd(' ', '.', '_') else cleaned
            return bounded.ifBlank { fallback }
        }

        fun buildSingleTrackBaseName(track: Track): String {
            val artist = track.artist.trim()
            val title = track.title.trim()
            val raw = if (artist.isNotBlank() && title.isNotBlank()) "$artist - $title" else title.ifBlank { artist }
            return sanitizeName(raw, fallback = "Track")
        }

        fun buildCollectionFolderName(collection: MusicCollection): String {
            val artist = collection.artist?.trim().orEmpty()
            val title = collection.title.trim()
            val raw = if (collection.kind == CollectionKind.ALBUM && artist.isNotBlank() && title.isNotBlank()) {
                "$artist - $title"
            } else {
                title.ifBlank { artist }
            }
            return sanitizeName(raw, fallback = "Pana Export")
        }

        fun buildAlbumTrackBaseName(
            track: Track,
            fallbackIndex: Int,
            hasMultiDisc: Boolean,
            padWidth: Int
        ): String {
            val trackNo = track.trackNumber.takeIf { it > 0 } ?: fallbackIndex
            val numStr = trackNo.toString().padStart(padWidth, '0')
            val prefix = if (hasMultiDisc) "${track.discNumber.coerceAtLeast(1)}-$numStr" else numStr
            return sanitizeName("$prefix - ${track.title.trim()}", fallback = "Track $numStr")
        }

        fun buildPlaylistTrackBaseName(
            track: Track,
            indexOneBased: Int,
            padWidth: Int
        ): String {
            val numStr = indexOneBased.toString().padStart(padWidth, '0')
            val artist = track.artist.trim()
            val title = track.title.trim()
            val label = if (artist.isNotBlank()) "$numStr - $artist - $title" else "$numStr - $title"
            return sanitizeName(label, fallback = "Track $numStr")
        }

        fun deduplicateFileName(baseName: String, extension: String, usedNamesLower: MutableSet<String>): String {
            val ext = extension.lowercase(Locale.US).trimStart('.')
            var candidate = "$baseName.$ext"
            var counter = 2
            while (!usedNamesLower.add(candidate.lowercase(Locale.US))) {
                candidate = "$baseName ($counter).$ext"
                counter++
            }
            return candidate
        }

        fun detectAudioExtension(
            headerBytes: ByteArray,
            contentType: String?,
            contentDisposition: String?
        ): String {
            if (headerBytes.size >= 4) {
                // FLAC: "fLaC"
                if (headerBytes[0] == 0x66.toByte() &&
                    headerBytes[1] == 0x4C.toByte() &&
                    headerBytes[2] == 0x61.toByte() &&
                    headerBytes[3] == 0x43.toByte()
                ) {
                    return "flac"
                }

                // Ogg container: "OggS" (distinguish Opus vs Vorbis/Ogg)
                if (headerBytes[0] == 0x4F.toByte() &&
                    headerBytes[1] == 0x67.toByte() &&
                    headerBytes[2] == 0x67.toByte() &&
                    headerBytes[3] == 0x53.toByte()
                ) {
                    val ascii = String(headerBytes, Charsets.ISO_8859_1)
                    return if (ascii.contains("OpusHead")) "opus" else "ogg"
                }

                // MP3: "ID3" tag or MPEG sync frame (0xFF 0xE0..0xFF)
                if ((headerBytes[0] == 0x49.toByte() &&
                        headerBytes[1] == 0x44.toByte() &&
                        headerBytes[2] == 0x33.toByte()) ||
                    (headerBytes[0] == 0xFF.toByte() && (headerBytes[1].toInt() and 0xE0) == 0xE0)
                ) {
                    return "mp3"
                }

                // ISO BMFF / M4A / AAC: "ftyp" at offset 4
                if (headerBytes.size >= 8 &&
                    headerBytes[4] == 0x66.toByte() &&
                    headerBytes[5] == 0x74.toByte() &&
                    headerBytes[6] == 0x79.toByte() &&
                    headerBytes[7] == 0x70.toByte()
                ) {
                    return "m4a"
                }

                // WAV: "RIFF"...."WAVE"
                if (headerBytes.size >= 12 &&
                    headerBytes[0] == 0x52.toByte() &&
                    headerBytes[1] == 0x49.toByte() &&
                    headerBytes[2] == 0x46.toByte() &&
                    headerBytes[3] == 0x46.toByte() &&
                    headerBytes[8] == 0x57.toByte() &&
                    headerBytes[9] == 0x41.toByte() &&
                    headerBytes[10] == 0x56.toByte() &&
                    headerBytes[11] == 0x45.toByte()
                ) {
                    return "wav"
                }
            }

            // Fallback 1: Content-Disposition filename extension
            if (!contentDisposition.isNullOrBlank()) {
                val match = CONTENT_DISP_FILENAME.find(contentDisposition)
                val rawExt = match?.groupValues?.getOrNull(1)
                    ?.substringAfterLast('.', "")
                    ?.lowercase(Locale.US)
                if (rawExt in setOf("flac", "opus", "ogg", "mp3", "m4a", "aac", "wav", "alac", "wma")) {
                    return rawExt!!
                }
            }

            // Fallback 2: Content-Type header
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                mime.contains("flac") -> "flac"
                mime.contains("opus") -> "opus"
                mime.contains("ogg") -> "ogg"
                mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
                mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac") -> "m4a"
                mime.contains("wav") -> "wav"
                else -> "opus"
            }
        }
    }
}
