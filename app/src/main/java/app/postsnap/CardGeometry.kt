package app.postsnap

import kotlin.math.*

// A centred stream crops the sensor along the axis that doesn't fit.
// Pixel focal length scales with the stream, including after a 90-degree rotation.
// When hardware LENS_INTRINSIC_CALIBRATION + SCALER_CROP_REGION are available,
// calibratedFocalRatio holds fx / cropRegionWidth so pixel focal length stays exact
// across digital crops, multi-camera switches, and binned readouts.
data class CameraOptics(
    val focalMm: Double,
    val widthMm: Double,
    val heightMm: Double,
    val calibratedFocalRatio: Double? = null
) {
    fun pixels(w: Int, h: Int): Double {
        val ratio = calibratedFocalRatio
        if (ratio != null && ratio in 0.25..6.5) return ratio * max(w, h)
        return focalMm * max(
            max(w, h) / max(widthMm, heightMm),
            min(w, h) / min(widthMm, heightMm)
        )
    }
}

internal object CardGeometry {
    private data class Vec(val x: Double, val y: Double) {
        operator fun minus(b: Vec) = Vec(x - b.x, y - b.y)
        operator fun times(k: Double) = Vec(x * k, y * k)
        fun dot(b: Vec) = x * b.x + y * b.y
        fun cross(b: Vec) = x * b.y - y * b.x
        fun length() = hypot(x, y)
    }

    fun size(
        quad: Quad,
        width: Int,
        height: Int,
        limit: Int,
        optics: CameraOptics?,
        forcedRatio: Double? = null
    ): Pair<Int, Int> {
        val (a, b, c, d) = quad.points.map { Vec((it.x - .5) * width, (it.y - .5) * height) }
        val top = (b - a).length()
        val bottom = (c - d).length()
        val left = (d - a).length()
        val right = (c - b).length()
        val fallback = sqrt((top * bottom) / (left * right).coerceAtLeast(1e-6))
        val ratio = if (forcedRatio != null && forcedRatio > 0.1) {
            if (fallback >= 1.0) max(forcedRatio, 1.0 / forcedRatio)
            else min(forcedRatio, 1.0 / forcedRatio)
        } else {
            rectify(a, b, c, d, optics?.pixels(width, height), max(width, height), fallback) ?: fallback
        }

        // Preserve detail on the nearer edges, then cap both dimensions together.
        val fullWidth = max(max(top, bottom), max(left, right) * ratio)
        val w = min(fullWidth, limit * min(1.0, ratio))
        return w.roundToInt().coerceAtLeast(2) to (w / ratio).roundToInt().coerceAtLeast(2)
    }

    // Solve the homography from the unit square to the four observed corners.
    // Back-project its two axes through the camera to recover physical aspect ratio,
    // with strict orthogonality gating and skew-aware bounds so corner noise cannot
    // wildly stretch or squash flat or slightly tilted cards.
    private fun rectify(
        a: Vec,
        b: Vec,
        c: Vec,
        d: Vec,
        focal: Double?,
        longSide: Int,
        fallback: Double
    ): Double? {
        val bc = b - c
        val dc = d - c
        val delta = (a - b) - (d - c)
        val det = bc.cross(dc)
        if (abs(det) < 1e-6) return null
        val g = delta.cross(dc) / det
        val h = bc.cross(delta) / det
        if (1 + g <= 0.05 || 1 + h <= 0.05 || 1 + g + h <= 0.05) return null
        val u = b * (1 + g) - a
        val v = d * (1 + h) - a

        val skew = max(abs(g), abs(h))
        val hasKnownFocal = focal != null && focal / longSide in 0.25..6.5
        val f2 = when {
            hasKnownFocal -> focal!! * focal
            // Self-calibrate focal length ONLY when genuine 2-axis perspective is present;
            // near-zero g or h turns -u.v/(g.h) into noise divided by noise.
            abs(g) >= 0.035 && abs(h) >= 0.035 && abs(g * h) >= 0.004 -> {
                val solved = -u.dot(v) / (g * h)
                if (solved > 0 && sqrt(solved) / longSide in 0.42..2.2) solved
                else {
                    val prior = 0.80 * longSide
                    prior * prior
                }
            }
            // Typical single-axis desk tilt on an imported/cropped photo: use modern wide-lens focal prior (~25mm eq.)
            skew >= 0.045 -> {
                val prior = 0.80 * longSide
                prior * prior
            }
            else -> return null
        }
        val fNorm = sqrt(f2) / longSide
        if (fNorm !in 0.25..6.5) return null

        val w = sqrt(u.dot(u) + f2 * g * g)
        val height = sqrt(v.dot(v) + f2 * h * h)
        if (w < 1e-3 || height < 1e-3) return null

        // Strict orthogonality check: noisy corners break 3D right-angle consistency before they break area.
        val orthoErr = abs(u.dot(v) + f2 * g * h) / (w * height)
        val maxOrtho = if (hasKnownFocal) 0.075 else 0.060
        if (orthoErr > maxOrtho) return null

        val rawRatio = w / height
        // Physical foreshortening cannot deviate wildly when perspective skew is small.
        val maxDev = (1.07 + skew * 1.85).coerceAtMost(1.65)
        val rel = rawRatio / fallback
        if (rel !in (1.0 / maxDev)..maxDev) return null

        // Trust clean orthogonal solutions 100%; smoothly dampen moderate residual noise toward fallback.
        val cleanCutoff = maxOrtho * 0.45
        if (orthoErr <= cleanCutoff) return rawRatio
        val t = ((orthoErr - cleanCutoff) / (maxOrtho - cleanCutoff)).coerceIn(0.0, 1.0)
        return rawRatio * (1.0 - t) + fallback * t
    }
}
