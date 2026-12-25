package app.postsnap

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import android.util.Log
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal data class NeuralQuad(
    val quad: Quad,
    val minConfidence: Float,
    val meanConfidence: Float
)

/**
 * Offline neural document/postcard corner detector powered by DocAligner (LCNet100 + BiFPN)
 * executed directly through OpenCV 4.12's bundled DNN CPU backend with zero extra native libs.
 *
 * Output corners are sub-pixel centroids extracted from the 4 corner heatmaps (TL, TR, BR, BL)
 * and are intended to be paired with narrow-band CIE Lab edge refinement in [Vision].
 */
internal object DocAligner {
    private const val TAG = "PostSnapVision"
    private const val MODEL_ASSET = "docaligner_lcnet100.onnx"
    private const val INPUT_SIZE = 256
    private const val HEATMAP_SIZE = 128
    private const val CORNERS = 4
    internal const val MIN_THRESHOLD = 0.16f

    @Volatile private var appContext: Context? = null
    private val lock = Any()
    private var ortSession: OrtSession? = null
    private var net: Net? = null
    private var loadAttempted = false
    private var inferCount = 0

    // Reused inference & BFS scratch buffers (guarded by lock).
    private val inputBgrBytes = ByteArray(INPUT_SIZE * INPUT_SIZE * 3)
    private val inputFloats = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)
    private val inputShape = longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
    private val heatmapBuf = FloatArray(CORNERS * HEATMAP_SIZE * HEATMAP_SIZE)
    private val labelsBuf = IntArray(HEATMAP_SIZE * HEATMAP_SIZE)
    private val queueBuf = IntArray(HEATMAP_SIZE * HEATMAP_SIZE)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun warmUp(context: Context) {
        init(context)
        synchronized(lock) { ensureBackendLocked() }
    }

    private fun ensureBackendLocked(): Boolean {
        if (ortSession != null || net != null) return true
        if (loadAttempted) return false
        val context = appContext ?: return false
        if (!Vision.loaded) return false
        loadAttempted = true

        // Primary backend: ONNX Runtime Mobile with XNNPACK (4-6x faster than OpenCV DNN CPU).
        val session = OnnxRuntime.loadAssetSession(
            context = context,
            assetPath = MODEL_ASSET,
            threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
            useXnnpack = true
        )
        if (session != null) {
            ortSession = session
            Log.i(TAG, "DocAligner using ONNX Runtime backend")
            return true
        }

        // Automatic fallback: OpenCV DNN CPU.
        val start = SystemClock.elapsedRealtime()
        return try {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val buffer = MatOfByte(*bytes)
            val loaded = try {
                Dnn.readNetFromONNX(buffer)
            } finally {
                buffer.release()
            }
            if (loaded.empty()) {
                Log.e(TAG, "DocAligner ONNX returned empty Net")
                false
            } else {
                loaded.setPreferableBackend(Dnn.DNN_BACKEND_OPENCV)
                loaded.setPreferableTarget(Dnn.DNN_TARGET_CPU)
                net = loaded
                Log.i(TAG, "DocAligner OpenCV DNN fallback loaded (${bytes.size} bytes) in ${SystemClock.elapsedRealtime() - start}ms")
                true
            }
        } catch (error: Throwable) {
            Log.e(TAG, "DocAligner ONNX load failed; falling back to classical edges", error)
            false
        }
    }

    fun detect(rgba: Mat): NeuralQuad? {
        if (rgba.empty() || appContext == null || !Vision.loaded) return null
        val srcW = rgba.cols()
        val srcH = rgba.rows()
        if (srcW < 32 || srcH < 32) return null

        val bgr = Mat()
        val padded = Mat()
        val resized = Mat()
        return try {
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            // Pad portrait 9:16 frames outward with BORDER_REPLICATE toward ~3:4 (matching DocAligner's
            // training aspect) and add a small border margin on all frames so cards near the edge of the
            // viewfinder never get their corner heatmaps clipped by the 256x256 boundary.
            val padY = max(4, (srcH * 0.05f).toInt())
            val paddedH = srcH + padY * 2
            val minPadX = max(4, (srcW * 0.06f).toInt())
            val targetAspectW = if (srcW.toFloat() / srcH < 0.78f) (paddedH * 0.78f).toInt() else srcW + minPadX * 2
            val padX = max(minPadX, ((targetAspectW - srcW) / 2).coerceAtLeast(0))
            val paddedW = srcW + padX * 2
            Core.copyMakeBorder(bgr, padded, padY, padY, padX, padX, Core.BORDER_REPLICATE)
            val paddedAspect = paddedW.toFloat() / paddedH.toFloat()

            val interp = if (paddedW >= INPUT_SIZE && paddedH >= INPUT_SIZE) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
            Imgproc.resize(padded, resized, Size(INPUT_SIZE.toDouble(), INPUT_SIZE.toDouble()), 0.0, 0.0, interp)

            synchronized(lock) {
                if (!ensureBackendLocked()) return null
                val t0 = SystemClock.elapsedRealtime()
                val ok = ortSession?.let { session ->
                    val ortEnv = OnnxRuntime.env() ?: return@let false
                    resized.get(0, 0, inputBgrBytes)
                    val plane = INPUT_SIZE * INPUT_SIZE
                    val scale = 1f / 255f
                    var idx = 0
                    for (p in 0 until plane) {
                        inputFloats[p] = (inputBgrBytes[idx++].toInt() and 0xff) * scale
                        inputFloats[plane + p] = (inputBgrBytes[idx++].toInt() and 0xff) * scale
                        inputFloats[2 * plane + p] = (inputBgrBytes[idx++].toInt() and 0xff) * scale
                    }
                    val inputName = session.inputNames.firstOrNull() ?: "img"
                    OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(inputFloats), inputShape).use { tensor ->
                        session.run(mapOf(inputName to tensor)).use { results ->
                            val outTensor = results[0] as? OnnxTensor ?: return@use false
                            val buf = outTensor.floatBuffer ?: return@use false
                            if (buf.remaining() < heatmapBuf.size) return@use false
                            buf.get(heatmapBuf, 0, heatmapBuf.size)
                            true
                        }
                    }
                } ?: run {
                    val activeNet = net ?: return null
                    val blob = Dnn.blobFromImage(
                        resized,
                        1.0 / 255.0,
                        Size(INPUT_SIZE.toDouble(), INPUT_SIZE.toDouble()),
                        Scalar(0.0, 0.0, 0.0),
                        false,
                        false
                    )
                    try {
                        activeNet.setInput(blob, "img")
                        val out = activeNet.forward()
                        try {
                            val expected = CORNERS * HEATMAP_SIZE * HEATMAP_SIZE
                            if (out.empty() || out.total() != expected.toLong()) {
                                Log.w(TAG, "Unexpected DocAligner output total=${out.total()} dims=${out.dims()}")
                                false
                            } else {
                                val cont = if (out.isContinuous()) out else out.clone()
                                try {
                                    val flat = cont.reshape(1, 1)
                                    try {
                                        flat.get(0, 0, heatmapBuf)
                                        true
                                    } finally {
                                        flat.release()
                                    }
                                } finally {
                                    if (cont !== out) cont.release()
                                }
                            }
                        } finally {
                            out.release()
                        }
                    } finally {
                        blob.release()
                    }
                }
                val rawResult = if (ok) {
                    decodeHeatmap(
                        heatmaps = heatmapBuf,
                        width = HEATMAP_SIZE,
                        height = HEATMAP_SIZE,
                        imageAspect = paddedAspect,
                        threshold = MIN_THRESHOLD,
                        labelsBuf = labelsBuf,
                        queueBuf = queueBuf
                    )
                } else null
                val result = rawResult?.let { r ->
                    val unpadded = r.quad.points.map { p ->
                        val ux = ((p.x * paddedW - padX) / srcW).coerceIn(0f, 1f)
                        val uy = ((p.y * paddedH - padY) / srcH).coerceIn(0f, 1f)
                        PointF(ux, uy)
                    }
                    if (isValidConvexQuad(unpadded)) r.copy(quad = Quad(unpadded)) else null
                }
                val dt = SystemClock.elapsedRealtime() - t0
                inferCount++
                if (inferCount <= 5 || inferCount % 60 == 0) {
                    val conf = result?.let {
                        "min=${"%.2f".format(it.minConfidence)} mean=${"%.2f".format(it.meanConfidence)}"
                    } ?: "none"
                    val backend = if (ortSession != null) "ORT" else "CV"
                    Log.i(TAG, "DocAligner[$backend] #$inferCount infer=${dt}ms quad=$conf")
                }
                result
            }
        } catch (error: Throwable) {
            Log.e(TAG, "DocAligner inference failed", error)
            null
        } finally {
            resized.release()
            padded.release()
            bgr.release()
        }
    }

    /**
     * Two-stage ROI corner localization: crops a padded bounding region around [priorQuad]
     * and runs DocAligner at full 256×256 resolution on just that card, boosting effective
     * heatmap precision 2-3x and eliminating full-frame aspect distortion (also supports multi-card!).
     */
    fun detectInRoi(rgba: Mat, priorQuad: Quad): NeuralQuad? {
        if (rgba.empty() || appContext == null || !Vision.loaded) return null
        val srcW = rgba.cols()
        val srcH = rgba.rows()
        if (srcW < 64 || srcH < 64) return null
        val qW = (priorQuad.right - priorQuad.left).coerceAtLeast(0.05f)
        val qH = (priorQuad.bottom - priorQuad.top).coerceAtLeast(0.05f)
        if (qW * qH >= 0.72f) return null
        val padX = (qW * 0.28f).coerceIn(0.06f, 0.18f)
        val padY = (qH * 0.28f).coerceIn(0.06f, 0.18f)
        val x0 = ((priorQuad.left - padX).coerceIn(0f, 1f) * srcW).toInt().coerceIn(0, srcW - 2)
        val y0 = ((priorQuad.top - padY).coerceIn(0f, 1f) * srcH).toInt().coerceIn(0, srcH - 2)
        val x1 = ((priorQuad.right + padX).coerceIn(0f, 1f) * srcW).toInt().coerceIn(x0 + 2, srcW)
        val y1 = ((priorQuad.bottom + padY).coerceIn(0f, 1f) * srcH).toInt().coerceIn(y0 + 2, srcH)
        val roiW = x1 - x0
        val roiH = y1 - y0
        if (roiW < 64 || roiH < 64) return null

        val roi = rgba.submat(y0, y1, x0, x1)
        val local = try {
            detect(roi)
        } finally {
            roi.release()
        } ?: return null

        val mapped = local.quad.points.map { p ->
            PointF(
                ((x0 + p.x * roiW) / srcW).coerceIn(0f, 1f),
                ((y0 + p.y * roiH) / srcH).coerceIn(0f, 1f)
            )
        }
        val globalQuad = Quad(mapped)
        if (globalQuad.overlaps(priorQuad) < 0.55f) return null
        return local.copy(quad = globalQuad)
    }

    /**
     * Pure-Kotlin connected-component sub-pixel centroid decoder for 4-channel corner heatmaps.
     * Separated from OpenCV Mat/Net so unit tests can verify exact decoding on synthetic heatmaps.
     */
    internal fun decodeHeatmap(
        heatmaps: FloatArray,
        width: Int = HEATMAP_SIZE,
        height: Int = HEATMAP_SIZE,
        imageAspect: Float = 1f,
        threshold: Float = MIN_THRESHOLD,
        labelsBuf: IntArray = IntArray(width * height),
        queueBuf: IntArray = IntArray(width * height)
    ): NeuralQuad? {
        val planeSize = width * height
        if (heatmaps.size < CORNERS * planeSize) return null

        val rawPoints = ArrayList<PointF>(CORNERS)
        val peaks = FloatArray(CORNERS)

        for (c in 0 until CORNERS) {
            val offset = c * planeSize
            var channelMax = 0f
            for (i in 0 until planeSize) {
                val v = heatmaps[offset + i]
                if (v > channelMax) channelMax = v
            }
            if (channelMax < threshold) return null

            labelsBuf.fill(0, 0, planeSize)
            var nextLabel = 1
            var bestLabel = 0
            var bestScore = -1f
            var bestPeak = 0f
            var bestMinX = width
            var bestMaxX = 0
            var bestMinY = height
            var bestMaxY = 0

            for (idx in 0 until planeSize) {
                if (labelsBuf[idx] != 0 || heatmaps[offset + idx] < threshold) continue
                val label = nextLabel++
                var head = 0
                var tail = 0
                queueBuf[tail++] = idx
                labelsBuf[idx] = label

                var compEnergy = 0f
                var compPeak = 0f
                var minX = width
                var maxX = 0
                var minY = height
                var maxY = 0

                while (head < tail) {
                    val cur = queueBuf[head++]
                    val v = heatmaps[offset + cur]
                    compEnergy += v * v
                    if (v > compPeak) compPeak = v
                    val x = cur % width
                    val y = cur / width
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y

                    // 4-connected neighborhood
                    if (x > 0) {
                        val n = cur - 1
                        if (labelsBuf[n] == 0 && heatmaps[offset + n] >= threshold) {
                            labelsBuf[n] = label
                            queueBuf[tail++] = n
                        }
                    }
                    if (x + 1 < width) {
                        val n = cur + 1
                        if (labelsBuf[n] == 0 && heatmaps[offset + n] >= threshold) {
                            labelsBuf[n] = label
                            queueBuf[tail++] = n
                        }
                    }
                    if (y > 0) {
                        val n = cur - width
                        if (labelsBuf[n] == 0 && heatmaps[offset + n] >= threshold) {
                            labelsBuf[n] = label
                            queueBuf[tail++] = n
                        }
                    }
                    if (y + 1 < height) {
                        val n = cur + width
                        if (labelsBuf[n] == 0 && heatmaps[offset + n] >= threshold) {
                            labelsBuf[n] = label
                            queueBuf[tail++] = n
                        }
                    }
                }

                if (compEnergy > bestScore) {
                    bestScore = compEnergy
                    bestLabel = label
                    bestPeak = compPeak
                    bestMinX = minX
                    bestMaxX = maxX
                    bestMinY = minY
                    bestMaxY = maxY
                }
            }

            if (bestLabel == 0) return null

            // Weighted sub-pixel centroid inside the peak core of the winning component.
            val coreCut = max(threshold, bestPeak * 0.40f)
            var sumW = 0f
            var sumX = 0f
            var sumY = 0f
            for (y in bestMinY..bestMaxY) {
                val row = y * width
                for (x in bestMinX..bestMaxX) {
                    val idx = row + x
                    if (labelsBuf[idx] != bestLabel) continue
                    val v = heatmaps[offset + idx]
                    if (v < coreCut) continue
                    val w = v - coreCut * 0.5f
                    sumW += w
                    sumX += w * x
                    sumY += w * y
                }
            }
            if (sumW <= 1e-6f) return null
            val nx = ((sumX / sumW) + 0.5f) / width.toFloat()
            val ny = ((sumY / sumW) + 0.5f) / height.toFloat()
            rawPoints += PointF(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
            peaks[c] = bestPeak
        }

        // Canonicalize clockwise starting from top-left (min x + y).
        val cx = rawPoints.sumOf { it.x.toDouble() }.toFloat() * 0.25f
        val cy = rawPoints.sumOf { it.y.toDouble() }.toFloat() * 0.25f
        val sorted = rawPoints.sortedBy { atan2(it.y - cy, it.x - cx) }
        val start = sorted.indices.minBy { sorted[it].x + sorted[it].y }
        val ordered = List(4) { sorted[(start + it) % 4] }

        // Validate geometry in isotropic image coordinates (preserving true angles & side ratios).
        val aspect = imageAspect.coerceIn(0.25f, 4.0f)
        val minIso = min(aspect, 1f)
        val minEdge = minIso * 0.055f
        var signedAreaNorm = 0f
        val lengths = FloatArray(4)
        for (i in 0..3) {
            val a = ordered[i]
            val b = ordered[(i + 1) % 4]
            val c = ordered[(i + 2) % 4]
            signedAreaNorm += a.x * b.y - b.x * a.y
            val abx = (b.x - a.x) * aspect
            val aby = b.y - a.y
            val bcx = (c.x - b.x) * aspect
            val bcy = c.y - b.y
            val cross = abx * bcy - aby * bcx
            if (cross <= 0f) return null
            val l1 = hypot(abx, aby)
            val l2 = hypot(bcx, bcy)
            if (l1 < minEdge || l2 < minEdge) return null
            val cosAngle = (abx * bcx + aby * bcy) / (l1 * l2)
            if (abs(cosAngle) > 0.72f) return null
            lengths[i] = l1
        }
        val areaNorm = abs(signedAreaNorm) * 0.5f
        if (areaNorm < 0.018f || areaNorm > 0.96f) return null
        val sideRatio = (lengths[0] + lengths[2]) / (lengths[1] + lengths[3])
        if (max(sideRatio, 1f / sideRatio) > 3.40f) return null
        if (lengths[0] / lengths[2] !in 0.36f..2.75f || lengths[1] / lengths[3] !in 0.36f..2.75f) return null

        val minConf = peaks.min()
        val meanConf = (peaks[0] + peaks[1] + peaks[2] + peaks[3]) * 0.25f
        return NeuralQuad(Quad(ordered), minConf, meanConf)
    }
}
