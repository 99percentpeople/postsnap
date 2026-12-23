package app.postsnap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Mat
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

private val importIdGen = AtomicLong(1L)

internal val fullFrameQuad = Quad(
    listOf(PointF(0f, 0f), PointF(1f, 0f), PointF(1f, 1f), PointF(0f, 1f))
)

internal data class ImportedCard(
    val id: Long,
    val staged: StagedFile,
    val preview: Bitmap,
    val signature: Signature,
    val sourceFile: File? = null,
    val cropQuad: Quad = fullFrameQuad,
    val rotationSteps: Int = 0,
    val filter: PhotoFilter = PhotoFilter.ORIGINAL,
    val optics: CameraOptics? = null
) {
    fun toSide() = StagedSide(staged.file, staged.aspect, signature, preview)
}

internal data class ImportedSource(
    val id: Long,
    val original: ImportedCard,
    val cropped: List<ImportedCard>,
    val useCrop: Boolean = cropped.isNotEmpty()
) {
    val hasCrop: Boolean get() = cropped.isNotEmpty()
    val activeCards: List<ImportedCard> get() = if (useCrop && cropped.isNotEmpty()) cropped else listOf(original)
    val rawSourceFile: File get() = original.sourceFile ?: original.staged.file
    val allFiles: List<File> get() = (listOf(original) + cropped).flatMap { listOfNotNull(it.staged.file, it.sourceFile) }.distinct()
}

private fun scaleDownBitmap(bitmap: Bitmap, maxSide: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxSide) return bitmap
    val ratio = maxSide.toFloat() / longest
    return Bitmap.createScaledBitmap(
        bitmap,
        (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
        (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
        true
    )
}

private fun readExifOrientation(context: Context, uri: Uri): Int = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } ?: ExifInterface.ORIENTATION_NORMAL
}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

// Extract 35mm-equivalent focal ratio from EXIF so imported tilted photos (wide 24mm vs tele 50/77mm)
// recover accurate physical card aspect ratio without guessing a fixed wide-lens focal length.
internal fun readExifOptics(context: Context, uri: Uri): CameraOptics? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val exif = ExifInterface(stream)
        val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        if (focal35 in 12..240) {
            val ratio = (focal35.toDouble() / 36.0).takeIf { it in 0.30..6.5 }
            if (ratio != null) return@use CameraOptics(focal35.toDouble(), 36.0, 24.0, calibratedFocalRatio = ratio)
        }
        null
    }
}.getOrNull()

private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.preScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.preScale(-1f, 1f)
        }
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

internal fun decodeImportedBitmap(context: Context, uri: Uri, maxSide: Int = 3840): Bitmap? {
    // Prefer ImageDecoder on Android 9+ (handles HEIC/HEIF/AVIF/Ultra-HDR and EXIF orientation natively).
    if (Build.VERSION.SDK_INT >= 28) {
        val decoded = runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > maxSide) {
                    val scale = maxSide.toFloat() / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
        if (decoded != null) {
            return if (decoded.config == Bitmap.Config.ARGB_8888) decoded
            else decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
        }
    }
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    while (longest / (sample * 2) >= maxSide) sample *= 2
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    } ?: return null
    val orientation = readExifOrientation(context, uri)
    val oriented = try {
        val rotated = applyExifOrientation(decoded, orientation)
        if (rotated !== decoded) decoded.recycle()
        rotated
    } catch (t: Throwable) {
        decoded.recycle()
        throw t
    }
    return try {
        val fitted = scaleDownBitmap(oriented, maxSide)
        if (fitted !== oriented) oriented.recycle()
        fitted
    } catch (t: Throwable) {
        oriented.recycle()
        throw t
    }
}

private fun makeImportedPreview(bitmap: Bitmap): Bitmap {
    val scaled = scaleDownBitmap(bitmap, 480)
    return if (scaled === bitmap) bitmap.copy(Bitmap.Config.ARGB_8888, false) else scaled
}

/**
 * Stages a decoded photo and runs OpenCV card detection to produce optional perspective-cropped card(s).
 * Full-res bitmaps are encoded to temporary staging JPEGs immediately and recycled to keep peak RAM low.
 */
