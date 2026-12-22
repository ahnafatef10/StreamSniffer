package com.ahnafatef10.streamsniffer.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.OutputStream

class Saved(val uri: String, val mime: String, val folder: String)

object Output {
    private const val FOLDER = "folder_uri"
    private val leftovers = Regex("""\.(part|ytdl|temp|tmp)$|\.part-Frag\d+|\.f[\w-]+\.\w+$|\.temp\.\w+$""")

    /** Finished files only (no partial or unmerged pieces). */
    fun results(dir: File): List<File> {
        val all = dir.listFiles()?.filter { it.isFile && it.length() > 0 } ?: emptyList()
        val clean = all.filter { !leftovers.containsMatchIn(it.name) }
        // A single stream chosen by id can look like a piece; keep it if it's the only file
        return clean.ifEmpty {
            all.filter { !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                .takeIf { it.size == 1 } ?: emptyList()
        }
    }

    /**
     * An interrupted conversion leaves a half-made file beside its original. On Retry yt-dlp would take it for
     * finished, and both would be saved. So it is removed and made again. ext = what was being made (mp4 or mp3).
     */
    fun removeHalfMade(dir: File, ext: String) {
        val files = results(dir)
        files.filter { f -> f.extension == ext && files.any { it != f && it.nameWithoutExtension == f.nameWithoutExtension } }
            .forEach { it.delete() }
    }

    /** The type of the video track (e.g. "video/hevc"), or null if there is none or the file can't be read. */
    fun videoType(file: File): String? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.absolutePath)
            (0 until ex.trackCount).mapNotNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                .firstOrNull { it.startsWith("video/") }
        } catch (e: Exception) {
            null
        } finally {
            ex.release()
        }
    }

    /**
     * Returns a warning if the expected tracks can't be confirmed, otherwise null.
     * h264 = Settings asked for H.264 (Smart or Always), so a video track in another codec is reported as well.
     */
    fun verify(file: File, audioOnly: Boolean, h264: Boolean = false): String? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.absolutePath)
            val types = (0 until ex.trackCount).mapNotNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
            }
            when {
                types.none { it.startsWith("audio/") } -> "no audio track"
                !audioOnly && types.none { it.startsWith("video/") } -> "no video track"
                !audioOnly && h264 && types.none { it == MediaFormat.MIMETYPE_VIDEO_AVC } -> "video isn't H.264"
                else -> null
            }
        } catch (e: Exception) {
            "couldn't check the file"
        } finally {
            ex.release()
        }
    }

    // ---------- download location ----------

    fun customFolder(c: Context): Uri? = Prefs.of(c).getString(FOLDER, null)?.let { Uri.parse(it) }

    fun setFolder(c: Context, tree: Uri?) {
        // Permissions for earlier folders are kept: finished downloads must still open
        if (tree != null) c.contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        Prefs.of(c).edit().putString(FOLDER, tree?.toString()).apply()
    }

    /** Some folders are blocked by Android. Try to create and delete a file to find out. */
    fun canWrite(c: Context, tree: Uri): Boolean = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(c.contentResolver, parent, "application/octet-stream", "streamsniffer-test")
        if (doc != null) { DocumentsContract.deleteDocument(c.contentResolver, doc); true } else false
    } catch (e: Exception) {
        false
    }

    fun folderName(c: Context): String {
        val tree = customFolder(c) ?: return "Downloads"
        val id = DocumentsContract.getTreeDocumentId(tree)
        return id.substringAfter(':').trimEnd('/').substringAfterLast('/').ifEmpty { "Storage" }
    }

    fun folderDetail(c: Context): String {
        val tree = customFolder(c) ?: return "Internal storage (default)"
        val id = DocumentsContract.getTreeDocumentId(tree)
        val volume = id.substringBefore(':')
        val where = if (volume == "primary") "Internal storage" else "Memory card or other storage"
        val path = id.substringAfter(':')
        return if (path.isEmpty()) where else "$where · $path"
    }

    // ---------- deleting ----------

    /** True while the saved file can still be reached. If Android won't even let us look, we assume it is there. */
    private fun exists(c: Context, uri: Uri): Boolean = try {
        c.contentResolver.openFileDescriptor(uri, "r")?.close()
        true
    } catch (e: SecurityException) {
        true
    } catch (e: Exception) {
        false
    }

    /**
     * Deletes the saved file a finished download points to. Returns true when the file is gone, including when it was
     * already moved or deleted by hand. Returns false when Android refused, so the caller can keep the list entry.
     */
    fun delete(c: Context, uri: String?): Boolean {
        if (uri.isNullOrEmpty()) return true
        val target = Uri.parse(uri)
        try {
            if (DocumentsContract.isDocumentUri(c, target)) DocumentsContract.deleteDocument(c.contentResolver, target)
            else c.contentResolver.delete(target, null, null)
        } catch (e: Exception) {
            // Checked just below: if the file is still there, this counts as a failure
        }
        return !exists(c, target)
    }

    // ---------- saving ----------

    private fun mimeOf(file: File): String = when (val ext = file.extension.lowercase()) {
        "mkv" -> "video/x-matroska"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "opus" -> "audio/ogg"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun copy(file: File, out: OutputStream) {
        out.use { o -> file.inputStream().use { it.copyTo(o, 256 * 1024) } }
    }

    /** Saves to the chosen folder; falls back to Downloads if that folder is unavailable. */
    fun publish(c: Context, file: File): Saved {
        val mime = mimeOf(file)
        val tree = customFolder(c)
        if (tree != null) {
            var created: Uri? = null
            val label = try { folderName(c) } catch (e: Exception) { "chosen folder" }
            try {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                created = DocumentsContract.createDocument(c.contentResolver, parent, mime, file.name)
                    ?: throw Exception("Can't create the file")
                copy(file, c.contentResolver.openOutputStream(created) ?: throw Exception("Can't write"))
                return Saved(created.toString(), mime, label)
            } catch (e: Exception) {
                created?.let { try { DocumentsContract.deleteDocument(c.contentResolver, it) } catch (ignored: Exception) { } }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = c.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("ERROR: can't create the file in Downloads")
        try {
            copy(file, resolver.openOutputStream(uri) ?: throw Exception("ERROR: can't write to Downloads"))
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return Saved(uri.toString(), mime, if (tree == null) "Downloads" else "Downloads (chosen folder unavailable)")
    }
}