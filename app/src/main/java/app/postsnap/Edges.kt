package app.postsnap

import kotlin.math.*
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

// Fit perspective quadrilaterals directly from LSD line intersections when contours
// are broken by shadows, glossy glare, fingers over a corner, or graphics bleeding to the edge.
internal object Edges {
    private data class P(val x: Float, val y: Float) {
        operator fun plus(b: P) = P(x + b.x, y + b.y)
        operator fun minus(b: P) = P(x - b.x, y - b.y)
        operator fun times(k: Float) = P(x * k, y * k)
        fun dot(b: P) = x * b.x + y * b.y
        fun length() = hypot(x, y)
    }

    private class Segment(val start: P, val end: P) {
        private val delta = end - start
        val length = hypot(delta.x, delta.y).coerceAtLeast(1e-4f)
        val axis = delta * (1f / length)
        val normal = P(-axis.y, axis.x)
        val mid = (start + end) * 0.5f

        fun minAt(v: P) = min(start.dot(v), end.dot(v))
        fun maxAt(v: P) = max(start.dot(v), end.dot(v))

        fun join(b: Segment, maxGap: Float): Segment? {
            if (abs(axis.dot(b.axis)) < 0.992f || abs((b.mid - mid).dot(normal)) > 4.5f) return null
            val offset = start.dot(axis)
            val lo = b.minAt(axis) - offset
            val hi = b.maxAt(axis) - offset
            if (lo > length + maxGap || hi < -maxGap) return null
            return Segment(start + axis * min(0f, lo), start + axis * max(length, hi))
        }
    }

    private fun intersect(a: Segment, b: Segment): P? {
        val det = a.normal.x * b.normal.y - a.normal.y * b.normal.x
        if (abs(det) < 0.25f) return null
        val c1 = a.normal.dot(a.mid)
        val c2 = b.normal.dot(b.mid)
        return P(
            (c1 * b.normal.y - a.normal.y * c2) / det,
            (a.normal.x * c2 - c1 * b.normal.x) / det
        )
    }

    private fun sideCoverage(a: P, b: P, lines: List<Segment>): Float {
        val d = b - a
        val len = d.length()
        if (len < 20f) return 0f
        val u = d * (1f / len)
        val n = P(-u.y, u.x)
        val origin = a.dot(u)
        val nPos = a.dot(n)
        // Accumulate merged intervals of aligned LSD segments supporting this edge
        val intervals = mutableListOf<Pair<Float, Float>>()
        for (s in lines) {
            if (abs(s.axis.dot(u)) < 0.965f) continue
            if (abs(s.mid.dot(n) - nPos) > 6.5f) continue
            val s0 = (s.minAt(u) - origin).coerceIn(0f, len)
            val s1 = (s.maxAt(u) - origin).coerceIn(0f, len)
            if (s1 - s0 > 6f) intervals += s0 to s1
        }
        if (intervals.isEmpty()) return 0f
        intervals.sortBy { it.first }
        var covered = 0f
        var curStart = intervals[0].first
        var curEnd = intervals[0].second
        for (k in 1 until intervals.size) {
            val (s0, s1) = intervals[k]
            if (s0 <= curEnd + 4f) curEnd = max(curEnd, s1)
            else {
                covered += curEnd - curStart
                curStart = s0
                curEnd = s1
            }
        }
        covered += curEnd - curStart
        return (covered / len).coerceIn(0f, 1f)
    }

    private val detector by lazy { Imgproc.createLineSegmentDetector(Imgproc.LSD_REFINE_STD, 0.8, 0.6, 0.9) }

    private fun segments(image: Mat): List<Segment> {
        val lines = Mat()
        val values = try {
            synchronized(detector) { detector.detect(image, lines) }
            if (lines.empty()) return emptyList()
            FloatArray(lines.rows() * 4).also { lines.get(0, 0, it) }
        } finally {
            lines.release()
        }
        val minDim = min(image.cols(), image.rows()).toFloat()
        val maxDim = max(image.cols(), image.rows()).toFloat()
        val rawMinLen = max(22f, minDim * 0.040f)
        val mergeGap = max(48f, maxDim * 0.095f)
        val keptMinLen = max(34f, minDim * 0.055f)

        val input = mutableListOf<Segment>()
        for (i in values.indices step 4) {
            val line = Segment(P(values[i], values[i + 1]), P(values[i + 2], values[i + 3]))
            if (line.length >= rawMinLen) input += line
        }
        val merged = mutableListOf<Segment>()
        for (line in input.sortedByDescending { it.length }.take(96)) {
            val index = merged.indexOfFirst { it.join(line, mergeGap) != null }
            if (index == -1) merged += line else merged[index] = merged[index].join(line, mergeGap)!!
        }
        return merged.filter { it.length >= keptMinLen }.sortedByDescending { it.length }.take(40)
    }

    private fun makeQuad(corners: List<P>, width: Float, height: Float): Quad? {
        if (corners.any { it.x < 2f || it.x > width - 2f || it.y < 2f || it.y > height - 2f }) return null
        val cx = corners.sumOf { it.x.toDouble() }.toFloat() * 0.25f
        val cy = corners.sumOf { it.y.toDouble() }.toFloat() * 0.25f
        val sorted = corners.sortedBy { atan2(it.y - cy, it.x - cx) }
        val start = sorted.indices.minBy { sorted[it].x + sorted[it].y }
        val p = List(4) { sorted[(start + it) % 4] }

        // Convexity, edge lengths, perspective angle bounds, and area check
        var signedArea = 0f
        val lengths = FloatArray(4)
        for (i in 0..3) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            signedArea += a.x * b.y - b.x * a.y
            val ab = b - a
            val bc = c - b
            val cross = ab.x * bc.y - ab.y * bc.x
            if (cross <= 0f) return null
            val l1 = ab.length()
            val l2 = bc.length()
            if (l1 < 34f || l2 < 34f) return null
            val cosAngle = ab.dot(bc) / (l1 * l2)
            if (abs(cosAngle) > 0.62f) return null
            lengths[i] = l1
        }
        val area = abs(signedArea) * 0.5f
        val frameArea = width * height
        if (area < frameArea * 0.024f || area > frameArea * 0.95f) return null
        val ratio = (lengths[0] + lengths[2]) / (lengths[1] + lengths[3])
        if (max(ratio, 1f / ratio) > 2.35f) return null
        if (lengths[0] / lengths[2] !in 0.48f..2.08f || lengths[1] / lengths[3] !in 0.48f..2.08f) return null