internal suspend fun prepareImportedBitmap(
    bitmap: Bitmap,
    shelf: Shelf,
    allowMultiple: Boolean = true,
    recycleInput: Boolean = false,
    filter: PhotoFilter = PhotoFilter.DEFAULT,
    optics: CameraOptics? = null
): ImportedSource = withContext(Dispatchers.Default) {
    val stagedFiles = mutableListOf<File>()
    try {
        val rawOriginalStaged = shelf.stage(bitmap).also { stagedFiles += it.file }
        val originalSig = Vision.savedSignature(bitmap)

        val croppedCards = mutableListOf<ImportedCard>()
        if (Vision.loaded) {
            val mat = Mat()
            try {
                Utils.bitmapToMat(bitmap, mat)
                val detections = Vision.detect(mat)
                    .filter { d ->
                        val w = d.quad.right - d.quad.left
                        val h = d.quad.bottom - d.quad.top
                        val area = w * h
                        area in 0.08f..0.94f
                    }
                    .sortedWith(compareBy({ (it.quad.cy * 3f).toInt() }, { it.quad.cx }))
                val selected = if (allowMultiple) detections else detections.maxByOrNull {
                    (it.quad.right - it.quad.left) * (it.quad.bottom - it.quad.top)
                }?.let(::listOf).orEmpty()

                for (detection in selected) {
                    coroutineContext.ensureActive()
                    val polishedQuad = Vision.polishQuadForCrop(mat, detection.quad)
                    val croppedBmp = Vision.crop(mat, polishedQuad, maxSize = 3840, optics = optics)
                    var filteredBmp: Bitmap? = null
                    try {
                        val sig = Vision.savedSignature(croppedBmp)
                        filteredBmp = PhotoFilters.apply(croppedBmp, filter)
                        val staged = shelf.stage(filteredBmp).also { stagedFiles += it.file }
                        val preview = makeImportedPreview(filteredBmp)
                        croppedCards += ImportedCard(
                            id = importIdGen.getAndIncrement(),
                            staged = staged,
                            preview = preview,
                            signature = sig,
                            sourceFile = rawOriginalStaged.file,
                            cropQuad = polishedQuad,
                            filter = filter,
                            optics = optics
                        )
                    } finally {
                        if (filteredBmp != null && filteredBmp !== croppedBmp && !filteredBmp.isRecycled) {
                            filteredBmp.recycle()
                        }
                        if (!croppedBmp.isRecycled) croppedBmp.recycle()
                    }
                }
            } finally {
                mat.release()
            }
        }

        val originalCard = if (croppedCards.isEmpty() && filter != PhotoFilter.ORIGINAL && Vision.loaded) {
            val filteredOriginal = PhotoFilters.apply(bitmap, filter)
            try {
                val filteredStaged = shelf.stage(filteredOriginal).also { stagedFiles += it.file }
                ImportedCard(
                    id = importIdGen.getAndIncrement(),
                    staged = filteredStaged,
                    preview = makeImportedPreview(filteredOriginal),
                    signature = originalSig,
                    sourceFile = rawOriginalStaged.file,
                    cropQuad = fullFrameQuad,
                    filter = filter,
                    optics = optics
                )
            } finally {
                if (filteredOriginal !== bitmap && !filteredOriginal.isRecycled) filteredOriginal.recycle()
            }
        } else {
            ImportedCard(
                id = importIdGen.getAndIncrement(),
                staged = rawOriginalStaged,
                preview = makeImportedPreview(bitmap),
                signature = originalSig,
                sourceFile = rawOriginalStaged.file,
                cropQuad = fullFrameQuad,
                filter = PhotoFilter.ORIGINAL,
                optics = optics
            )
        }

        ImportedSource(
            id = importIdGen.getAndIncrement(),
            original = originalCard,
            cropped = croppedCards,
            useCrop = croppedCards.isNotEmpty()
        )
    } catch (t: Throwable) {
        for (file in stagedFiles) runCatching { shelf.discardStaged(file) }
        throw t
    } finally {
        if (recycleInput && !bitmap.isRecycled) bitmap.recycle()
    }
}

internal suspend fun prepareImportedUris(
    context: Context,
    uris: List<Uri>,
    shelf: Shelf,
    allowMultiple: Boolean = true,
    filter: PhotoFilter = PhotoFilter.DEFAULT
): List<ImportedSource> = withContext(Dispatchers.Default) {
    DocAligner.init(context)
    val sources = mutableListOf<ImportedSource>()
    try {
        for (uri in uris) {
            coroutineContext.ensureActive()
            val decoded = runCatching { decodeImportedBitmap(context, uri) }.getOrNull() ?: continue
            val optics = readExifOptics(context, uri)
            sources += prepareImportedBitmap(
                decoded,
                shelf,
                allowMultiple = allowMultiple,
                recycleInput = true,
                filter = filter,
                optics = optics
            )
        }
        sources
    } catch (t: Throwable) {
        for (source in sources) {
            for (file in source.allFiles) runCatching { shelf.discardStaged(file) }
        }
        throw t
    }
}

internal suspend fun cleanupUnusedImportFiles(
    sources: List<ImportedSource>,
    shelf: Shelf,
    keepFiles: Set<File> = emptySet()
) {
    for (source in sources) {
        for (file in source.allFiles) {
            if (file !in keepFiles) runCatching { shelf.discardStaged(file) }
        }
    }
}
