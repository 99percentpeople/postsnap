package app.postsnap

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.RotatedRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Pure-Kotlin PP-OCRv5 math & CTC decode helpers (unit-testable on JVM without native libs).

internal fun alignDetDimension(size: Int, minSide: Int = 32, maxSide: Int = 960): Int {
    val clamped = size.coerceIn(minSide, maxSide)
    return (((clamped + 16) / 32) * 32).coerceIn(minSide, maxSide)
}

internal fun unclipDistance(width: Float, height: Float, ratio: Float = 1.6f): Float {
    val w = width.coerceAtLeast(1f)
    val h = height.coerceAtLeast(1f)
    val area = w * h
    val perimeter = 2f * (w + h)
    return (area * ratio / perimeter).coerceAtLeast(0f)
}

internal fun decodeCtcTokens(
    argmaxIds: IntArray,
    confidences: FloatArray,
    dict: List<String>
): Pair<String, Float> {
    if (argmaxIds.isEmpty() || confidences.size < argmaxIds.size) return "" to 0f
    val sb = StringBuilder(argmaxIds.size)
    var confSum = 0f
    var count = 0
    var prev = -1
    val spaceIdx = dict.size + 1
    for (i in argmaxIds.indices) {
        val idx = argmaxIds[i]
        if (idx > 0 && idx != prev) {
            val ch = when {
                idx <= dict.size -> dict[idx - 1]
                idx == spaceIdx -> " "
                else -> ""
            }
            if (ch.isNotEmpty()) {
                sb.append(ch)
                confSum += confidences[i]
                count++
            }
        }
        prev = idx
    }
    val text = sb.toString().trim()
    val avgConf = if (count > 0) confSum / count else 0f
    return text to avgConf
}

internal fun decodeCtcLogits(
    data: FloatArray,
    offset: Int,
    timeSteps: Int,
    numClasses: Int,
    dict: List<String>
): Pair<String, Float> {
    if (timeSteps <= 0 || numClasses <= 1) return "" to 0f
    // Detect once whether the ONNX model already includes trailing Softmax (PP-OCRv5 does).
    var row0Sum = 0f
    var row0Min = Float.POSITIVE_INFINITY
    var row0Max = Float.NEGATIVE_INFINITY
    for (c in 0 until numClasses) {
        val v = data[offset + c]
        row0Sum += v
        if (v < row0Min) row0Min = v
        if (v > row0Max) row0Max = v
    }
    val alreadyProbs = row0Min >= -0.02f && row0Max <= 1.02f && row0Sum in 0.90f..1.10f

    val argmax = IntArray(timeSteps)
    val confs = FloatArray(timeSteps)
    for (t in 0 until timeSteps) {
        val base = offset + t * numClasses
        var bestIdx = 0
        var bestVal = data[base]
        for (c in 1 until numClasses) {
            val v = data[base + c]
            if (v > bestVal) {
                bestVal = v
                bestIdx = c
            }
        }
        argmax[t] = bestIdx
        confs[t] = if (alreadyProbs) {
            bestVal.coerceIn(0f, 1f)
        } else {
            var expSum = 0.0
            for (c in 0 until numClasses) {
                expSum += exp((data[base + c] - bestVal).toDouble())
            }
            if (expSum > 0.0) (1.0 / expSum).toFloat().coerceIn(0f, 1f) else 0f
        }
    }
    return decodeCtcTokens(argmax, confs, dict)
}

/**
 * 100% offline PP-OCRv5 Mobile text detection, line orientation classification, and recognition
 * powered by [OnnxRuntime] + OpenCV 4.12. Excels at Chinese, Traditional Chinese, Japanese,
 * English, mixed-script, vertical text, and handwritten card backs.
 */
internal object PpOcrEngine {
    private const val TAG = "PostSnapPpOcr"
    private const val DET_ASSET = "ppocr/det.onnx"
    private const val CLS_ASSET = "ppocr/cls.onnx"
    private const val REC_ASSET = "ppocr/rec.onnx"
    private const val DICT_ASSET = "ppocr/dict.txt"

