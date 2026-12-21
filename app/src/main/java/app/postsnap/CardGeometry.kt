package app.postsnap

import kotlin.math.*

// Unit downward gravity vector expressed in the coordinate frame of the image being cropped:
// +x = right, +y = down, +z = forward along the rear camera optical axis.
// When shooting straight down at a horizontal table, gravity ≈ (0, 0, +1).
data class Gravity3D(val x: Double, val y: Double, val z: Double) {
    fun rotatedForRawBuffer(rotationDegrees: Int): Gravity3D = when (rotationDegrees) {
        90 -> Gravity3D(y, -x, z)
        180 -> Gravity3D(-x, -y, z)
        270 -> Gravity3D(-y, x, z)
        else -> this
    }
}

// A centred stream crops the sensor along the axis that doesn't fit.
// Pixel focal length scales with the stream, including after a 90-degree rotation.
// When hardware LENS_INTRINSIC_CALIBRATION + SCALER_CROP_REGION are available,
// calibratedFocalRatio holds fx / cropRegionWidth so pixel focal length stays exact
// across digital crops, multi-camera switches, and binned readouts.
data class CameraOptics(
    val focalMm: Double,
    val widthMm: Double,
    val heightMm: Double,
    val calibratedFocalRatio: Double? = null,
    val gravity: Gravity3D? = null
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

internal enum class AspectPreset(val label: String, val detail: String, val ratio: Double?) {
    AUTO("Auto", "Detected", null),
    POSTCARD_STD("Postcard", "148×100", 148.0 / 100.0),
    POSTCARD_A6("A6", "148×105", 148.0 / 105.0),
    PHOTO_4_6("4×6\"", "3:2", 1.5),
    CARD_5_7("5×7\"", "178×127", 7.0 / 5.0),
    NAME_CARD("Card", "90×54", 90.0 / 54.0),
    FOUR_THREE("4:3", "Classic", 4.0 / 3.0),
    SQUARE("1:1", "Square", 1.0),
    PANORAMA("2:1", "Panorama", 2.0),
    CUSTOM("Custom", "W×H", null);

    companion object {
        val standardSizes: List<AspectPreset> = entries.filter { it.ratio != null }
    }
}

internal data class ResolvedRatio(
    val ratio: Double,
    val matchedPreset: AspectPreset? = null
)

internal object CardGeometry {
    private data class Vec(val x: Double, val y: Double) {
        operator fun minus(b: Vec) = Vec(x - b.x, y - b.y)
        operator fun times(k: Double) = Vec(x * k, y * k)
        fun dot(b: Vec) = x * b.x + y * b.y
        fun cross(b: Vec) = x * b.y - y * b.x
        fun length() = hypot(x, y)
    }

    private data class Vec3(val x: Double, val y: Double, val z: Double) {
        operator fun minus(b: Vec3) = Vec3(x - b.x, y - b.y, z - b.z)
        fun dot(b: Vec3) = x * b.x + y * b.y + z * b.z
        fun length() = sqrt(x * x + y * y + z * z)
    }

    fun resolve(
        quad: Quad,
        width: Int,
        height: Int,
        optics: CameraOptics?,
        forcedRatio: Double? = null,
        preserveForcedOrientation: Boolean = false
    ): ResolvedRatio {
        val (a, b, c, d) = quad.points.map { Vec((it.x - .5) * width, (it.y - .5) * height) }
        val top = (b - a).length()
        val bottom = (c - d).length()
        val left = (d - a).length()
        val right = (c - b).length()
        val fallback = sqrt((top * bottom) / (left * right).coerceAtLeast(1e-6))
        return resolveInternal(a, b, c, d, width, height, fallback, optics, forcedRatio, preserveForcedOrientation)
    }

    internal fun snapToCommonPreset(rawRatio: Double, maxLogDiff: Double = 0.055): ResolvedRatio {
        if (!rawRatio.isFinite() || rawRatio <= 0.05) return ResolvedRatio(rawRatio, null)
        val isLandscape = rawRatio >= 1.0
        val canonical = if (isLandscape) rawRatio else 1.0 / rawRatio
        var bestPreset: AspectPreset? = null
        var bestDiff = Double.POSITIVE_INFINITY
        for (preset in AspectPreset.standardSizes) {
            val target = preset.ratio ?: continue
            val diff = abs(ln(canonical / target))
            if (diff < bestDiff) {
                bestDiff = diff
                bestPreset = preset
            }
        }
        if (bestPreset != null && bestDiff <= maxLogDiff) {
            val snappedCanonical = bestPreset.ratio!!
            val snapped = if (isLandscape) snappedCanonical else 1.0 / snappedCanonical
            return ResolvedRatio(snapped, bestPreset)
        }
        return ResolvedRatio(rawRatio, null)
    }

    private fun resolveInternal(
        a: Vec,
        b: Vec,
        c: Vec,
        d: Vec,
        width: Int,
        height: Int,
        fallback: Double,
        optics: CameraOptics?,
        forcedRatio: Double?,
        preserveForcedOrientation: Boolean = false
    ): ResolvedRatio {
        if (forcedRatio != null && forcedRatio > 0.1) {
            val oriented = if (preserveForcedOrientation) forcedRatio.coerceIn(0.2, 5.0)
            else if (fallback >= 1.0) max(forcedRatio, 1.0 / forcedRatio)
            else min(forcedRatio, 1.0 / forcedRatio)
            return ResolvedRatio(oriented, matchedPreset = null)
        }
        val focalPx = optics?.pixels(width, height)
        val longSide = max(width, height)
        val gravityRatio = rectifyWithGravity(a, b, c, d, focalPx, longSide, fallback, optics?.gravity)
        val rectifiedRatio = if (gravityRatio == null) rectify(a, b, c, d, focalPx, longSide, fallback) else null
        val rawRatio = gravityRatio ?: rectifiedRatio ?: fallback
        // Snap Auto detections to the nearest common card/postcard dimension within a confidence-aware
        // tolerance band, while leaving genuinely non-standard ratios untouched.
        val highConfidence = gravityRatio != null || (rectifiedRatio != null && focalPx != null)
        val snapTolerance = if (highConfidence) 0.055 else 0.072
        return snapToCommonPreset(rawRatio, snapTolerance)
    }

    fun size(
        quad: Quad,
        width: Int,
        height: Int,
        limit: Int,
        optics: CameraOptics?,
        forcedRatio: Double? = null,
        preserveForcedOrientation: Boolean = false
    ): Pair<Int, Int> {
        val (a, b, c, d) = quad.points.map { Vec((it.x - .5) * width, (it.y - .5) * height) }
        val top = (b - a).length()
        val bottom = (c - d).length()
        val left = (d - a).length()
        val right = (c - b).length()
        val fallback = sqrt((top * bottom) / (left * right).coerceAtLeast(1e-6))
        val ratio = resolveInternal(a, b, c, d, width, height, fallback, optics, forcedRatio, preserveForcedOrientation).ratio

        // Preserve detail on the nearer edges, then cap both dimensions together.
        val fullWidth = max(max(top, bottom), max(left, right) * ratio)
        val w = min(fullWidth, limit * min(1.0, ratio))
        return w.roundToInt().coerceAtLeast(2) to (w / ratio).roundToInt().coerceAtLeast(2)
    }

    // Project the four image corners onto the horizontal table plane defined by the device IMU's
    // downward gravity vector. Self-validates 3D parallelism & corner orthogonality so cards held
    // on vertical walls, easels, or tilted hands automatically fall back to monocular rectification.
    private fun rectifyWithGravity(
        a: Vec,
        b: Vec,
        c: Vec,
        d: Vec,
        focal: Double?,
        longSide: Int,
        fallback: Double,
        gravity: Gravity3D?
    ): Double? {
        if (gravity == null || focal == null) return null
        if (focal / longSide !in 0.25..6.5) return null
        val gNorm = sqrt(gravity.x * gravity.x + gravity.y * gravity.y + gravity.z * gravity.z)
        if (gNorm !in 0.85..1.15) return null
        val nx = gravity.x / gNorm
        val ny = gravity.y / gNorm
        val nz = gravity.z / gNorm
        // Require camera pointing downward toward a roughly horizontal surface (within ~65° of nadir).
        if (nz < 0.42) return null

        // If visual perspective cleanly determines the card's 3D surface normal, verify it agrees with
        // the horizontal table normal (within ~15°) so slanted / hand-held cards fall back to rectify().
        visualNormal(a, b, c, d, focal)?.let { vn ->
            val align = vn.x * nx + vn.y * ny + vn.z * nz
            if (align < 0.965) return null
        }

        fun backProject(p: Vec): Vec3? {
            val rx = p.x / focal
            val ry = p.y / focal
            val denom = nx * rx + ny * ry + nz
            if (denom <= 0.18) return null
            val inv = 1.0 / denom
            return Vec3(rx * inv, ry * inv, inv)
        }

        val p0 = backProject(a) ?: return null
        val p1 = backProject(b) ?: return null
        val p2 = backProject(c) ?: return null
        val p3 = backProject(d) ?: return null

        val topV = p1 - p0
        val botV = p2 - p3
        val leftV = p3 - p0
        val rightV = p2 - p1

        val wTop = topV.length()
        val wBot = botV.length()
        val hLeft = leftV.length()
        val hRight = rightV.length()
        if (min(min(wTop, wBot), min(hLeft, hRight)) < 1e-4) return null

        // Verify the projected 3D quad is genuinely rectangular on the horizontal plane.
        if (wTop / wBot !in 0.93..1.075 || hLeft / hRight !in 0.93..1.075) return null
        val cos0 = abs(topV.dot(leftV)) / (wTop * hLeft)
        val cos1 = abs(topV.dot(rightV)) / (wTop * hRight)
        val cos2 = abs(botV.dot(rightV)) / (wBot * hRight)
        val cos3 = abs(botV.dot(leftV)) / (wBot * hLeft)
        val maxCos = max(max(cos0, cos1), max(cos2, cos3))
        val meanCos = (cos0 + cos1 + cos2 + cos3) * 0.25
        if (maxCos > 0.10 || meanCos > 0.07) return null

        val ratio3D = sqrt((wTop * wBot) / (hLeft * hRight))
        if (ratio3D !in 0.30..3.33) return null
        val rel = ratio3D / fallback
        if (rel !in 0.55..1.82) return null
        return ratio3D
    }

    // Recover unit surface normal (facing away from camera, nz >= 0) from monocular homography
    // only when perspective skew is strong and corner orthogonality is cleanly satisfied.
    private fun visualNormal(a: Vec, b: Vec, c: Vec, d: Vec, focal: Double): Vec3? {
        val bc = b - c
        val dc = d - c
        val delta = (a - b) - (d - c)
        val det = bc.cross(dc)
        if (abs(det) < 1e-6) return null
        val g = delta.cross(dc) / det
        val h = bc.cross(delta) / det
        if (1 + g <= 0.05 || 1 + h <= 0.05 || 1 + g + h <= 0.05) return null
        if (max(abs(g), abs(h)) < 0.035) return null
        val u = b * (1 + g) - a
        val v = d * (1 + h) - a
        val f2 = focal * focal
        val wLen = sqrt(u.dot(u) + f2 * g * g)
        val hLen = sqrt(v.dot(v) + f2 * h * h)
        if (wLen < 1e-3 || hLen < 1e-3) return null
        val orthoErr = abs(u.dot(v) + f2 * g * h) / (wLen * hLen)
        if (orthoErr > 0.055) return null
        val ux = u.x; val uy = u.y; val uz = focal * g
        val vx = v.x; val vy = v.y; val vz = focal * h
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val nLen = sqrt(nx * nx + ny * ny + nz * nz)
        if (nLen < 1e-6) return null
        if (nz < 0.0) { nx = -nx; ny = -ny; nz = -nz }
        return Vec3(nx / nLen, ny / nLen, nz / nLen)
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
