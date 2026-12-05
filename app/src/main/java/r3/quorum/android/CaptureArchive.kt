package r3.quorum.android

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves lossless working PNG frames, overlay PNG, full diagnostic log, and metadata into
 * app-external storage (`Android/data/r3.quorum/files/captures/`) for instant `adb pull`.
 */
object CaptureArchive {

    private const val DIR_NAME = "captures"
    private const val MAX_BUNDLES = 25

    fun rootDir(context: Context): File? {
        val dir = context.getExternalFilesDir(DIR_NAME) ?: return null
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listBundles(context: Context): List<File> {
        val root = rootDir(context) ?: return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.name }
            ?: emptyList()
    }

    fun clearAll(context: Context): Int {
        val bundles = listBundles(context)
        var removed = 0
        for (b in bundles) {
            if (b.deleteRecursively()) removed++
        }
        return removed
    }

    fun saveCaptureBundle(
        context: Context,
        workingFrames: List<Bitmap>,
        overlay: Bitmap?,
        mode: String,
        statusTag: String,
        profileId: String?,
        reportText: String
    ): File? {
        if (workingFrames.isEmpty()) return null
        val root = rootDir(context) ?: return null

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeMode = sanitizeTag(mode)
        val safeStatus = sanitizeTag(statusTag)
        var bundleDir = File(root, "${ts}_${safeMode}_${safeStatus}")
        var suffix = 1
        while (bundleDir.exists()) {
            bundleDir = File(root, "${ts}_${safeMode}_${safeStatus}_$suffix")
            suffix++
        }
        if (!bundleDir.mkdirs()) return null

        return try {
            for (i in workingFrames.indices) {
                val outFile = File(bundleDir, "frame_$i.png")
                outFile.outputStream().use { stream ->
                    workingFrames[i].compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
            if (overlay != null) {
                val overlayFile = File(bundleDir, "overlay.png")
                overlayFile.outputStream().use { stream ->
                    overlay.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
            File(bundleDir, "report.txt").writeText(reportText, Charsets.UTF_8)
            val meta = buildString {
                appendLine("mode=$mode")
                appendLine("status=$statusTag")
                appendLine("profileId=${profileId ?: ""}")
                appendLine("frameCount=${workingFrames.size}")
                appendLine("timestamp=$ts")
            }
            File(bundleDir, "meta.txt").writeText(meta, Charsets.UTF_8)

            pruneOldBundles(root)
            bundleDir
        } catch (_: Exception) {
            bundleDir.deleteRecursively()
            null
        }
    }

    private fun pruneOldBundles(root: File) {
        val bundles = root.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.name }
            ?: return
        if (bundles.size > MAX_BUNDLES) {
            for (i in MAX_BUNDLES until bundles.size) {
                bundles[i].deleteRecursively()
            }
        }
    }

    private fun sanitizeTag(raw: String): String {
        val cleaned = raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        return cleaned.take(32).ifEmpty { "unknown" }
    }
}
