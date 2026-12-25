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
    val matchedPreset: AspectPreset? = null,
    val debugSummary: String = ""
)

internal object CardGeometry {
    private data class Vec(val x: Double, val y: Double) {
        operator fun minus(b: Vec) = Vec(x - b.x, y - b.y)
        operator fun times(k: Double) = Vec(x * k, y * k)
        fun dot(b: Vec) = x * b.x + y * b.y
        fun cross(b: Vec) = x * b.y - y * b.x
        fun length() = hypot(x, y)
    }

    private data class Fit3D(
        val ratio: Double,
        val rmsErr: Double,
        val nx: Double,
        val ny: Double,
        val nz: Double
    )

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
            return ResolvedRatio(oriented, matchedPreset = null, debugSummary = "forced=${"%.3f".format(oriented)}")
        }

        val longSide = max(width, height).coerceAtLeast(1)
        val hwFocal = optics?.pixels(width, height)?.takeIf { (it / longSide) in 0.25..6.5 }
        val (focalPx, hasKnownFocal) = if (hwFocal != null) {
            hwFocal to true
        } else {
            val selfCal = estimateSelfCalibratedFocal(a, b, c, d, longSide)
            (selfCal ?: (0.80 * longSide)) to false
        }

        // Convert image corners into normalized camera rays (x/f, y/f).
        val obsX = doubleArrayOf(a.x / focalPx, b.x / focalPx, c.x / focalPx, d.x / focalPx)
        val obsY = doubleArrayOf(a.y / focalPx, b.y / focalPx, c.y / focalPx, d.y / focalPx)
        val diag = hypot(obsX[2] - obsX[0], obsY[2] - obsY[0]).coerceAtLeast(1e-4)
        val topL = hypot(obsX[1] - obsX[0], obsY[1] - obsY[0])
        val botL = hypot(obsX[2] - obsX[3], obsY[2] - obsY[3])
        val leftL = hypot(obsX[3] - obsX[0], obsY[3] - obsY[0])
        val rightL = hypot(obsX[2] - obsX[1], obsY[2] - obsY[1])
        val trap = max(
            abs(topL - botL) / max(topL, botL).coerceAtLeast(1e-6),
            abs(leftL - rightL) / max(leftL, rightL).coerceAtLeast(1e-6)
        )

        val gravity = optics?.gravity?.let { g ->
            val gNorm = sqrt(g.x * g.x + g.y * g.y + g.z * g.z)
            if (gNorm in 0.85..1.15 && g.z / gNorm >= 0.35) {
                Gravity3D(g.x / gNorm, g.y / gNorm, g.z / gNorm)
            } else null
        }

        // 1. Horizontal-desk constrained 3D rectangle (5 DoF vs 8 measurements -> immune to 25px corner noise).
        val gravFit = if (gravity != null && hasKnownFocal) {
            fit3DRectangle(obsX, obsY, gravity.x, gravity.y, gravity.z, lockNormal = true)
        } else null

        // 2. Front-parallel flat reference model (5 DoF vs 8 measurements).
        val flatFit = fit3DRectangle(obsX, obsY, 0.0, 0.0, 1.0, lockNormal = true)

        // 3. Free-plane SO(3) constrained 3D rectangle (7 DoF vs 8 measurements -> exact 90° corners,
        // works for handheld/propped cards, tilted desks, and imported photos without orthoErr cliffs).
        val initNormals = ArrayList<Triple<Double, Double, Double>>(3)
        if (gravity != null && hasKnownFocal) initNormals += Triple(gravity.x, gravity.y, gravity.z)
        initNormals += Triple(0.0, 0.0, 1.0)
        visualNormalHint(a, b, c, d, focalPx)?.let { initNormals += it }

        var freeFit: Fit3D? = null
        for ((ix, iy, iz) in initNormals) {
            val cand = fit3DRectangle(obsX, obsY, ix, iy, iz, lockNormal = false) ?: continue
            if (freeFit == null || cand.rmsErr < freeFit.rmsErr) freeFit = cand
        }

        val gravErr = (gravFit?.rmsErr ?: 9.9) / diag
        val flatErr = (flatFit?.rmsErr ?: 9.9) / diag
        val freeErr = (freeFit?.rmsErr ?: 9.9) / diag

        val gravValid = gravFit != null && gravFit.ratio in 0.30..3.33 && (gravFit.ratio / fallback) in 0.55..1.82
        val maxFreeDev = if (hasKnownFocal) 1.82 else (1.12 + trap * 2.2).coerceAtMost(1.65)
        val freeValid = freeFit != null && freeFit.ratio in 0.30..3.33 &&
            (freeFit.ratio / fallback) in (1.0 / maxFreeDev)..maxFreeDev

        val freeOverridesGrav = freeValid && (
            (freeErr < 0.0018 && gravErr > max(0.007, freeErr * 5.0)) ||
                (freeErr < 0.006 && gravErr > max(0.015, freeErr * 3.5))
            )

        val (rawRatio, confidence, mode) = when {
            // Card is clearly sloped toward camera relative to the horizontal table (e.g., handheld or on stand):
            // front-parallel fits much better than horizontal gravity plane and gravity error is genuinely large.
            gravValid && flatFit != null && flatErr < gravErr * 0.65 && gravErr > 0.014 -> {
                if (freeValid && freeErr < 0.010 && (trap > 0.035 || freeErr < flatErr * 0.55)) {
                    Triple(freeFit!!.ratio, 0.88, "free_sloped")
                } else {
                    Triple(fallback, 0.40, "fb_sloped")
                }
            }
            // Horizontal desk plane fits cleanly and free-plane does not dramatically beat it:
            gravValid && gravErr < 0.025 && !freeOverridesGrav -> {
                val conf = (1.0 - (gravErr / 0.025) * 0.35).coerceIn(0.65, 0.98)
                Triple(gravFit!!.ratio, conf, "grav")
            }
            // Free 3D SO(3) rectangle beats flat model clearly under real perspective skew (or clean slanted plane):
            freeValid && freeErr < 0.012 && (
                (freeErr < flatErr * 0.65 && trap > 0.038) ||
                    (freeErr < 0.002 && freeErr < flatErr * 0.50)
                ) -> {
                val conf = (if (hasKnownFocal) 0.90 else 0.72) * (1.0 - (freeErr / 0.015) * 0.35)
                Triple(freeFit!!.ratio, conf.coerceIn(0.45, 0.95), "free")
            }
            // Noisier horizontal desk shot still much closer than raw squashed 2D fallback:
            gravValid && gravErr < 0.035 -> {
                Triple(gravFit!!.ratio, 0.58, "grav2")
            }
            else -> Triple(fallback, 0.0, "fb")
        }

        val snapTolerance = if (confidence >= 0.60) 0.032 else 0.024
        val snapped = snapToCommonPreset(rawRatio, snapTolerance)
        val dbg = "mode=$mode f/W=${"%.3f".format(focalPx / longSide)} " +
            "g=${gravity?.let { "(${"%.2f".format(it.x)},${"%.2f".format(it.y)},${"%.2f".format(it.z)})" } ?: "none"} " +
            "fb=${"%.3f".format(fallback)} " +
            "grav=${gravFit?.let { "${"%.3f".format(it.ratio)}(${"%.1f".format(gravErr * 100)}%)" } ?: "-"} " +
            "free=${freeFit?.let { "${"%.3f".format(it.ratio)}(${"%.1f".format(freeErr * 100)}%)" } ?: "-"} " +
            "out=${"%.3f".format(snapped.ratio)}"
        return snapped.copy(debugSummary = dbg)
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

    private fun estimateSelfCalibratedFocal(a: Vec, b: Vec, c: Vec, d: Vec, longSide: Int): Double? {
        val bc = b - c
        val dc = d - c
        val delta = (a - b) - (d - c)
        val det = bc.cross(dc)
        if (abs(det) < 1e-6) return null
        val g = delta.cross(dc) / det
        val h = bc.cross(delta) / det
        if (1 + g <= 0.05 || 1 + h <= 0.05 || 1 + g + h <= 0.05) return null
        if (abs(g) < 0.035 || abs(h) < 0.035 || abs(g * h) < 0.004) return null
        val u = b * (1 + g) - a
        val v = d * (1 + h) - a
        val f2 = -u.dot(v) / (g * h)
        if (f2 <= 0.0) return null
        val f = sqrt(f2)
        return f.takeIf { (it / longSide) in 0.42..2.2 }
    }

    private fun visualNormalHint(a: Vec, b: Vec, c: Vec, d: Vec, focal: Double): Triple<Double, Double, Double>? {
        val bc = b - c
        val dc = d - c
        val delta = (a - b) - (d - c)
        val det = bc.cross(dc)
        if (abs(det) < 1e-6) return null
        val g = delta.cross(dc) / det
        val h = bc.cross(delta) / det
        if (1 + g <= 0.05 || 1 + h <= 0.05 || 1 + g + h <= 0.05) return null
        if (max(abs(g), abs(h)) < 0.04) return null
        val u = b * (1 + g) - a
        val v = d * (1 + h) - a
        val ux = u.x; val uy = u.y; val uz = focal * g
        val vx = v.x; val vy = v.y; val vz = focal * h
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val nLen = sqrt(nx * nx + ny * ny + nz * nz)
        if (nLen < 1e-6) return null
        if (nz < 0.0) { nx = -nx; ny = -ny; nz = -nz }
        if (nz / nLen < 0.25) return null
        return Triple(nx / nLen, ny / nLen, nz / nLen)
    }

    /**
     * Constrained 3D SO(3) rectangle reprojection optimizer (Levenberg-Marquardt).
     * Enforces exact 90° rectangle corners in 3D via R = [u, v, n] ∈ SO(3), avoiding the
     * classic closed-form K^-1 H orthoErr blowup on noisy corners.
     */
    private fun fit3DRectangle(
        obsX: DoubleArray,
        obsY: DoubleArray,
        initNx: Double,
        initNy: Double,
        initNz: Double,
        lockNormal: Boolean
    ): Fit3D? {
        val nLen = sqrt(initNx * initNx + initNy * initNy + initNz * initNz)
        if (nLen < 1e-6) return null
        val n0x = initNx / nLen
        val n0y = initNy / nLen
        val n0z = initNz / nLen

        // Initial back-projection onto n0 · P = 1
        val px = DoubleArray(4)
        val py = DoubleArray(4)
        val pz = DoubleArray(4)
        var cz = 0.0
        for (i in 0..3) {
            val den = n0x * obsX[i] + n0y * obsY[i] + n0z
            if (den <= 0.12) return null
            val inv = 1.0 / den
            px[i] = obsX[i] * inv
            py[i] = obsY[i] * inv
            pz[i] = inv
            cz += inv
        }
        cz *= 0.25
        if (cz <= 1e-6) return null
        var cx = 0.0
        var cy = 0.0
        for (i in 0..3) {
            px[i] /= cz
            py[i] /= cz
            pz[i] /= cz
            cx += px[i]
            cy += py[i]
        }
        cx *= 0.25
        cy *= 0.25

        val uxRaw = ((px[1] - px[0]) + (px[2] - px[3])) * 0.5
        val uyRaw = ((py[1] - py[0]) + (py[2] - py[3])) * 0.5
        val uzRaw = ((pz[1] - pz[0]) + (pz[2] - pz[3])) * 0.5
        val vxRaw = ((px[3] - px[0]) + (px[2] - px[1])) * 0.5
        val vyRaw = ((py[3] - py[0]) + (py[2] - py[1])) * 0.5
        val vzRaw = ((pz[3] - pz[0]) + (pz[2] - pz[1])) * 0.5

        var hw = sqrt(uxRaw * uxRaw + uyRaw * uyRaw + uzRaw * uzRaw) * 0.5
        var hh = sqrt(vxRaw * vxRaw + vyRaw * vyRaw + vzRaw * vzRaw) * 0.5
        if (hw < 1e-4 || hh < 1e-4) return null

        // Build initial orthonormal R = [u, v, n] (stored row-major 3x3).
        val un = uxRaw * n0x + uyRaw * n0y + uzRaw * n0z
        var u0x = uxRaw - un * n0x
        var u0y = uyRaw - un * n0y
        var u0z = uzRaw - un * n0z
        val u0Len = sqrt(u0x * u0x + u0y * u0y + u0z * u0z)
        if (u0Len < 1e-6) return null
        u0x /= u0Len; u0y /= u0Len; u0z /= u0Len
        // v = n x u (matches clockwise image ordering where +u is right, +v is down, +n is into page)
        var v0x = n0y * u0z - n0z * u0y
        var v0y = n0z * u0x - n0x * u0z
        var v0z = n0x * u0y - n0y * u0x
        // Ensure v aligns with observed top->bottom direction (flip sign if needed).
        if (v0x * vxRaw + v0y * vyRaw + v0z * vzRaw < 0.0) {
            v0x = -v0x; v0y = -v0y; v0z = -v0z
        }

        var rot = doubleArrayOf(
            u0x, v0x, n0x,
            u0y, v0y, n0y,
            u0z, v0z, n0z
        )

        val signsU = doubleArrayOf(-1.0, 1.0, 1.0, -1.0)
        val signsV = doubleArrayOf(-1.0, -1.0, 1.0, 1.0)

        fun computeResiduals(rMat: DoubleArray, cX: Double, cY: Double, hW: Double, hH: Double, out: DoubleArray): Boolean {
            val uX = rMat[0]; val uY = rMat[3]; val uZ = rMat[6]
            val vX = rMat[1]; val vY = rMat[4]; val vZ = rMat[7]
            for (i in 0..3) {
                val su = signsU[i]
                val sv = signsV[i]
                val X = cX + su * hW * uX + sv * hH * vX
                val Y = cY + su * hW * uY + sv * hH * vY
                val Z = 1.0 + su * hW * uZ + sv * hH * vZ
                if (Z <= 0.05) return false
                out[i * 2] = X / Z - obsX[i]
                out[i * 2 + 1] = Y / Z - obsY[i]
            }
            return true
        }

        fun rodrigues(wx: Double, wy: Double, wz: Double): DoubleArray {
            val th = sqrt(wx * wx + wy * wy + wz * wz)
            if (th < 1e-9) {
                return doubleArrayOf(
                    1.0, -wz, wy,
                    wz, 1.0, -wx,
                    -wy, wx, 1.0
                )
            }
            val kx = wx / th; val ky = wy / th; val kz = wz / th
            val cs = cos(th); val sn = sin(th); val v = 1.0 - cs
            return doubleArrayOf(
                cs + kx * kx * v, kx * ky * v - kz * sn, kx * kz * v + ky * sn,
                ky * kx * v + kz * sn, cs + ky * ky * v, ky * kz * v - kx * sn,
                kz * kx * v - ky * sn, kz * ky * v + kx * sn, cs + kz * kz * v
            )
        }

        fun mul3(aM: DoubleArray, bM: DoubleArray): DoubleArray {
            val out = DoubleArray(9)
            for (r in 0..2) {
                for (c in 0..2) {
                    out[r * 3 + c] = aM[r * 3] * bM[c] + aM[r * 3 + 1] * bM[3 + c] + aM[r * 3 + 2] * bM[6 + c]
                }
            }
            return out
        }

        val nParams = if (lockNormal) 5 else 7
        val res = DoubleArray(8)
        val resTmp = DoubleArray(8)
        val resCand = DoubleArray(8)
        if (!computeResiduals(rot, cx, cy, hw, hh, res)) return null
        var cost = 0.0
        for (i in 0..7) cost += res[i] * res[i]

        val jac = DoubleArray(8 * nParams)
        val jtj = Array(nParams) { DoubleArray(nParams) }
        val jtr = DoubleArray(nParams)
        var lambda = 1e-3
        val eps = 1e-5

        for (iter in 0 until 24) {
            var jacOk = true
            for (k in 0 until nParams) {
                val ok = if (lockNormal) {
                    when (k) {
                        0 -> computeResiduals(mul3(rot, rodrigues(0.0, 0.0, eps)), cx, cy, hw, hh, resTmp)
                        1 -> computeResiduals(rot, cx + eps, cy, hw, hh, resTmp)
                        2 -> computeResiduals(rot, cx, cy + eps, hw, hh, resTmp)
                        3 -> computeResiduals(rot, cx, cy, hw + eps, hh, resTmp)
                        else -> computeResiduals(rot, cx, cy, hw, hh + eps, resTmp)
                    }
                } else {
                    when (k) {
                        0 -> computeResiduals(mul3(rot, rodrigues(eps, 0.0, 0.0)), cx, cy, hw, hh, resTmp)
                        1 -> computeResiduals(mul3(rot, rodrigues(0.0, eps, 0.0)), cx, cy, hw, hh, resTmp)
                        2 -> computeResiduals(mul3(rot, rodrigues(0.0, 0.0, eps)), cx, cy, hw, hh, resTmp)
                        3 -> computeResiduals(rot, cx + eps, cy, hw, hh, resTmp)
                        4 -> computeResiduals(rot, cx, cy + eps, hw, hh, resTmp)
                        5 -> computeResiduals(rot, cx, cy, hw + eps, hh, resTmp)
                        else -> computeResiduals(rot, cx, cy, hw, hh + eps, resTmp)
                    }
                }
                if (!ok) {
                    jacOk = false
                    break
                }
                for (i in 0..7) jac[i * nParams + k] = (resTmp[i] - res[i]) / eps
            }
            if (!jacOk) break

            for (a in 0 until nParams) {
                var rhs = 0.0
                for (i in 0..7) rhs -= jac[i * nParams + a] * res[i]
                jtr[a] = rhs
                for (b in 0 until nParams) {
                    var sum = 0.0
                    for (i in 0..7) sum += jac[i * nParams + a] * jac[i * nParams + b]
                    jtj[a][b] = sum
                }
                jtj[a][a] += lambda * max(jtj[a][a], 1e-4)
            }

            val step = solveLinearSystem(jtj, jtr)
            if (step == null) {
                lambda *= 10.0
                continue
            }

            val nextRot: DoubleArray
            val nextCx: Double
            val nextCy: Double
            val nextHw: Double
            val nextHh: Double
            if (lockNormal) {
                nextRot = mul3(rot, rodrigues(0.0, 0.0, step[0]))
                nextCx = cx + step[1]
                nextCy = cy + step[2]
                nextHw = hw + step[3]
                nextHh = hh + step[4]
            } else {
                nextRot = mul3(rot, rodrigues(step[0], step[1], step[2]))
                nextCx = cx + step[3]
                nextCy = cy + step[4]
                nextHw = hw + step[5]
                nextHh = hh + step[6]
            }

            if (nextHw <= 1e-4 || nextHh <= 1e-4 || !computeResiduals(nextRot, nextCx, nextCy, nextHw, nextHh, resCand)) {
                lambda *= 10.0
                continue
            }
            var nextCost = 0.0
            for (i in 0..7) nextCost += resCand[i] * resCand[i]

            if (nextCost < cost) {
                rot = nextRot
                cx = nextCx
                cy = nextCy
                hw = nextHw
                hh = nextHh
                System.arraycopy(resCand, 0, res, 0, 8)
                cost = nextCost
                lambda = max(lambda * 0.3, 1e-7)
                var maxStep = 0.0
                for (s in step) if (abs(s) > maxStep) maxStep = abs(s)
                if (maxStep < 1e-7) break
            } else {
                lambda *= 5.0
                if (lambda > 1e8) break
            }
        }

        var fnx = rot[2]
        var fny = rot[5]
        var fnz = rot[8]
        if (fnz < 0.0) {
            fnx = -fnx; fny = -fny; fnz = -fnz
        }
        return Fit3D(hw / hh, sqrt(cost * 0.25), fnx, fny, fnz)
    }

    private fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) a[r][c] else b[r] } }
        for (col in 0 until n) {
            var piv = col
            var maxAbs = abs(m[col][col])
            for (r in col + 1 until n) {
                val v = abs(m[r][col])
                if (v > maxAbs) {
                    maxAbs = v
                    piv = r
                }
            }
            if (maxAbs < 1e-14) return null
            if (piv != col) {
                val tmp = m[col]
                m[col] = m[piv]
                m[piv] = tmp
            }
            val diag = m[col][col]
            for (j in col..n) m[col][j] /= diag
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col]
                if (f != 0.0) {
                    for (j in col..n) m[r][j] -= f * m[col][j]
                }
            }
        }
        return DoubleArray(n) { m[it][n] }
    }
}
