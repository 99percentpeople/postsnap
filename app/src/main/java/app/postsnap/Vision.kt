package app.postsnap

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.*

private inline fun <T : Mat, R> T.using(block: (T) -> R): R = try { block(this) } finally { release() }

// Sparse Lab color + directional gradient evaluator for multi-cue scoring and sub-pixel edge fitting.
private class FrameFeatures(
    val w: Int,
    val h: Int,
    val l: ByteArray,
    val a: ByteArray,
    val b: ByteArray
) {
    private fun ch(arr: ByteArray, x: Int, y: Int): Int = arr[y * w + x].toInt() and 255

    // Directional 3x3 Sobel response along unit outward normal (nx, ny) across Lab channels.
    // Returns (normalMagnitude, alignment in 0..1) so text/lines crossing perpendicular to the card border are suppressed.
    fun edgeResponse(x: Int, y: Int, nx: Float, ny: Float): Pair<Float, Float> {
        val (mag, align, _) = signedEdgeResponse(x, y, nx, ny, 0f, 0f, 0f, 0f)
        return mag to align
    }

    // Polarity-aware directional 3x3 Sobel response in CIE Lab.
    // When (refL, refA, refB) encodes the expected inside->outside step along this edge (refMag >= 10),
    // returns polarityWeight in [0.12, 1.0] so opposite-polarity inner artwork borders and outer cast-shadow
    // edges are heavily suppressed while genuine paper borders stay sharp.
    private fun signedEdgeResponse(
        x: Int,
        y: Int,
        nx: Float,
        ny: Float,
        refL: Float,
        refA: Float,
        refB: Float,
        refMag: Float
    ): Triple<Float, Float, Float> {
        if (x <= 0 || x >= w - 1 || y <= 0 || y >= h - 1) return Triple(0f, 0f, 1f)
        val r0 = (y - 1) * w
        val r1 = y * w
        val r2 = (y + 1) * w
        val xm = x - 1
        val xp = x + 1

        fun sobel(arr: ByteArray): Pair<Float, Float> {
            val tl = arr[r0 + xm].toInt() and 255
            val tc = arr[r0 + x].toInt() and 255
            val tr = arr[r0 + xp].toInt() and 255
            val ml = arr[r1 + xm].toInt() and 255
            val mr = arr[r1 + xp].toInt() and 255
            val bl = arr[r2 + xm].toInt() and 255
            val bc = arr[r2 + x].toInt() and 255
            val br = arr[r2 + xp].toInt() and 255
            val gx = (tr + 2 * mr + br - tl - 2 * ml - bl).toFloat()
            val gy = (bl + 2 * bc + br - tl - 2 * tc - tr).toFloat()
            return gx to gy
        }

        val (lx, ly) = sobel(l)
        val (ax, ay) = sobel(a)
        val (bx, by) = sobel(b)
        val tx = -ny
        val ty = nx

        val nl = lx * nx + ly * ny
        val na = (ax * nx + ay * ny) * 1.85f
        val nb = (bx * nx + by * ny) * 1.85f
        val normalMag = sqrt(nl * nl + na * na + nb * nb)

        val tl = lx * tx + ly * ty
        val ta = (ax * tx + ay * ty) * 1.85f
        val tb = (bx * tx + by * ty) * 1.85f
        val tangentMag = sqrt(tl * tl + ta * ta + tb * tb)

        val align = normalMag / (normalMag + tangentMag + 1e-3f)
        val polarityW = if (refMag >= 10f && normalMag > 1e-3f) {
            val cosPol = (nl * refL + na * refA + nb * refB) / (normalMag * refMag)
            if (cosPol >= 0f) 0.25f + 0.75f * cosPol else 0.12f
        } else 1f
        return Triple(normalMag, align, polarityW)
    }

    // Score a candidate quad using perpendicular Lab edge alignment + consistent inside-vs-outside Lab step.
    fun scoreQuad(quad: Quad): Float {
        val pts = quad.points.map { PointF(it.x * w, it.y * h) }
        val supportRatios = FloatArray(4)
        val sideScores = FloatArray(4)
        var contrastSum = 0f
        var signedArea = 0f
        for (i in 0..3) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            signedArea += p0.x * p1.y - p1.x * p0.y
            val dx = p1.x - p0.x
            val dy = p1.y - p0.y
            val len = hypot(dx, dy)
            if (len < 24f) return 0f
            val ux = dx / len
            val uy = dy / len
            // Clockwise polygon in screen coordinates (Y down): outward normal is (uy, -ux).
            val nx = uy
            val ny = -ux

            val samples = 18
            var supported = 0
            var gradSum = 0f
            var dLSum = 0f
            var dASum = 0f
            var dBSum = 0f
            var absDeltaSum = 0f
            var contrastCount = 0

            for (s in 0 until samples) {
                val t = 0.10f + 0.80f * (s.toFloat() / (samples - 1))
                val sx = p0.x + dx * t
                val sy = p0.y + dy * t
                var bestResp = 0f
                for (off in -2..2) {
                    val px = (sx + nx * off).roundToInt()
                    val py = (sy + ny * off).roundToInt()
                    val (mag, align) = edgeResponse(px, py, nx, ny)
                    val weighted = mag * align
                    if (weighted > bestResp) bestResp = weighted
                }
                if (bestResp >= 6.5f) supported++
                gradSum += bestResp

                // Sample thin strip just inside (-4.5px) vs just outside (+6px) to reject floating halos.
                // Combine signed mean delta with mean absolute delta so full-bleed colorful postcards
                // keep strong contrast credit even when artwork hue changes along an edge.
                val ix = (sx - nx * 4.5f).roundToInt().coerceIn(0, w - 1)
                val iy = (sy - ny * 4.5f).roundToInt().coerceIn(0, h - 1)
                val ox = (sx + nx * 6.0f).roundToInt().coerceIn(0, w - 1)
                val oy = (sy + ny * 6.0f).roundToInt().coerceIn(0, h - 1)
                val dl = (ch(l, ix, iy) - ch(l, ox, oy)).toFloat()
                val da = (ch(a, ix, iy) - ch(a, ox, oy)).toFloat() * 1.65f
                val db = (ch(b, ix, iy) - ch(b, ox, oy)).toFloat() * 1.65f
                dLSum += dl
                dASum += da
                dBSum += db
                absDeltaSum += sqrt(dl * dl + da * da + db * db)
                contrastCount++
            }

            val sup = supported.toFloat() / samples
            supportRatios[i] = sup
            val meanGrad = gradSum / samples
            val strengthTerm = meanGrad / (meanGrad + 38f)
            val invC = 1f / contrastCount.coerceAtLeast(1)
            val mL = dLSum * invC
            val mA = dASum * invC
            val mB = dBSum * invC
            val consistentDelta = sqrt(mL * mL + mA * mA + mB * mB)
            val meanAbsDelta = absDeltaSum * invC
            val effectiveDelta = consistentDelta * 0.55f + meanAbsDelta * 0.45f
            val contrastTerm = effectiveDelta / (effectiveDelta + 15f)
            contrastSum += contrastTerm
            sideScores[i] = sup * 0.50f + strengthTerm * 0.25f + contrastTerm * 0.25f
        }

        val strongSides = supportRatios.count { it >= 0.30f }
        val meanSup = supportRatios.sum() * 0.25f
        val minSup = supportRatios.min()
        if (strongSides < 3 || meanSup < 0.26f || minSup < 0.08f) return 0f

        val meanSide = sideScores.sum() * 0.25f
        val minSide = sideScores.min()
        val meanContrast = contrastSum * 0.25f
        val areaFrac = (abs(signedArea) * 0.5f) / (w * h).toFloat()
        val areaFactor = 0.88f + 0.12f * min(1f, areaFrac / 0.18f)
        return (meanSide * 0.45f + minSide * 0.35f + meanContrast * 0.20f) * areaFactor
    }

    private data class Line2D(val px: Float, val py: Float, val dx: Float, val dy: Float) {
        fun intersect(other: Line2D): PointF? {
            val det = dx * other.dy - dy * other.dx
            if (abs(det) < 0.20f) return null
            val rx = other.px - px
            val ry = other.py - py
            val t = (rx * other.dy - ry * other.dx) / det
            return PointF(px + dx * t, py + dy * t)
        }
    }

    // Refine each of the 4 sides via polarity-aware 1D perpendicular gradient peaks + sub-pixel parabolic fit
    // + RANSAC + Huber IRLS line fit, then re-intersect the 4 refined lines to lock corners to sub-pixel precision.
    // Signed edge polarity suppresses inner artwork frames (white-bordered cards) and cast drop shadows,
    // while Huber IRLS eliminates frame-to-frame discrete inlier wobble.
    fun refineQuad(quad: Quad, isNeural: Boolean = false, radiusOverride: Int? = null): Quad {
        val baseScore = scoreQuad(quad)
        val pts = quad.points.map { PointF(it.x * w, it.y * h) }
        val numSamples = if (isNeural) 28 else 24
        val radius = radiusOverride ?: if (isNeural) 11 else 7
        val minPeak = if (isNeural) 7.5f else 6.0f
        val minValidCount = if (isNeural) 10 else 8
        val maxSlope = if (radiusOverride != null) (radiusOverride * 1.4f).coerceAtLeast(6f) else if (isNeural) 14f else 11f
        val maxIntercept = if (radiusOverride != null) (radiusOverride * 0.92f).coerceAtLeast(4.5f) else if (isNeural) 10.5f else 6.5f
        val minInlierFloor = if (isNeural) 9 else 7
        val minInlierFrac = if (isNeural) 0.52f else 0.45f
        val maxCornerShift = if (radiusOverride != null) 0.024f else if (isNeural) 0.048f else 0.048f
        val proxSigma = (radius * 0.78f).coerceAtLeast(3.0f)

        val lines = Array(4) { i ->
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val dx = p1.x - p0.x
            val dy = p1.y - p0.y
            val len = hypot(dx, dy).coerceAtLeast(1f)
            val ux = dx / len
            val uy = dy / len
            val nx = uy
            val ny = -ux
            val fallbackLine = Line2D((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f, ux, uy)

            // Estimate consistent inside->outside Lab step along this side so opposite-polarity
            // inner borders and outer drop-shadow edges are suppressed during peak search.
            var dLSum = 0f
            var dASum = 0f
            var dBSum = 0f
            var absStepSum = 0f
            val stepProbe = (radius * 0.55f).coerceIn(4.5f, 7.5f)
            val refSamples = 14
            for (s in 0 until refSamples) {
                val t = 0.14f + 0.72f * (s.toFloat() / (refSamples - 1))
                val sx = p0.x + dx * t
                val sy = p0.y + dy * t
                val ix = (sx - nx * stepProbe).roundToInt().coerceIn(0, w - 1)
                val iy = (sy - ny * stepProbe).roundToInt().coerceIn(0, h - 1)
                val ox = (sx + nx * (stepProbe + 1.5f)).roundToInt().coerceIn(0, w - 1)
                val oy = (sy + ny * (stepProbe + 1.5f)).roundToInt().coerceIn(0, h - 1)
                val dl = (ch(l, ox, oy) - ch(l, ix, iy)).toFloat()
                val da = (ch(a, ox, oy) - ch(a, ix, iy)).toFloat() * 1.85f
                val db = (ch(b, ox, oy) - ch(b, ix, iy)).toFloat() * 1.85f
                dLSum += dl
                dASum += da
                dBSum += db
                absStepSum += sqrt(dl * dl + da * da + db * db)
            }
            val invRef = 1f / refSamples
            val refL = dLSum * invRef
            val refA = dASum * invRef
            val refB = dBSum * invRef
            val rawRefMag = sqrt(refL * refL + refA * refA + refB * refB)
            val meanAbsStep = absStepSum * invRef
            // Only enforce directional polarity suppression when the inside->outside step is genuinely
            // consistent along the edge; full-bleed colorful artwork flips polarity along a single border.
            val refMag = if (meanAbsStep > 1e-3f && rawRefMag / meanAbsStep >= 0.58f) rawRefMag else 0f

            val respBuf = FloatArray(radius * 2 + 1)
            val peaksT = FloatArray(numSamples)
            val peaksD = FloatArray(numSamples)
            val peaksR = FloatArray(numSamples)
            var count = 0

            for (s in 0 until numSamples) {
                val t = 0.10f + 0.80f * (s.toFloat() / (numSamples - 1))
                val sx = p0.x + dx * t
                val sy = p0.y + dy * t
                var bestIdx = -1
                var bestVal = 0f
                for (k in -radius..radius) {
                    val px = (sx + nx * k).roundToInt()
                    val py = (sy + ny * k).roundToInt()
                    val (mag, align, polW) = signedEdgeResponse(px, py, nx, ny, refL, refA, refB, refMag)
                    val z = k / proxSigma
                    val proxW = 0.78f + 0.22f * exp(-0.5f * z * z)
                    val r = mag * align * align * polW * proxW
                    respBuf[k + radius] = r
                    if (r > bestVal) {
                        bestVal = r
                        bestIdx = k + radius
                    }
                }
                if (bestIdx < 0 || bestVal < minPeak) continue
                var subOffset = (bestIdx - radius).toFloat()
                if (bestIdx in 1 until (respBuf.size - 1)) {
                    val rPrev = respBuf[bestIdx - 1]
                    val rCur = respBuf[bestIdx]
                    val rNext = respBuf[bestIdx + 1]
                    val denom = rPrev - 2f * rCur + rNext
                    if (abs(denom) > 1e-3f) {
                        subOffset += (0.5f * (rPrev - rNext) / denom).coerceIn(-0.5f, 0.5f)
                    }
                }
                peaksT[count] = t - 0.5f
                peaksD[count] = subOffset
                peaksR[count] = bestVal
                count++
            }

            if (count < minValidCount) return@Array fallbackLine
            val sortedR = peaksR.copyOf(count).also { it.sort() }
            val threshold = max(minPeak, sortedR[count / 2] * 0.30f)
            val vt = FloatArray(count)
            val vd = FloatArray(count)
            val vr = FloatArray(count)
            var vc = 0
            for (k in 0 until count) {
                if (peaksR[k] >= threshold) {
                    vt[vc] = peaksT[k]
                    vd[vc] = peaksD[k]
                    vr[vc] = peaksR[k]
                    vc++
                }
            }
            if (vc < minValidCount) return@Array fallbackLine

            // Deterministic 1D RANSAC for d(t) = slope * t + intercept
            var bestInliers = 0
            var bestScore = -1f
            var bestSlope = 0f
            var bestIntercept = 0f
            val step = max(1, vc / 10)
            for (a in 0 until vc step step) {
                for (b in a + 2 until vc step step) {
                    val dt = vt[b] - vt[a]
                    if (abs(dt) < 0.22f) continue
                    val sl = (vd[b] - vd[a]) / dt
                    if (abs(sl) > maxSlope + 1f) continue
                    val ic = vd[a] - sl * vt[a]
                    var inliers = 0
                    var score = 0f
                    for (k in 0 until vc) {
                        val err = abs(vd[k] - (sl * vt[k] + ic))
                        if (err <= 1.6f) {
                            inliers++
                            score += 1.6f - err
                        }
                    }
                    if (inliers > bestInliers || (inliers == bestInliers && score > bestScore)) {
                        bestInliers = inliers
                        bestScore = score
                        bestSlope = sl
                        bestIntercept = ic
                    }
                }
            }
            if (bestInliers < max(minInlierFloor, (vc * minInlierFrac).toInt())) return@Array fallbackLine

            // Huber IRLS refit over consensus inliers for smooth, deterministic frame-to-frame convergence.
            var slope = bestSlope
            var intercept = bestIntercept
            val huberDelta = 1.05f
            repeat(3) {
                var sumW = 0f; var sumT = 0f; var sumD = 0f; var sumTT = 0f; var sumTD = 0f; var nIn = 0
                for (k in 0 until vc) {
                    val err = abs(vd[k] - (slope * vt[k] + intercept))
                    if (err <= 2.8f) {
                        val h = if (err <= huberDelta) 1f else huberDelta / err
                        val wK = h * sqrt(vr[k]).coerceAtMost(12f)
                        sumW += wK
                        sumT += wK * vt[k]
                        sumD += wK * vd[k]
                        sumTT += wK * vt[k] * vt[k]
                        sumTD += wK * vt[k] * vd[k]
                        nIn++
                    }
                }
                val denom = sumW * sumTT - sumT * sumT
                if (nIn < 6 || abs(denom) < 1e-5f || sumW < 1e-5f) return@Array fallbackLine
                slope = (sumW * sumTD - sumT * sumD) / denom
                intercept = (sumD - slope * sumT) / sumW
            }
            if (abs(intercept) > maxIntercept || abs(slope) > maxSlope) return@Array fallbackLine

            val midX = (p0.x + p1.x) * 0.5f + nx * intercept
            val midY = (p0.y + p1.y) * 0.5f + ny * intercept
            val rdx = dx + nx * slope
            val rdy = dy + ny * slope
            val rLen = hypot(rdx, rdy).coerceAtLeast(1f)
            Line2D(midX, midY, rdx / rLen, rdy / rLen)
        }

        val c0 = lines[3].intersect(lines[0]) ?: return quad
        val c1 = lines[0].intersect(lines[1]) ?: return quad
        val c2 = lines[1].intersect(lines[2]) ?: return quad
        val c3 = lines[2].intersect(lines[3]) ?: return quad
        val refinedPx = listOf(c0, c1, c2, c3)
        val margin = if (isNeural) 0.5f else 1f
        if (refinedPx.any { it.x < margin || it.x > w - margin || it.y < margin || it.y > h - margin }) return quad

        val refinedNorm = refinedPx.map { PointF(it.x / w, it.y / h) }
        if (!isValidConvexQuad(refinedNorm)) return quad
        for (i in 0..3) {
            if (refinedNorm[i].distance(quad.points[i]) > maxCornerShift) return quad
        }
        val refined = Quad(refinedNorm)
        val newScore = scoreQuad(refined)
        return if (isNeural) {
            if (baseScore < 0.05f || newScore >= baseScore * 0.82f) refined else quad
        } else {
            if (newScore >= baseScore * 0.85f) refined else quad
        }
    }
}

