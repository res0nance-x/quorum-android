package r3.quorum.android

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import r3.quorum.core.container.QuorumMetadata
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class AttachedFile(
    val filename: String,
    val mimeType: String,
    val bytes: ByteArray?,
    val rawSizeBytes: Long,
    val exceededReadCap: Boolean
)

object PayloadFileHelper {

    const val MAX_ATTACH_READ_BYTES = 2 * 1024 * 1024 // 2 MB cap before Deflate check

    fun readAttachedFile(context: Context, uri: Uri): AttachedFile? {
        return try {
            val resolver = context.contentResolver
            var rawName: String? = null
            var reportedSize = -1L
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) rawName = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx)
                    }
                }
            }
            val filename = sanitizeFilename(rawName ?: uri.lastPathSegment ?: "payload.bin")
            val resolverMime = resolver.getType(uri).orEmpty()
            val mimeType = resolveMimeType(filename, resolverMime)

            if (reportedSize > MAX_ATTACH_READ_BYTES) {
                return AttachedFile(
                    filename = filename,
                    mimeType = mimeType,
                    bytes = null,
                    rawSizeBytes = reportedSize,
                    exceededReadCap = true
                )
            }

            resolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_ATTACH_READ_BYTES) {
                        return AttachedFile(
                            filename = filename,
                            mimeType = mimeType,
                            bytes = null,
                            rawSizeBytes = maxOf(reportedSize, total),
                            exceededReadCap = true
                        )
                    }
                    out.write(buf, 0, n)
                }
                val bytes = out.toByteArray()
                AttachedFile(
                    filename = filename,
                    mimeType = mimeType,
                    bytes = bytes,
                    rawSizeBytes = bytes.size.toLong(),
                    exceededReadCap = false
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun sanitizeFilename(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[\\x00-\\x1F:*?\"<>|]"), "_")
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "payload.bin" else cleaned
    }

    fun resolveFilename(metadata: QuorumMetadata): String {
        val provided = metadata.filename?.trim()
        if (!provided.isNullOrBlank()) {
            return sanitizeFilename(provided)
        }
        val ext = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(metadata.mimeType.lowercase(Locale.US))
            ?.takeIf { it.isNotBlank() }
            ?: when (metadata.mimeType.lowercase(Locale.US)) {
                "text/markdown" -> "md"
                "text/plain" -> "txt"
                "text/html" -> "html"
                "application/json" -> "json"
                else -> "bin"
            }
        return "quorum_decoded.$ext"
    }

    fun resolveMimeType(filename: String, storedMime: String): String {
        val trimmed = storedMime.trim().lowercase(Locale.US)
        if (trimmed.isNotBlank() && trimmed != "application/octet-stream") {
            return storedMime.trim()
        }
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isNotBlank()) {
            val inferred = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            if (!inferred.isNullOrBlank()) return inferred
            when (ext) {
                "md", "markdown" -> return "text/markdown"
                "json" -> return "application/json"
                "csv" -> return "text/csv"
                "svg" -> return "image/svg+xml"
            }
        }
        return if (trimmed.isNotBlank()) storedMime.trim() else "application/octet-stream"
    }

    fun isTextLike(filename: String, mimeType: String): Boolean {
        val m = mimeType.lowercase(Locale.US)
        if (m.startsWith("text/") || m == "application/json" || m == "application/xml") return true
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in setOf("txt", "md", "markdown", "html", "htm", "json", "xml", "csv", "svg", "yaml", "yml", "log")
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.2f MB", mb)
    }

    fun saveToDownloads(
        context: Context,
        bytes: ByteArray,
        filename: String,
        mimeType: String
    ): Uri? {
        val safeName = sanitizeFilename(filename)
        val resolvedMime = resolveMimeType(safeName, mimeType)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Quorum")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                } ?: return null
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                    "Quorum"
                )
                dir.mkdirs()
                val outFile = File(dir, safeName)
                FileOutputStream(outFile).use { it.write(bytes) }
                Uri.fromFile(outFile)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun writeBytesToUri(context: Context, uri: Uri, bytes: ByteArray): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    fun openDecodedFile(
        context: Context,
        bytes: ByteArray,
        filename: String,
        mimeType: String
    ): Boolean {
        val safeName = sanitizeFilename(filename)
        val resolvedMime = resolveMimeType(safeName, mimeType)
        return try {
            val cacheDir = File(context.cacheDir, "decoded").apply { mkdirs() }
            val outFile = File(cacheDir, safeName)
            FileOutputStream(outFile).use { it.write(bytes) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Open $safeName").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun shareQuorumPng(
        context: Context,
        bitmap: Bitmap,
        filenameStem: String
    ): Boolean {
        val safeStem = sanitizeFilename(filenameStem).substringBeforeLast('.').ifBlank { "quorum_code" }
        return try {
            val cacheDir = File(context.cacheDir, "shared_codes").apply { mkdirs() }
            val outFile = File(cacheDir, "$safeStem.png")
            FileOutputStream(outFile).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return false
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share Quorum PNG").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
    }
}
