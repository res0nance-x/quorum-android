package r3.quorum.android

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.graphics.scale
import r3.quorum.core.anchor.AlignedMesh
import r3.quorum.core.diag.RealWorldDiagnosticReport
import r3.quorum.core.grid.Point2D
import r3.quorum.core.image.RgbImage
import kotlin.math.max
import kotlin.math.roundToInt

object BitmapBridge {

    fun toSrgbBitmap(linearImg: RgbImage): Bitmap {
        val pixels = linearImg.toSrgbArgbPixels()
        return Bitmap.createBitmap(pixels, linearImg.width, linearImg.height, Bitmap.Config.ARGB_8888)
    }

    fun scaleToMaxLongSide(
        bitmap: Bitmap,
        maxLongSide: Int = 2400,
        recycleOriginal: Boolean = false
    ): Bitmap {
        val soft = if (bitmap.config != Bitmap.Config.ARGB_8888) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }
        val longSide = max(soft.width, soft.height)
        val working = if (longSide > maxLongSide) {
            val scale = maxLongSide.toDouble() / longSide.toDouble()
            val nw = (soft.width * scale).roundToInt().coerceAtLeast(1)
            val nh = (soft.height * scale).roundToInt().coerceAtLeast(1)
            soft.scale(nw, nh, filter = true)
        } else {
            soft
        }
        if (soft !== bitmap && soft !== working) soft.recycle()
        if (recycleOriginal && working !== bitmap) bitmap.recycle()
        return working
    }

    fun fromBitmapToLinear(bitmap: Bitmap, maxLongSide: Int = 2400): Pair<RgbImage, Bitmap> {
        val working = scaleToMaxLongSide(bitmap, maxLongSide = maxLongSide, recycleOriginal = false)

        val w = working.width
        val h = working.height
        val pixels = IntArray(w * h)
        working.getPixels(pixels, 0, w, 0, 0, w, h)

        val linear = RgbImage.fromArgbPixelsToLinear(w, h, pixels)
        return linear to working
    }

    fun loadBitmapFromUri(context: Context, uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
            } else {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun rotateBitmap(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees % 360 == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun savePngToGallery(context: Context, bitmap: Bitmap, displayName: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$displayName.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Quorum")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun renderDiagnosticOverlay(workingBitmap: Bitmap, report: RealWorldDiagnosticReport): Bitmap {
        val mesh = report.alignmentAttempt.mesh ?: return workingBitmap.copy(Bitmap.Config.ARGB_8888, true)
        return renderMeshOverlay(
            workingBitmap = workingBitmap,
            mesh = mesh,
            errorPositions = report.decode?.errorCellPositionsPx.orEmpty(),
            cellPitchPx = report.geometry?.estimatedCellPitchPx?.toFloat() ?: 4f
        )
    }

    fun renderMeshOverlay(
        workingBitmap: Bitmap,
        mesh: AlignedMesh,
        errorPositions: List<Point2D> = emptyList(),
        cellPitchPx: Float = 4f
    ): Bitmap {
        val out = workingBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val strokeScale = (max(out.width, out.height) / 800f).coerceAtLeast(1f)

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 0, 229, 255)
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * strokeScale
        }
        val detectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 0, 230, 118)
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * strokeScale
        }
        val missedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(240, 255, 61, 0)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * strokeScale
        }
        val errorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(165, 255, 23, 68)
            style = Paint.Style.FILL
        }

        val cols = mesh.spec.anchorCols
        val rows = mesh.spec.anchorRows
        for (ai in 0 until cols) {
            for (aj in 0 until rows) {
                val n = mesh.nodes[ai][aj]
                if (ai + 1 < cols) {
                    val right = mesh.nodes[ai + 1][aj]
                    canvas.drawLine(n.x.toFloat(), n.y.toFloat(), right.x.toFloat(), right.y.toFloat(), linePaint)
                }
                if (aj + 1 < rows) {
                    val down = mesh.nodes[ai][aj + 1]
                    canvas.drawLine(n.x.toFloat(), n.y.toFloat(), down.x.toFloat(), down.y.toFloat(), linePaint)
                }
            }
        }

        val dotRadius = (cellPitchPx * 0.45f).coerceIn(2f, 7f)
        val step = if (errorPositions.size > 10_000) (errorPositions.size / 10_000) + 1 else 1
        var i = 0
        while (i < errorPositions.size) {
            val pt = errorPositions[i]
            canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), dotRadius, errorDotPaint)
            i += step
        }

        val anchorRadius = 5.5f * strokeScale
        for (ai in 0 until cols) {
            for (aj in 0 until rows) {
                val n = mesh.nodes[ai][aj]
                val nx = n.x.toFloat()
                val ny = n.y.toFloat()
                if (n.detected) {
                    canvas.drawCircle(nx, ny, anchorRadius, detectedPaint)
                } else {
                    canvas.drawLine(nx - anchorRadius, ny - anchorRadius, nx + anchorRadius, ny + anchorRadius, missedPaint)
                    canvas.drawLine(nx - anchorRadius, ny + anchorRadius, nx + anchorRadius, ny - anchorRadius, missedPaint)
                }
            }
        }
        return out
    }
}