object Vision {
    val loaded by lazy { OpenCVLoader.initLocal() }

    private fun corners(contour: MatOfPoint, width: Double, height: Double): Quad? {
        val area = Imgproc.contourArea(contour)
        if (area < width * height * .020 || area > width * height * .96) return null
        val points = MatOfPoint2f(*contour.toArray()).using { source ->
            MatOfPoint2f().using { approx ->
                val perimeter = Imgproc.arcLength(source, true)
                var chosen: List<Point>? = null
                for (eps in doubleArrayOf(0.022, 0.032)) {
                    Imgproc.approxPolyDP(source, approx, eps * perimeter, true)
                    if (approx.total() == 4L && area >= Imgproc.contourArea(approx) * 0.76) {
                        chosen = approx.toList()
                        break
                    }
                }
                if (chosen == null) {
                    val pts = contour.toArray()
                    MatOfInt().using { hull ->
                        Imgproc.convexHull(contour, hull)
                        source.fromList(hull.toArray().map { pts[it] })
                    }
                    if (area >= Imgproc.contourArea(source) * 0.76) {
                        val hullPerim = Imgproc.arcLength(source, true)
                        for (eps in doubleArrayOf(0.028, 0.042)) {
                            Imgproc.approxPolyDP(source, approx, eps * hullPerim, true)
                            if (approx.total() == 4L && area >= Imgproc.contourArea(approx) * 0.74) {
                                chosen = approx.toList()
                                break
                            }
                        }
                    }
                }
                chosen ?: return null
            }
        }
        if (points.any { it.x < 2.5 || it.y < 2.5 || it.x > width - 2.5 || it.y > height - 2.5 }) return null
        val cx = points.sumOf { it.x } / 4
        val cy = points.sumOf { it.y } / 4
        val sorted = points.sortedBy { atan2(it.y - cy, it.x - cx) }
        val start = sorted.indices.minBy { sorted[it].x + sorted[it].y }
        val p = List(4) { sorted[(start + it) % 4] }
        val minEdge = max(32.0, min(width, height) * 0.055)
        val lengths = p.indices.map { i ->
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            val length = hypot(b.x - a.x, b.y - a.y)
            val next = hypot(c.x - b.x, c.y - b.y)
            val cosine = ((b.x - a.x) * (c.x - b.x) + (b.y - a.y) * (c.y - b.y)) / (length * next)
            if (length < minEdge || abs(cosine) > 0.62) return null
            length
        }
        val ratio = (lengths[0] + lengths[2]) / (lengths[1] + lengths[3])
        if (max(ratio, 1 / ratio) > 3.25) return null
        for (i in 0..1) if (lengths[i] / lengths[i + 2] !in 0.42..2.38) return null
        return Quad(p.map { PointF((it.x / width).toFloat(), (it.y / height).toFloat()) })
    }