    private const val DET_LIMIT_SIDE = 960
    private const val DET_THRESH = 0.30f
    private const val DET_BOX_THRESH = 0.50f
    private const val DET_UNCLIP_RATIO = 1.60f
    private const val CLS_H = 80
    private const val CLS_W = 160
    private const val CLS_THRESH = 0.90f
    private const val CLS_BATCH = 6
    private const val REC_H = 48
    private const val REC_MIN_W = 320
    private const val REC_MAX_W = 1440
    private const val REC_BATCH = 6

    @Volatile
    private var appContext: Context? = null
    private val lock = Any()
    private var loadAttempted = false
    private var detSession: OrtSession? = null
    private var clsSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var dict: List<String> = emptyList()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ensureLoadedLocked(): Boolean {
        if (detSession != null && recSession != null && dict.isNotEmpty()) return true
        if (loadAttempted) return false
        val ctx = appContext ?: return false
        if (!Vision.loaded) return false
        loadAttempted = true
        val t0 = SystemClock.elapsedRealtime()
        val loadedDict = runCatching {
            ctx.assets.open(DICT_ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readLines()
            }
        }.onFailure { Log.e(TAG, "Failed to load PP-OCRv5 dictionary", it) }.getOrNull()
        if (loadedDict.isNullOrEmpty()) return false

        val det = OnnxRuntime.loadAssetSession(ctx, DET_ASSET, threads = 3, useXnnpack = true)
        val rec = OnnxRuntime.loadAssetSession(ctx, REC_ASSET, threads = 3, useXnnpack = true)
        val cls = OnnxRuntime.loadAssetSession(ctx, CLS_ASSET, threads = 2, useXnnpack = true)
        if (det == null || rec == null) {
            det?.close()
            rec?.close()
            cls?.close()
            return false
        }
        dict = loadedDict
        detSession = det
        recSession = rec
        clsSession = cls
        Log.i(
            TAG,
            "PP-OCRv5 ready in ${SystemClock.elapsedRealtime() - t0}ms (dict=${dict.size}, cls=${cls != null})"
        )
        return true
    }

    private data class DetectedQuad(
        val points: Array<Point>, // TL, TR, BR, BL in source bitmap coordinates
        val detScore: Float
    )

    private inline fun <T : Mat, R> T.useMat(block: (T) -> R): R = try {
        block(this)
    } finally {
        release()
    }