        return Quad(p.map { PointF(it.x / width, it.y / height) })
    }

    fun find(image: Mat): List<Quad> {
        val lines = segments(image)
        if (lines.size < 3) return emptyList()
        val width = image.cols().toFloat()
        val height = image.rows().toFloat()
        val minDim = min(width, height)
        val proposals = mutableListOf<Pair<Float, Quad>>()

        for (i in lines.indices) for (j in i + 1 until lines.size) {
            val a = lines[i]
            val b = lines[j]
            // Allow genuine perspective convergence up to ~28 degrees between opposite edges!
            val axisDot = a.axis.dot(b.axis)
            if (abs(axisDot) < 0.88f) continue
            val alignedB = if (axisDot >= 0f) b.axis else b.axis * -1f
            val avg = a.axis + alignedB
            val avgLen = avg.length()
            if (avgLen < 1e-3f) continue
            val u = avg * (1f / avgLen)
            val v = P(-u.y, u.x)

            val top: Segment
            val bot: Segment
            if (a.mid.dot(v) <= b.mid.dot(v)) {
                top = a; bot = b
            } else {
                top = b; bot = a
            }
            val y0 = top.mid.dot(v)
            val y1 = bot.mid.dot(v)
            val depth = y1 - y0
            if (depth < minDim * 0.08f) continue

            val topMin = top.minAt(u); val topMax = top.maxAt(u)
            val botMin = bot.minAt(u); val botMax = bot.maxAt(u)
            val lo = min(topMin, botMin)
            val hi = max(topMax, botMax)
            val span = hi - lo
            if (span < minDim * 0.08f || span * depth < width * height * 0.022f) continue
            // Opposite edges should overlap substantially along their shared axis
            val overlap = min(topMax, botMax) - max(topMin, botMin)
            if (overlap < span * 0.22f) continue

            val midU = (lo + hi) * 0.5f
            val lefts = mutableListOf<Pair<Float, Segment>>()
            val rights = mutableListOf<Pair<Float, Segment>>()
            for (side in lines) {
                if (side === top || side === bot) continue
                if (abs(side.axis.dot(u)) > 0.45f) continue
                val near = side.minAt(v)
                val far = side.maxAt(v)
                val cov = (min(y1, far) - max(y0, near)) / depth
                if (cov < 0.24f || far > y1 + 0.30f * depth || near < y0 - 0.30f * depth) continue
                val x = side.mid.dot(u)
                if (x < lo - 0.30f * span || x > hi + 0.30f * span) continue
                if (x <= midU) lefts += cov to side else rights += cov to side
            }

            // 1. True 4-line perspective intersections (handles tilted cards & occluded corners!)
            val topLefts = lefts.sortedByDescending { it.first }.take(5)
            val topRights = rights.sortedByDescending { it.first }.take(5)
            for ((_, left) in topLefts) for ((_, right) in topRights) {
                if (abs(left.axis.dot(right.axis)) < 0.88f) continue
                val p0 = intersect(top, left) ?: continue
                val p1 = intersect(top, right) ?: continue
                val p2 = intersect(bot, right) ?: continue
                val p3 = intersect(bot, left) ?: continue
                val quad = makeQuad(listOf(p0, p1, p2, p3), width, height) ?: continue
                val c0 = sideCoverage(p0, p1, lines)
                val c1 = sideCoverage(p1, p2, lines)
                val c2 = sideCoverage(p2, p3, lines)
                val c3 = sideCoverage(p3, p0, lines)
                val minCov = min(min(c0, c1), min(c2, c3))
                val totalCov = c0 + c1 + c2 + c3
                if (minCov < 0.20f || totalCov < 1.55f) continue
                proposals += (totalCov + minCov) to quad
            }

            // 2. Fallback 3-sided proposal only when 3 strong sides exist and 1 side is completely washed out
            if (topLefts.isEmpty() xor topRights.isEmpty()) {
                val present = (topLefts.firstOrNull() ?: topRights.firstOrNull()) ?: continue
                if (present.first >= 0.58f && top.length >= span * 0.65f && bot.length >= span * 0.65f) {
                    val isLeft = topLefts.isNotEmpty()
                    val sideSeg = present.second
                    val pA = intersect(top, sideSeg) ?: continue
                    val pB = intersect(bot, sideSeg) ?: continue
                    val oppositeX = if (isLeft) hi else lo
                    val implied = Segment(u * oppositeX + v * y0, u * oppositeX + v * y1)
                    val pC = intersect(bot, implied) ?: continue
                    val pD = intersect(top, implied) ?: continue
                    val quad = makeQuad(listOf(pA, pD, pC, pB), width, height) ?: continue
                    val score = 1.15f + present.first * 0.6f
                    proposals += score to quad
                }
            }
        }

        val result = mutableListOf<Quad>()
        for ((_, q) in proposals.sortedByDescending { it.first }) {
            if (result.none { it.overlaps(q) > 0.58f }) result += q
            if (result.size >= 12) break
        }
        return result
    }
}