    private fun collectFromMask(mask: Mat, closeSize: Double, width: Double, height: Double, out: MutableList<Quad>) {
        Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(closeSize, closeSize)).using { kernel ->
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
            val contours = mutableListOf<MatOfPoint>()
            try {
                Mat().using { Imgproc.findContours(mask, contours, it, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE) }
                for (shape in contours) {
                    corners(shape, width, height)?.let { out += it }
                }
            } finally {
                contours.forEach { it.release() }
            }
        }
    }

    private fun channelStdDev(channel: Mat): Double {
        val mean = MatOfDouble()
        val std = MatOfDouble()
        return try {
            Core.meanStdDev(channel, mean, std)
            std.get(0, 0)?.firstOrNull() ?: 0.0
        } finally {
            mean.release()
            std.release()
        }
    }

    private fun findCandidates(labL: Mat, labA: Mat, labB: Mat): List<Quad> {
        // Run heavy classical contour/LSD discovery at <=512px (~2x faster on CPU);
        // normalized quads are then scored & sub-pixel refined on the full 768px Lab planes.
        val scale = min(1.0, 512.0 / max(labL.cols(), labL.rows()))
        if (scale < 0.95) {
            return Mat().using { sL ->
                Mat().using { sA ->
                    Mat().using { sB ->
                        Imgproc.resize(labL, sL, Size(), scale, scale, Imgproc.INTER_AREA)
                        Imgproc.resize(labA, sA, Size(), scale, scale, Imgproc.INTER_AREA)
                        Imgproc.resize(labB, sB, Size(), scale, scale, Imgproc.INTER_AREA)
                        findCandidatesScaled(sL, sA, sB)
                    }
                }
            }
        }
        return findCandidatesScaled(labL, labA, labB)
    }

    private fun findCandidatesScaled(labL: Mat, labA: Mat, labB: Mat): List<Quad> {
        val found = mutableListOf<Quad>()
        val w = labL.cols().toDouble()
        val h = labL.rows().toDouble()

        Mat().using { cleanL ->
            Mat().using { softL ->
                Mat().using { mask ->
                    // Median filter erases printed text, stamps, and desk wood grain while preserving sharp straight borders.
                    Imgproc.medianBlur(labL, cleanL, 9)
                    Imgproc.GaussianBlur(labL, softL, Size(5.0, 5.0), 0.0)

                    // 1. Text-suppressed luminance edges, Otsu, and local adaptive threshold
                    Imgproc.Canny(cleanL, mask, 24.0, 74.0)
                    collectFromMask(mask, 5.0, w, h, found)

                    Imgproc.Canny(cleanL, mask, 8.0, 24.0)
                    collectFromMask(mask, 7.0, w, h, found)

                    Imgproc.threshold(cleanL, mask, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
                    collectFromMask(mask, 5.0, w, h, found)

                    Imgproc.threshold(cleanL, mask, 0.0, 255.0, Imgproc.THRESH_BINARY_INV + Imgproc.THRESH_OTSU)
                    collectFromMask(mask, 5.0, w, h, found)

                    Imgproc.adaptiveThreshold(
                        cleanL, mask, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C,
                        Imgproc.THRESH_BINARY_INV, 41, 4.5
                    )
                    collectFromMask(mask, 5.0, w, h, found)

                    // 2. Soft-focus & finer-scale luminance edges (preserves rounded-corner PVC/membership cards & pale paper)
                    Mat().using { fineL ->
                        Imgproc.medianBlur(labL, fineL, 5)
                        Imgproc.Canny(fineL, mask, 14.0, 44.0)
                        collectFromMask(mask, 5.0, w, h, found)
                    }
                    Imgproc.Canny(softL, mask, 30.0, 90.0)
                    collectFromMask(mask, 5.0, w, h, found)

                    Imgproc.Canny(softL, mask, 6.0, 17.0)
                    collectFromMask(mask, 9.0, w, h, found)

                    // 3. True perspective 4-line intersections on text-suppressed luminance
                    found += Edges.find(cleanL)

                    // 4. Lab chroma channels (detects colored postcards on isoluminant desks where gray fails completely!)
                    val stdA = channelStdDev(labA)
                    val stdB = channelStdDev(labB)
                    if (stdA > 5.0) {
                        Mat().using { cleanA ->
                            Imgproc.medianBlur(labA, cleanA, 7)
                            Imgproc.Canny(cleanA, mask, 16.0, 48.0)
                            collectFromMask(mask, 5.0, w, h, found)
                            Imgproc.threshold(cleanA, mask, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
                            collectFromMask(mask, 5.0, w, h, found)
                            if (stdA >= stdB && stdA > 8.0) found += Edges.find(cleanA)
                        }
                    }
                    if (stdB > 5.0) {
                        Mat().using { cleanB ->
                            Imgproc.medianBlur(labB, cleanB, 7)
                            Imgproc.Canny(cleanB, mask, 16.0, 48.0)
                            collectFromMask(mask, 5.0, w, h, found)
                            Imgproc.threshold(cleanB, mask, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
                            collectFromMask(mask, 5.0, w, h, found)
                            if (stdB > stdA && stdB > 8.0) found += Edges.find(cleanB)
                        }
                    }
                }
            }
        }
        return found
    }

    private fun warp(
        source: Mat,
        quad: Quad,
        output: Mat,
        maxSize: Int,
        optics: CameraOptics? = null,
        forcedRatio: Double? = null,
        preserveForcedOrientation: Boolean = false
    ) {
        val p = quad.points.map { Point(it.x.toDouble() * source.cols(), it.y.toDouble() * source.rows()) }
        val (width, height) = CardGeometry.size(
            quad, source.cols(), source.rows(), maxSize, optics, forcedRatio, preserveForcedOrientation
        )
        val w = width.toDouble()
        val h = height.toDouble()
        val interp = if (maxSize > 256) Imgproc.INTER_CUBIC else Imgproc.INTER_LINEAR
        MatOfPoint2f(*p.toTypedArray()).using { src ->
            MatOfPoint2f(Point(), Point(w - 1, 0.0), Point(w - 1, h - 1), Point(0.0, h - 1)).using { dst ->
                Imgproc.getPerspectiveTransform(src, dst).using {
                    Imgproc.warpPerspective(source, output, it, Size(w, h), interp)
                }
            }
        }
    }

    fun crop(
        rgba: Mat,
        quad: Quad,
        maxSize: Int = 2400,
        optics: CameraOptics? = null,
        forcedRatio: Double? = null,
        preserveForcedOrientation: Boolean = false
    ): Bitmap = Mat().using { output ->
        warp(rgba, quad, output, maxSize, optics, forcedRatio, preserveForcedOrientation)
        Bitmap.createBitmap(output.cols(), output.rows(), Bitmap.Config.ARGB_8888).also {
            Utils.matToBitmap(output, it)
        }
    }

    // Cards collected before back signatures were stored are upgraded only on swap.
    fun savedSignature(image: Bitmap): Signature {
        check(loaded)
        return Mat().using { full ->
            Utils.bitmapToMat(image, full)
            signature(full)
        }
    }

    private fun signature(rgba: Mat): Signature = Mat().using { patch ->
        val size = Signature.SIZE.toDouble()
        Imgproc.resize(rgba, patch, Size(size, size), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(patch, patch, Imgproc.COLOR_RGBA2RGB)
        val bytes = ByteArray(Signature.SIZE * Signature.SIZE * 3)
        patch.get(0, 0, bytes)
        val grid = CardPattern.SIZE.toDouble()
        Imgproc.resize(rgba, patch, Size(grid, grid), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(patch, patch, Imgproc.COLOR_RGBA2GRAY)
        val gray = ByteArray(CardPattern.SIZE * CardPattern.SIZE)
        patch.get(0, 0, gray)
        Signature(bytes, CardPattern(gray))
    }

    // Apply the shared viewport first. Detect on a small upright copy, then map
    // the selected corners back to the full buffer without rotating the whole JPEG.
    fun selectedCrop(image: ImageProxy, target: Target, optics: CameraOptics?): Bitmap? =
        selectedCapture(image, target, optics)?.let {
            it.source.recycle()
            it.crop
        }

    fun selectedCapture(
        image: ImageProxy,
        target: Target,
        optics: CameraOptics?,
        flashLit: Boolean = false
    ): CapturedCard? = Mat().using { raw ->
        val bitmap = image.toBitmap()
        try { Utils.bitmapToMat(bitmap, raw) } finally { bitmap.recycle() }
        val rect = image.cropRect
        // Adjust pixel focal ratio if ImageProxy.cropRect cropped along the longer axis of the frame.
        val fullLong = max(image.width, image.height).toDouble()
        val cropLong = max(rect.width(), rect.height()).toDouble().coerceAtLeast(1.0)
        val adjustedOptics = if (optics != null && fullLong > cropLong + 1.0) {
            val scale = fullLong / cropLong
            optics.copy(
                focalMm = optics.focalMm * scale,
                calibratedFocalRatio = optics.calibratedFocalRatio?.times(scale)
            )
        } else optics
        raw.submat(rect.top, rect.bottom, rect.left, rect.right).using {
            selectedCapture(it, image.imageInfo.rotationDegrees, target, adjustedOptics, flashLit)
        }
    }

    fun selectedCrop(raw: Mat, rotation: Int, target: Target, optics: CameraOptics? = null): Bitmap? =
        selectedCapture(raw, rotation, target, optics)?.let {
            it.source.recycle()
            it.crop
        }

    // Two-stage ROI DocAligner + high-res (1280px) polarity-aware Lab edge refinement for
    // imported photos and manual crop refinement.
    internal fun polishQuadForCrop(upright: Mat, coarse: Quad): Quad {
        val candidate = DocAligner.detectInRoi(upright, coarse)
            ?.takeIf { it.minConfidence >= 0.32f }
            ?.quad
            ?: coarse
        return refineQuadOnUpright(upright, candidate, maxDim = 1280, isNeural = true)
    }

    private fun buildFrameFeatures(upright: Mat, maxDim: Int = 1024): FrameFeatures = Mat().using { small ->
        val scale = min(1.0, maxDim.toDouble() / max(upright.rows(), upright.cols()))
        val base = if (scale < 0.995) {
            Imgproc.resize(upright, small, Size(), scale, scale, Imgproc.INTER_AREA)
            small
        } else upright
        Mat().using { rgb ->
            Mat().using { lab ->
                Imgproc.cvtColor(base, rgb, Imgproc.COLOR_RGBA2RGB)
                Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
                val channels = mutableListOf<Mat>()
                Core.split(lab, channels)
                try {
                    val w = channels[0].cols()
                    val h = channels[0].rows()
                    val nPx = w * h
                    FrameFeatures(
                        w,
                        h,
                        ByteArray(nPx).also { channels[0].get(0, 0, it) },
                        ByteArray(nPx).also { channels[1].get(0, 0, it) },
                        ByteArray(nPx).also { channels[2].get(0, 0, it) }
                    )
                } finally {
                    channels.forEach { it.release() }
                }
            }
        }
    }

    private fun refineQuadOnUpright(
        upright: Mat,
        quad: Quad,
        maxDim: Int = 1280,
        isNeural: Boolean = true,
        radiusOverride: Int? = null
    ): Quad = buildFrameFeatures(upright, maxDim).refineQuad(quad, isNeural = isNeural, radiusOverride = radiusOverride)

    private fun rotateUprightMat(src: Mat, rotation: Int, dst: Mat) {
        when (rotation) {
            90 -> Core.rotate(src, dst, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(src, dst, Core.ROTATE_180)
            270 -> Core.rotate(src, dst, Core.ROTATE_90_COUNTERCLOCKWISE)
            else -> src.copyTo(dst)
        }
    }

    fun selectedCapture(
        raw: Mat,
        rotation: Int,
        target: Target,
        optics: CameraOptics? = null,
        flashLit: Boolean = false
    ): CapturedCard? = Mat().using { scaled ->
        val tStart = SystemClock.elapsedRealtime()
        val factor = min(1.0, 1024.0 / max(raw.cols(), raw.rows()))
        Imgproc.resize(raw, scaled, Size(), factor, factor, Imgproc.INTER_AREA)
        Mat().using { upright ->
            rotateUprightMat(scaled, rotation, upright)
            val original = target.quad
            fun sameAppearance(q: Quad, sig: Signature, maxDist: Int): Boolean {
                if (target.signature.sameTrack(sig, maxDistance = maxDist)) return true
                if (!flashLit) return false
                // Under a dark->flash pulse, average luminance can jump > 100 levels (beyond Signature's +-40 clamp).
                // Rely on illumination-invariant local contrast agreement or tight geometric lock.
                val a = target.signature.pattern
                val b = sig.pattern
                if (a != null && b != null && a.usable && b.usable && a.agreement(b, tracking = true) >= 0.30f) {
                    return true
                }
                return q.overlaps(original) >= .75f
            }
            fun matchesTarget(q: Quad, sig: Signature, maxDist: Int = 26): Boolean =
                q.overlaps(original) > .55f &&
                    abs(q.cx - original.cx) < .10f && abs(q.cy - original.cy) < .10f &&
                    (q.right - q.left) / (original.right - original.left).coerceAtLeast(1e-4f) in .74f..1.34f &&
                    (q.bottom - q.top) / (original.bottom - original.top).coerceAtLeast(1e-4f) in .74f..1.34f &&
                    sameAppearance(q, sig, maxDist)

            fun quadSignature(q: Quad): Signature = Mat().using { patch ->
                warp(upright, q, patch, 120)
                signature(patch)
            }

            // Build CIE Lab features once on the 1024px upright frame and reuse across all fallback paths.
            val features = buildFrameFeatures(upright, maxDim = 1024)

            // Re-localize on the actual captured HD frame FIRST via padded ROI DocAligner (~45ms on ORT)
            // + sub-pixel Lab edge lock so tap/flash shutter lag never crops a shifted stale box.
            val directRefined = features.refineQuad(original, isNeural = true)
            val directSig = quadSignature(directRefined)
            val roiRefined = DocAligner.detectInRoi(upright, original)
                ?.takeIf { it.minConfidence >= 0.22f && it.meanConfidence >= 0.34f }
                ?.let { n ->
                    val r = features.refineQuad(n.quad, isNeural = true)
                    r.takeIf { matchesTarget(it, quadSignature(it), maxDist = 28) }
                }
            val matchedQuad = roiRefined
                ?: directRefined.takeIf { directRefined.overlaps(original) >= .75f && matchesTarget(directRefined, directSig, maxDist = 24) }
                ?: DocAligner.detect(upright)?.let { n ->
                    val r = features.refineQuad(n.quad, isNeural = true)
                    r.takeIf { matchesTarget(it, quadSignature(it), maxDist = 28) }
                }
                ?: directRefined.takeIf { matchesTarget(it, directSig, maxDist = 28) }
                ?: detect(upright)
                    .filter { matchesTarget(it.quad, it.signature) }
                    .maxByOrNull { it.quad.overlaps(original) }
                    ?.quad
                ?: return null

            val tLocate = SystemClock.elapsedRealtime() - tStart
            val points = matchedQuad.points.map { p ->
                when (rotation) {
                    90 -> PointF(p.y, 1 - p.x)
                    180 -> PointF(1 - p.x, 1 - p.y)
                    270 -> PointF(1 - p.y, p.x)
                    else -> p
                }
            }
            val rawOptics = optics?.let { o ->
                o.gravity?.let { g -> o.copy(gravity = g.rotatedForRawBuffer(rotation)) } ?: o
            }
            val rawQuad = Quad(points)
            val geoDebug = CardGeometry.resolve(rawQuad, raw.cols(), raw.rows(), rawOptics).debugSummary
            val cropped = crop(raw, rawQuad, 4096, rawOptics)
            // Keep HD upright source (capped at 2400px, matching CropEditor output) to avoid 33MB copies & GC stalls.
            val source = Mat().using { srcScaled ->
                val srcFactor = min(1.0, 2400.0 / max(raw.cols(), raw.rows()))
                val base = if (srcFactor < 0.999) {
                    Imgproc.resize(raw, srcScaled, Size(), srcFactor, srcFactor, Imgproc.INTER_AREA)
                    srcScaled
                } else raw
                Mat().using { fullUpright ->
                    rotateUprightMat(base, rotation, fullUpright)
                    Bitmap.createBitmap(fullUpright.cols(), fullUpright.rows(), Bitmap.Config.ARGB_8888).also {
                        Utils.matToBitmap(fullUpright, it)
                    }
                }
            }
            val qStr = matchedQuad.points.joinToString(";") { pt -> "${"%.3f".format(pt.x)},${"%.3f".format(pt.y)}" }
            android.util.Log.i(
                "PostSnapCamera",
                "HD capture raw=${raw.cols()}x${raw.rows()} -> crop=${cropped.width}x${cropped.height} locate=${tLocate}ms total=${SystemClock.elapsedRealtime() - tStart}ms | $geoDebug | q=[$qStr]"
            )
            CapturedCard(cropped, source, matchedQuad, optics)
        }
    }

    fun cropBitmap(
        bitmap: Bitmap,
        quad: Quad,
        maxSize: Int = 2400,
        forcedRatio: Double? = null,
        optics: CameraOptics? = null,
        preserveForcedOrientation: Boolean = false
    ): Bitmap {
        check(loaded)
        return Mat().using { mat ->
            Utils.bitmapToMat(bitmap, mat)
            crop(mat, quad, maxSize, optics = optics, forcedRatio = forcedRatio, preserveForcedOrientation = preserveForcedOrientation)
        }
    }

    fun detect(
        rgba: Mat,
        tracking: Motion? = null,
        runClassical: Boolean = true,
        onLight: (Int) -> Unit = {}
    ): List<Detection> = Mat().using { small ->
        val scale = min(1.0, 768.0 / max(rgba.rows(), rgba.cols()))
        Imgproc.resize(rgba, small, Size(), scale, scale, Imgproc.INTER_AREA)
        Mat().using { rgb ->
            Mat().using { lab ->
                Imgproc.cvtColor(small, rgb, Imgproc.COLOR_RGBA2RGB)
                Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
                val channels = mutableListOf<Mat>()
                Core.split(lab, channels)
                try {
                    val labL = channels[0]
                    val labA = channels[1]
                    val labB = channels[2]
                    val w = labL.cols()
                    val h = labL.rows()
                    val nPx = w * h
                    val lBytes = ByteArray(nPx).also { labL.get(0, 0, it) }
                    val aBytes = ByteArray(nPx).also { labA.get(0, 0, it) }
                    val bBytes = ByteArray(nPx).also { labB.get(0, 0, it) }
                    val features = FrameFeatures(w, h, lBytes, aBytes, bBytes)

                    // Measure paper luminance consistently across the central 75% of the frame.
                    labL.submat(h / 8, h * 7 / 8, w / 8, w * 7 / 8).using { region ->
                        Mat().using { light ->
                            Imgproc.resize(region, light, Size(24.0, 24.0), 0.0, 0.0, Imgproc.INTER_AREA)
                            val data = ByteArray(24 * 24)
                            light.get(0, 0, data)
                            val histogram = IntArray(256)
                            data.forEach { histogram[it.toInt() and 255]++ }
                            var remaining = data.size / 10
                            for (level in 255 downTo 0) {
                                remaining -= histogram[level]
                                if (remaining <= 0) {
                                    onLight(level)
                                    break
                                }
                            }
                        }
                    }

                    // 1. Primary neural corner localization (DocAligner LCNet100) + narrow-band Lab sub-pixel lock.
                    val neural = DocAligner.detect(small)

                    // 2. Fuse neural primary detection with optional classical multi-card / fallback proposals.
                    data class ScoredQuad(
                        val score: Float,
                        val quad: Quad,
                        val area: Float,
                        val refined: Boolean = false,
                        val neuralMinConf: Float = 0f
                    )
                    fun quadArea(q: Quad): Float {
                        var sum = 0f
                        for (i in 0..3) {
                            val a = q.points[i]
                            val b = q.points[(i + 1) % 4]
                            sum += a.x * b.y - b.x * a.y
                        }
                        return abs(sum) * 0.5f
                    }

                    val existingTargets = tracking?.targets.orEmpty()
                    val winners = mutableListOf<ScoredQuad>()
                    if (neural != null) {
                        val refinedNeural = features.refineQuad(neural.quad, isNeural = true)
                        val physicalScore = features.scoreQuad(refinedNeural)
                        val overlapsLocked = existingTargets.any { it.hits >= 2 && it.quad.overlaps(refinedNeural) >= 0.65f }
                        val strongNeural = neural.minConfidence >= 0.26f && neural.meanConfidence >= 0.38f
                        val corroboratedNeural = neural.minConfidence >= DocAligner.MIN_THRESHOLD && physicalScore >= 0.16f
                        // Hysteresis: a card already locked on screen stays tracked across brief confidence dips.
                        val heldNeural = overlapsLocked && neural.minConfidence >= 0.14f && neural.meanConfidence >= 0.24f
                        if (strongNeural || corroboratedNeural || heldNeural) {
                            val fusedScore = max(physicalScore, 0.72f + neural.meanConfidence * 0.25f)
                            winners += ScoredQuad(
                                score = fusedScore,
                                quad = refinedNeural,
                                area = quadArea(refinedNeural),
                                refined = true,
                                neuralMinConf = neural.minConfidence
                            )
                        }
                    }

                    // Skip heavy 14-pass classical contour/LSD discovery on steady single-card neural frames (~4x faster!),
                    // while running classical immediately whenever neural misses, multi-card is active, or periodically.
                    val shouldRunClassical = runClassical || winners.isEmpty() || existingTargets.size >= 2
                    val rawCandidates = if (shouldRunClassical) findCandidates(labL, labA, labB) else emptyList()

                    val scored = rawCandidates
                        .map { q -> ScoredQuad(features.scoreQuad(q), q, quadArea(q)) }
                        .filter { it.score >= 0.20f }
                        .sortedByDescending { it.score }
                    for (cand in scored) {
                        val overlapping = winners.filter { wq ->
                            val ov = max(wq.quad.overlaps(cand.quad), cand.quad.overlaps(wq.quad))
                            ov > if (wq.neuralMinConf > 0f) 0.32f else 0.42f
                        }
                        if (overlapping.isEmpty()) {
                            if (winners.size < 8) winners += cand
                        } else {
                            // If every overlapping winner is an inner graphic nested inside this valid outer card, replace them!
                            val enclosesAll = overlapping.all { inner ->
                                if (inner.neuralMinConf >= 0.35f) false
                                else cand.area > inner.area * 1.40f &&
                                    inner.quad.overlaps(cand.quad) >= 0.80f &&
                                    cand.score >= (if (inner.neuralMinConf > 0f) 0.56f else 0.38f) &&
                                    cand.score >= inner.score * 0.68f
                            }
                            if (enclosesAll) {
                                winners.removeAll(overlapping)
                                winners += cand
                            }
                        }
                    }

                    // 4. Sub-pixel edge line refinement locks remaining classical winners onto exact paper boundaries.
                    val refined = winners.sortedByDescending { it.score }.map { wq ->
                        if (wq.refined) wq.quad else features.refineQuad(wq.quad, isNeural = false)
                    }

                    fun describe(quad: Quad): Detection = Mat().using { patch ->
                        warp(small, quad, patch, 120)
                        Detection(quad, signature(patch))
                    }
                    val detections = refined.map(::describe)
                    tracking?.update(labL, detections) { shifted ->
                        describe(features.refineQuad(shifted, isNeural = false, radiusOverride = 5))
                    }
                    detections
                } finally {
                    channels.forEach { it.release() }
                }
            }
        }
    }

    // Fast detect-then-track step (~8ms): advances locked targets via LK optical flow + narrow-band
    // polarity-aware Lab edge lock at 25-30 FPS between heavier neural/classical discovery keyframes.
    // Returns true if a target was lost and an immediate discovery frame should run next.
    internal fun trackStep(rgba: Mat, tracking: Motion, onLight: (Int) -> Unit = {}): Boolean = Mat().using { small ->
        val scale = min(1.0, 768.0 / max(rgba.rows(), rgba.cols()))
        Imgproc.resize(rgba, small, Size(), scale, scale, Imgproc.INTER_AREA)
        Mat().using { rgb ->
            Mat().using { lab ->
                Imgproc.cvtColor(small, rgb, Imgproc.COLOR_RGBA2RGB)
                Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
                val channels = mutableListOf<Mat>()
                Core.split(lab, channels)
                try {
                    val labL = channels[0]
                    val labA = channels[1]
                    val labB = channels[2]
                    val w = labL.cols()
                    val h = labL.rows()
                    val nPx = w * h
                    val features = FrameFeatures(
                        w,
                        h,
                        ByteArray(nPx).also { labL.get(0, 0, it) },
                        ByteArray(nPx).also { labA.get(0, 0, it) },
                        ByteArray(nPx).also { labB.get(0, 0, it) }
                    )
                    labL.submat(h / 8, h * 7 / 8, w / 8, w * 7 / 8).using { region ->
                        Mat().using { light ->
                            Imgproc.resize(region, light, Size(24.0, 24.0), 0.0, 0.0, Imgproc.INTER_AREA)
                            val data = ByteArray(24 * 24)
                            light.get(0, 0, data)
                            val histogram = IntArray(256)
                            data.forEach { histogram[it.toInt() and 255]++ }
                            var remaining = data.size / 10
                            for (level in 255 downTo 0) {
                                remaining -= histogram[level]
                                if (remaining <= 0) {
                                    onLight(level)
                                    break
                                }
                            }
                        }
                    }
                    fun describe(quad: Quad): Detection = Mat().using { patch ->
                        warp(small, quad, patch, 120)
                        Detection(quad, signature(patch))
                    }
                    tracking.trackOnly(labL) { shifted ->
                        val refined = features.refineQuad(shifted, isNeural = false, radiusOverride = 5)
                        val chosen = if (features.scoreQuad(refined) >= features.scoreQuad(shifted) * 0.95f) refined else shifted
                        describe(chosen)
                    }
                } finally {
                    channels.forEach { it.release() }
                }
            }
        }
    }
}

data class CapturedCard(
    val crop: Bitmap,
    val source: Bitmap,
    val quad: Quad,
    val optics: CameraOptics? = null
)

data class Frame(val targets: List<Target> = emptyList(), val time: Long = 0, val paperLevel: Int = 0)

class FrameAnalyzer(
    private val publish: (Frame) -> Unit,
    private val failed: () -> Unit
) : ImageAnalysis.Analyzer {
    @Volatile private var baseOptics: CameraOptics? = null
    @Volatile var gravity: Gravity3D? = null
    var optics: CameraOptics?
        get() = baseOptics?.let { base -> gravity?.let { g -> base.copy(gravity = g) } ?: base }
        set(value) { baseOptics = value }
    private val motion = Motion()
    private val lock = Any()
    private var current = Frame()
    private var active = true
    private var pixels = Mat()
    private var last = 0L
    private var lastClassical = 0L

    override fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - last < 33) return
            last = now
            val plane = image.planes.first()
            val rect = image.cropRect
            val raw = Mat(image.height, image.width, CvType.CV_8UC4, plane.buffer, plane.rowStride.toLong())
            val upright = Mat()
            var retained = false
            try {
                raw.submat(rect.top, rect.bottom, rect.left, rect.right).using { cropped ->
                    when (image.imageInfo.rotationDegrees) {
                        90 -> Core.rotate(cropped, upright, Core.ROTATE_90_CLOCKWISE)
                        180 -> Core.rotate(cropped, upright, Core.ROTATE_180)
                        270 -> Core.rotate(cropped, upright, Core.ROTATE_90_COUNTERCLOCKWISE)
                        else -> cropped.copyTo(upright)
                    }
                }
                var paperLevel = 0
                // Run consistent neural detection + polarity-aware Lab edge lock every frame (eliminates
                // optical-flow vs neural oscillation & white-card blink), running multi-card classical passes
                // when empty, multi-card, or periodically every ~450ms.
                val runClassical = motion.targets.isEmpty() ||
                    motion.targets.size >= 2 ||
                    (now - lastClassical >= 450L)
                Vision.detect(upright, motion, runClassical = runClassical) { paperLevel = it }
                if (runClassical) lastClassical = now
                val frame = Frame(motion.targets, now, paperLevel)
                synchronized(lock) {
                    if (!active) return
                    current = frame
                    pixels.release()
                    pixels = upright
                    retained = true
                    publish(frame)
                }
            } finally {
                raw.release()
                if (!retained) upright.release()
            }
        } catch (error: Exception) {
            android.util.Log.e("PostSnapCamera", "Invalid image frame", error)
            failed()
        } finally {
            image.close()
        }
    }

    fun latest(target: Target): Target? = synchronized(lock) {
        if (!active || SystemClock.elapsedRealtime() - current.time > 1200) return null
        val fresh = current.targets.firstOrNull { it.id == target.id } ?: return null
        if (!fresh.signature.sameTrack(target.signature)) return null
        fresh
    }

    fun take(target: Target, maxSize: Int): Bitmap? = synchronized(lock) {
        val fresh = latest(target) ?: return null
        Vision.crop(pixels, fresh.quad, maxSize, optics)
    }

    fun takeWithSource(target: Target, maxSize: Int): CapturedCard? = synchronized(lock) {
        val fresh = latest(target) ?: return null
        if (pixels.empty()) return null
        val cropped = Vision.crop(pixels, fresh.quad, maxSize, optics)
        val source = Bitmap.createBitmap(pixels.cols(), pixels.rows(), Bitmap.Config.ARGB_8888).also {
            Utils.matToBitmap(pixels, it)
        }
        CapturedCard(cropped, source, fresh.quad, optics)
    }

    fun close() = synchronized(lock) {
        active = false
        motion.close()
        pixels.release()
        current = Frame()
    }
}

// A missed contour is recoverable only while multiple points move together
// and a fresh crop still agrees with the original appearance.
class Motion {
    private val tracker = Tracker()
    private val previous = Mat()
    private var closed = false
    var targets = emptyList<Target>()
        private set

    @Synchronized
    fun update(image: Mat, detections: List<Detection>, describe: (Quad) -> Detection) {
        if (closed) return
        fun step(current: Mat) {
            targets = tracker.update(detections) recover@{ old ->
                if (previous.size() != current.size()) return@recover null
                // Fall back to stationary quad if LK flow has sparse texture (e.g., white business card);
                // Tracker still verifies appearance via sameTrack(..., 14), so removed cards drop immediately.
                val shifted = follow(current, old.quad) ?: old.quad
                describe(shifted)
            }
            current.copyTo(previous)
        }
        if (image.channels() == 1) step(image)
        else Mat().using { current ->
            Imgproc.cvtColor(image, current, Imgproc.COLOR_RGBA2GRAY)
            step(current)
        }
    }

    @Synchronized
    fun trackOnly(image: Mat, describe: (Quad) -> Detection): Boolean {
        if (closed) return true
        var needsDiscovery = true
        fun step(current: Mat) {
            if (previous.size() != current.size()) {
                needsDiscovery = true
                current.copyTo(previous)
                return
            }
            val (nextTargets, lost) = tracker.updateTracked { old ->
                val shifted = follow(current, old.quad) ?: return@updateTracked null
                describe(shifted)
            }
            targets = nextTargets
            needsDiscovery = lost
            current.copyTo(previous)
        }
        if (image.channels() == 1) step(image)
        else Mat().using { current ->
            Imgproc.cvtColor(image, current, Imgproc.COLOR_RGBA2GRAY)
            step(current)
        }
        return needsDiscovery
    }

    private fun follow(current: Mat, q: Quad): Quad? {
        val w = current.cols().toDouble()
        val h = current.rows().toDouble()
        val seeds = buildList {
            // Extend slightly past card edges (-0.04..1.04) so high-contrast paper borders anchor LK flow
            // even on plain white cards with minimal interior texture.
            for (y in 0..5) for (x in 0..7) {
                val u = -0.04 + (x / 7.0) * 1.08
                val v = -0.04 + (y / 5.0) * 1.08
                val top = Point(
                    q.points[0].x + (q.points[1].x - q.points[0].x) * u,
                    q.points[0].y + (q.points[1].y - q.points[0].y) * u
                )
                val bottom = Point(
                    q.points[3].x + (q.points[2].x - q.points[3].x) * u,
                    q.points[3].y + (q.points[2].y - q.points[3].y) * u
                )
                val px = ((top.x + (bottom.x - top.x) * v) * w).coerceIn(2.0, w - 3.0)
                val py = ((top.y + (bottom.y - top.y) * v) * h).coerceIn(2.0, h - 3.0)
                add(Point(px, py))
            }
        }
        val before = MatOfPoint2f(*seeds.toTypedArray())
        val after = MatOfPoint2f()
        val status = MatOfByte()
        val errors = MatOfFloat()
        try {
            Video.calcOpticalFlowPyrLK(previous, current, before, after, status, errors)
            val kept = mutableListOf<Pair<Point, Point>>()
            val flags = status.toArray()
            val moved = after.toArray()
            for (i in flags.indices) if (flags[i].toInt() == 1) kept += seeds[i] to moved[i]
            if (kept.size < 12) return null
            val from = MatOfPoint2f(*kept.map { it.first }.toTypedArray())
            val to = MatOfPoint2f(*kept.map { it.second }.toTypedArray())
            val mask = Mat()
            val transform = try {
                org.opencv.calib3d.Calib3d.findHomography(from, to, org.opencv.calib3d.Calib3d.RANSAC, 4.0, mask)
            } finally {
                from.release(); to.release()
            }
            if (transform.empty()) {
                mask.release(); return null
            }
            val inliers = Core.countNonZero(mask)
            mask.release()
            if (inliers < 10) {
                transform.release(); return null
            }
            val corners = MatOfPoint2f(*q.points.map { Point(it.x * w, it.y * h) }.toTypedArray())
            val mapped = MatOfPoint2f()
            try {
                Core.perspectiveTransform(corners, mapped, transform)
                val points = mapped.toList()
                if (points.any { it.x < 1 || it.y < 1 || it.x > w - 1 || it.y > h - 1 }) return null
                return Quad(points.map { PointF((it.x / w).toFloat(), (it.y / h).toFloat()) })
            } finally {
                transform.release(); corners.release(); mapped.release()
            }
        } finally {
            before.release(); after.release(); status.release(); errors.release()
        }
    }

    @Synchronized
    fun close() {
        closed = true
        previous.release()
        targets = emptyList()
    }
}