    /**
     * Recognizes text lines on an upright [bitmap] and returns [OcrLineCandidate] items
     * compatible with [OfflineReader]'s layout ordering and multi-script fusion.
     */
    fun recognize(bitmap: Bitmap, scriptIndex: Int = 5): List<OcrLineCandidate> {
        if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) return emptyList()
        return synchronized(lock) {
            if (!ensureLoadedLocked()) return emptyList()
            val ortEnv = OnnxRuntime.env() ?: return emptyList()
            val det = detSession ?: return emptyList()
            val rec = recSession ?: return emptyList()
            val t0 = SystemClock.elapsedRealtime()

            try {
                Mat().useMat { rgba ->
                    Utils.bitmapToMat(bitmap, rgba)
                    Mat().useMat { bgr ->
                        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                        val boxes = detectBoxes(ortEnv, det, bgr)
                        if (boxes.isEmpty()) return emptyList()

                        val crops = ArrayList<Pair<DetectedQuad, Mat>>(boxes.size)
                        try {
                            for (box in boxes) {
                                val crop = cropQuad(bgr, box.points) ?: continue
                                // PaddleOCR convention: vertical lines (H/W >= 1.5) are rotated 90° CCW.
                                if (crop.rows().toFloat() / crop.cols().coerceAtLeast(1) >= 1.5f) {
                                    Mat().useMat { rot ->
                                        Core.rotate(crop, rot, Core.ROTATE_90_COUNTERCLOCKWISE)
                                        rot.copyTo(crop)
                                    }
                                }
                                crops += box to crop
                            }
                            if (crops.isEmpty()) return emptyList()

                            // Optional 0°/180° line orientation check via PP-LCNet_x0_25_textline_ori.
                            clsSession?.let { cls ->
                                classifyAndFlip180(ortEnv, cls, crops)
                            }

                            val recognized = recognizeBatched(ortEnv, rec, crops, scriptIndex)
                            Log.i(
                                TAG,
                                "PP-OCRv5 ${bitmap.width}x${bitmap.height}: ${boxes.size} boxes -> ${recognized.size} lines in ${SystemClock.elapsedRealtime() - t0}ms"
                            )
                            recognized
                        } finally {
                            for ((_, mat) in crops) mat.release()
                        }
                    }
                }
            } catch (error: Throwable) {
                Log.w(TAG, "PP-OCRv5 inference error", error)
                emptyList()
            }
        }
    }

    private fun detectBoxes(
        ortEnv: ai.onnxruntime.OrtEnvironment,
        det: OrtSession,
        bgr: Mat
    ): List<DetectedQuad> {
        val srcW = bgr.cols()
        val srcH = bgr.rows()
        val longest = max(srcW, srcH)
        val scale = if (longest > DET_LIMIT_SIDE) DET_LIMIT_SIDE.toFloat() / longest else 1f
        val detW = alignDetDimension((srcW * scale).roundToInt(), minSide = 32, maxSide = DET_LIMIT_SIDE)
        val detH = alignDetDimension((srcH * scale).roundToInt(), minSide = 32, maxSide = DET_LIMIT_SIDE)
        val scaleX = srcW.toFloat() / detW
        val scaleY = srcH.toFloat() / detH

        val prob = Mat().useMat { resized ->
            val interp = if (detW < srcW || detH < srcH) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
            Imgproc.resize(bgr, resized, Size(detW.toDouble(), detH.toDouble()), 0.0, 0.0, interp)
            val bytes = ByteArray(detW * detH * 3)
            resized.get(0, 0, bytes)
            val plane = detW * detH
            val floats = FloatArray(3 * plane)
            val invScale = 1f / 127.5f
            var idx = 0
            for (p in 0 until plane) {
                floats[p] = (bytes[idx++].toInt() and 0xff) * invScale - 1f
                floats[plane + p] = (bytes[idx++].toInt() and 0xff) * invScale - 1f
                floats[2 * plane + p] = (bytes[idx++].toInt() and 0xff) * invScale - 1f
            }
            val shape = longArrayOf(1L, 3L, detH.toLong(), detW.toLong())
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floats), shape).use { tensor ->
                det.run(mapOf("x" to tensor)).use { results ->
                    val outTensor = results[0] as? OnnxTensor ?: return emptyList()
                    val buf = outTensor.floatBuffer ?: return emptyList()
                    val outArr = FloatArray(plane)
                    if (buf.remaining() < plane) return emptyList()
                    buf.get(outArr, 0, plane)
                    outArr
                }
            }
        }

        // DBNet threshold + 2x2 dilation + contour extraction.
        val maskBytes = ByteArray(detW * detH) { i -> if (prob[i] > DET_THRESH) 255.toByte() else 0 }
        val result = ArrayList<DetectedQuad>()
        Mat(detH, detW, CvType.CV_8UC1).useMat { bin ->
            bin.put(0, 0, maskBytes)
            Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(2.0, 2.0)).useMat { kernel ->
                Imgproc.dilate(bin, bin, kernel)
            }
            val contours = ArrayList<MatOfPoint>()
            Mat().useMat { hierarchy ->
                Imgproc.findContours(bin, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
            }
            try {
                val limit = min(contours.size, 1000)
                for (i in 0 until limit) {
                    val contour = contours[i]
                    val pts = contour.toArray()
                    if (pts.size < 3) continue
                    val rect: RotatedRect = MatOfPoint2f(*pts).useMat { pts2f ->
                        Imgproc.minAreaRect(pts2f)
                    }
                    val rw = rect.size.width.toFloat()
                    val rh = rect.size.height.toFloat()
                    if (min(rw, rh) < 3f) continue

                    // Fast bounding-rect mean probability score (matching RapidOCR score_mode="fast").
                    val score = boxScoreFast(prob, detW, detH, pts)
                    if (score < DET_BOX_THRESH) continue

                    // Exact unclip expansion for the oriented rectangle.
                    val expand = unclipDistance(rw, rh, DET_UNCLIP_RATIO)
                    val expanded = RotatedRect(
                        rect.center,
                        Size((rw + 2f * expand).toDouble(), (rh + 2f * expand).toDouble()),
                        rect.angle
                    )
                    val rawCorners = Array(4) { Point() }
                    expanded.points(rawCorners)
                    val ordered = orderQuadPoints(rawCorners)
                    val mapped = Array(4) { k ->
                        Point(
                            (ordered[k].x * scaleX).coerceIn(0.0, (srcW - 1).toDouble()),
                            (ordered[k].y * scaleY).coerceIn(0.0, (srcH - 1).toDouble())
                        )
                    }
                    val topW = hypot(mapped[1].x - mapped[0].x, mapped[1].y - mapped[0].y)
                    val leftH = hypot(mapped[3].x - mapped[0].x, mapped[3].y - mapped[0].y)
                    if (min(topW, leftH) < 4.0) continue
                    result += DetectedQuad(mapped, score)
                }
            } finally {
                contours.forEach { it.release() }
            }
        }
        result.sortWith(compareBy<DetectedQuad> { it.points[0].y.toInt() / 12 }.thenBy { it.points[0].x })
        return result
    }

    private fun boxScoreFast(prob: FloatArray, w: Int, h: Int, pts: Array<Point>): Float {
        var minX = w - 1
        var maxX = 0
        var minY = h - 1
        var maxY = 0
        for (p in pts) {
            val x = p.x.roundToInt().coerceIn(0, w - 1)
            val y = p.y.roundToInt().coerceIn(0, h - 1)
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        if (bw <= 0 || bh <= 0) return 0f

        val shifted = Array(pts.size) { k ->
            Point((pts[k].x - minX).coerceIn(0.0, (bw - 1).toDouble()), (pts[k].y - minY).coerceIn(0.0, (bh - 1).toDouble()))
        }
        val mask = Mat.zeros(bh, bw, CvType.CV_8UC1)
        val poly = MatOfPoint(*shifted)
        try {
            Imgproc.fillPoly(mask, listOf(poly), org.opencv.core.Scalar(1.0))
            val mBytes = ByteArray(bw * bh)
            mask.get(0, 0, mBytes)
            var sum = 0f
            var count = 0
            for (y in 0 until bh) {
                val pRow = (minY + y) * w + minX
                val mRow = y * bw
                for (x in 0 until bw) {
                    if (mBytes[mRow + x].toInt() != 0) {
                        sum += prob[pRow + x]
                        count++
                    }
                }
            }
            return if (count > 0) sum / count else 0f
        } finally {
            poly.release()
            mask.release()
        }
    }

    private fun orderQuadPoints(pts: Array<Point>): Array<Point> {
        val sortedX = pts.sortedBy { it.x }
        val left = sortedX.take(2).sortedBy { it.y }
        val right = sortedX.drop(2).sortedBy { it.y }
        return arrayOf(left[0], right[0], right[1], left[1])
    }

    private fun cropQuad(bgr: Mat, pts: Array<Point>): Mat? {
        val wTop = hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y)
        val wBot = hypot(pts[2].x - pts[3].x, pts[2].y - pts[3].y)
        val hLeft = hypot(pts[3].x - pts[0].x, pts[3].y - pts[0].y)
        val hRight = hypot(pts[2].x - pts[1].x, pts[2].y - pts[1].y)
        val cropW = max(wTop, wBot).roundToInt().coerceIn(4, 2048)
        val cropH = max(hLeft, hRight).roundToInt().coerceIn(4, 2048)
        val srcMat = MatOfPoint2f(*pts)
        val dstMat = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(cropW.toDouble(), 0.0),
            Point(cropW.toDouble(), cropH.toDouble()),
            Point(0.0, cropH.toDouble())
        )
        val out = Mat()
        try {
            Imgproc.getPerspectiveTransform(srcMat, dstMat).useMat { transform ->
                Imgproc.warpPerspective(
                    bgr,
                    out,
                    transform,
                    Size(cropW.toDouble(), cropH.toDouble()),
                    Imgproc.INTER_CUBIC,
                    Core.BORDER_REPLICATE
                )
            }
            return out
        } catch (_: Throwable) {
            out.release()
            return null
        } finally {
            srcMat.release()
            dstMat.release()
        }
    }

    private fun classifyAndFlip180(
        ortEnv: ai.onnxruntime.OrtEnvironment,
        cls: OrtSession,
        crops: List<Pair<DetectedQuad, Mat>>
    ) {
        val total = crops.size
        val plane = CLS_H * CLS_W
        var start = 0
        while (start < total) {
            val end = min(total, start + CLS_BATCH)
            val batchSize = end - start
            val batchBuf = FloatArray(batchSize * 3 * plane)
            for (b in 0 until batchSize) {
                val img = crops[start + b].second
                val ratio = img.cols().toFloat() / img.rows().coerceAtLeast(1)
                val resizedW = ceil(CLS_H * ratio).toInt().coerceIn(1, CLS_W)
                Mat().useMat { resized ->
                    Imgproc.resize(img, resized, Size(resizedW.toDouble(), CLS_H.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
                    val bytes = ByteArray(resizedW * CLS_H * 3)
                    resized.get(0, 0, bytes)
                    val bOffset = b * 3 * plane
                    val invScale = 1f / 127.5f
                    var idx = 0
                    for (y in 0 until CLS_H) {
                        val rowBase = y * CLS_W
                        for (x in 0 until resizedW) {
                            val p = rowBase + x
                            batchBuf[bOffset + p] = (bytes[idx++].toInt() and 0xff) * invScale - 1f
                            batchBuf[bOffset + plane + p] = (bytes[idx++].toInt() and 0xff) * invScale - 1f
                            batchBuf[bOffset + 2 * plane + p] = (bytes[idx++].toInt() and 0xff) * invScale - 1f
                        }
                    }
                }
            }
            val shape = longArrayOf(batchSize.toLong(), 3L, CLS_H.toLong(), CLS_W.toLong())
            runCatching {
                OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(batchBuf), shape).use { tensor ->
                    cls.run(mapOf("x" to tensor)).use { results ->
                        val outTensor = results[0] as? OnnxTensor ?: return@use
                        val outBuf = outTensor.floatBuffer ?: return@use
                        val scores = FloatArray(batchSize * 2)
                        if (outBuf.remaining() < scores.size) return@use
                        outBuf.get(scores, 0, scores.size)
                        for (b in 0 until batchSize) {
                            val v0 = scores[b * 2]
                            val v1 = scores[b * 2 + 1]
                            val prob180 = if (v0 in -0.02f..1.02f && v1 in -0.02f..1.02f && (v0 + v1) in 0.90f..1.10f) {
                                v1
                            } else {
                                val m = max(v0, v1)
                                val e0 = exp((v0 - m).toDouble())
                                val e1 = exp((v1 - m).toDouble())
                                (e1 / (e0 + e1)).toFloat()
                            }
                            if (prob180 >= CLS_THRESH) {
                                val img = crops[start + b].second
                                Mat().useMat { flipped ->
                                    Core.rotate(img, flipped, Core.ROTATE_180)
                                    flipped.copyTo(img)
                                }
                            }
                        }
                    }
                }
            }
            start = end
        }
    }

    private fun recognizeBatched(
        ortEnv: ai.onnxruntime.OrtEnvironment,
        rec: OrtSession,
        crops: List<Pair<DetectedQuad, Mat>>,
        scriptIndex: Int
    ): List<OcrLineCandidate> {
        val indices = crops.indices.sortedBy { i ->
            val m = crops[i].second
            m.cols().toFloat() / m.rows().coerceAtLeast(1)
        }
        val outLines = ArrayList<OcrLineCandidate>(crops.size)
        var pos = 0
        while (pos < indices.size) {
            val end = min(indices.size, pos + REC_BATCH)
            val batchIndices = indices.subList(pos, end)
            val batchSize = batchIndices.size
            var maxRatio = REC_MIN_W.toFloat() / REC_H
            for (idx in batchIndices) {
                val m = crops[idx].second
                val r = m.cols().toFloat() / m.rows().coerceAtLeast(1)
                if (r > maxRatio) maxRatio = r
            }
            val batchW = ceil(REC_H * maxRatio).toInt().coerceIn(REC_MIN_W, REC_MAX_W)
            val plane = REC_H * batchW
            val batchBuf = FloatArray(batchSize * 3 * plane)
            for (b in 0 until batchSize) {
                val img = crops[batchIndices[b]].second
                val ratio = img.cols().toFloat() / img.rows().coerceAtLeast(1)
                val resizedW = ceil(REC_H * ratio).toInt().coerceIn(1, batchW)
                Mat().useMat { resized ->
                    val interp = if (resizedW < img.cols()) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
                    Imgproc.resize(img, resized, Size(resizedW.toDouble(), REC_H.toDouble()), 0.0, 0.0, interp)
                    val bytes = ByteArray(resizedW * REC_H * 3)
                    resized.get(0, 0, bytes)
                    val bOffset = b * 3 * plane
                    val invScale = 1f / 127.5f
                    var k = 0
                    for (y in 0 until REC_H) {
                        val rowBase = y * batchW
                        for (x in 0 until resizedW) {
                            val p = rowBase + x
                            batchBuf[bOffset + p] = (bytes[k++].toInt() and 0xff) * invScale - 1f
                            batchBuf[bOffset + plane + p] = (bytes[k++].toInt() and 0xff) * invScale - 1f
                            batchBuf[bOffset + 2 * plane + p] = (bytes[k++].toInt() and 0xff) * invScale - 1f
                        }
                    }
                }
            }

            val shape = longArrayOf(batchSize.toLong(), 3L, REC_H.toLong(), batchW.toLong())
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(batchBuf), shape).use { tensor ->
                rec.run(mapOf("x" to tensor)).use { results ->
                    val outTensor = results[0] as? OnnxTensor ?: return@use
                    val outShape = outTensor.info.shape
                    if (outShape.size != 3) return@use
                    val timeSteps = outShape[1].toInt()
                    val numClasses = outShape[2].toInt()
                    val totalFloats = batchSize * timeSteps * numClasses
                    val outBuf = outTensor.floatBuffer ?: return@use
                    if (outBuf.remaining() < totalFloats) return@use
                    val outData = FloatArray(totalFloats)
                    outBuf.get(outData, 0, totalFloats)

                    for (b in 0 until batchSize) {
                        val (text, conf) = decodeCtcLogits(
                            data = outData,
                            offset = b * timeSteps * numClasses,
                            timeSteps = timeSteps,
                            numClasses = numClasses,
                            dict = dict
                        )
                        if (text.isBlank() || conf < 0.48f) continue
                        val quad = crops[batchIndices[b]].first
                        var minX = Int.MAX_VALUE
                        var minY = Int.MAX_VALUE
                        var maxX = Int.MIN_VALUE
                        var maxY = Int.MIN_VALUE
                        for (pt in quad.points) {
                            val ix = pt.x.roundToInt()
                            val iy = pt.y.roundToInt()
                            if (ix < minX) minX = ix
                            if (iy < minY) minY = iy
                            if (ix > maxX) maxX = ix
                            if (iy > maxY) maxY = iy
                        }
                        outLines += OcrLineCandidate(
                            text = text,
                            left = minX,
                            top = minY,
                            right = maxX,
                            bottom = maxY,
                            confidence = conf,
                            scriptIndex = scriptIndex
                        )
                    }
                }
            }
            pos = end
        }
        return outLines
    }
}
