package app.postsnap

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class PhotoFilter(
    val key: String,
    val label: String,
    val description: String
) {
    ORIGINAL("original", "Original", "Unprocessed photo"),
    ENHANCE("enhance", "Auto", "Adaptive white balance, shadow lift & natural color"),
    VIVID("vivid", "Vivid", "Richer vibrance & crisp contrast"),
    WARM("warm", "Warm", "Soft archival paper warmth"),
    DOCUMENT("document", "Clean Doc", "Flat white paper & crisp handwriting"),
    MONO("mono", "B&W", "High-contrast monochrome print");

    companion object {
        val DEFAULT: PhotoFilter = ENHANCE
        fun fromKey(key: String?): PhotoFilter = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

internal data class SceneMetrics(
    val pLow: Int,
    val pHigh: Int,
    val meanL: Double,
    val paperScore: Double,
    val castA: Double,
    val castB: Double
)

private inline fun <T : Mat, R> T.useMat(block: (T) -> R): R = try {
    block(this)
} finally {
    release()
}

// Pure-Kotlin scene analyzer on downscaled CIE Lab planes:
// 1. Measures luminance percentiles (1.2% / 98.8%) and mean.
// 2. Estimates paperScore in [0, 1] from bright low-chroma coverage so paper backs get
//    smooth illumination flattening while full-bleed dark/colorful artwork stays untouched.
// 3. Estimates indoor illuminant cast strictly from near-neutral bright highlights so
//    saturated red/blue/sunset artwork never gets falsely white-balanced.
internal fun analyzeLabScene(lBytes: ByteArray, aBytes: ByteArray, bBytes: ByteArray): SceneMetrics {
    val total = minOf(lBytes.size, aBytes.size, bBytes.size)
    if (total <= 0) return SceneMetrics(0, 255, 128.0, 0.0, 0.0, 0.0)

    val hist = IntArray(256)
    var sumL = 0L
    var paperPixels = 0
    for (i in 0 until total) {
        val l = lBytes[i].toInt() and 0xff
        val a = (aBytes[i].toInt() and 0xff) - 128
        val b = (bBytes[i].toInt() and 0xff) - 128
        hist[l]++
        sumL += l
        if (l >= 140 && a * a + b * b <= 26 * 26) paperPixels++
    }
    val lowTarget = (total * 0.012).toInt().coerceAtLeast(1)
    val highTarget = (total * 0.988).toInt().coerceAtMost(total)
    var acc = 0
    var pLow = 0
    var pHigh = 255
    var foundLow = false
    for (i in 0..255) {
        acc += hist[i]
        if (!foundLow && acc >= lowTarget) {
            pLow = i
            foundLow = true
        }
        if (acc >= highTarget) {
            pHigh = i
            break
        }
    }
    val meanL = sumL.toDouble() / total
    val paperFrac = paperPixels.toDouble() / total
    val paperScore = ((paperFrac - 0.24) / 0.40).coerceIn(0.0, 1.0)

    // Measure illuminant color cast only from near-neutral bright highlights.
    val hiCut = max(135, pHigh - 42)
    var castASum = 0.0
    var castBSum = 0.0
    var castWeightSum = 0.0
    var castCount = 0
    for (i in 0 until total) {
        val l = lBytes[i].toInt() and 0xff
        if (l < hiCut) continue
        val da = (aBytes[i].toInt() and 0xff) - 128.0
        val db = (bBytes[i].toInt() and 0xff) - 128.0
        val chroma = hypot(da, db)
        if (chroma <= 32.0) {
            // Neutral highlights carry higher confidence than slightly tinted ones.
            val w = (1.0 - chroma / 36.0) * ((l - hiCut + 8.0) / 50.0)
            castASum += da * w
            castBSum += db * w
            castWeightSum += w
            castCount++
        }
    }
    val minCastPixels = (total * 0.025).toInt().coerceAtLeast(8)
    val (castA, castB) = if (castCount >= minCastPixels && castWeightSum > 1e-3) {
        (castASum / castWeightSum) to (castBSum / castWeightSum)
    } else {
        0.0 to 0.0
    }
    return SceneMetrics(pLow, pHigh, meanL, paperScore, castA, castB)
}

internal fun computeLuminanceStats(bytes: ByteArray): Triple<Int, Int, Double> {
    if (bytes.isEmpty()) return Triple(0, 255, 128.0)
    val hist = IntArray(256)
    var sum = 0L
    for (b in bytes) {
        val v = b.toInt() and 0xff
        hist[v]++
        sum += v
    }
    val total = bytes.size
    val lowTarget = (total * 0.012).toInt().coerceAtLeast(1)
    val highTarget = (total * 0.988).toInt().coerceAtMost(total)
    var acc = 0
    var pLow = 0
    var pHigh = 255
    var foundLow = false
    for (i in 0..255) {
        acc += hist[i]
        if (!foundLow && acc >= lowTarget) {
            pLow = i
            foundLow = true
        }
        if (acc >= highTarget) {
            pHigh = i
            break
        }
    }
    return Triple(pLow, pHigh, sum.toDouble() / total)
}

// Pure-Kotlin monotonic 256-entry filmic anti-haze tone curve (no CLAHE washout).
internal fun buildToneCurveLut(
    pLow: Int,
    pHigh: Int,
    meanL: Double,
    blackStrength: Double,
    whiteStrength: Double,
    contrastPunch: Double,
    gamma: Double
): ByteArray {
    // Protect genuinely dark/night artwork from being lifted into washed-out gray.
    val darkGuard = ((meanL - 52.0) / 52.0).coerceIn(0.30, 1.0)
    val effWhiteStrength = if (pHigh < 130) whiteStrength * 0.30 else whiteStrength * darkGuard

    val clampedLow = pLow.coerceIn(0, 78).toDouble()
    val clampedHigh = pHigh.coerceIn(135, 255).toDouble()
    val srcLow = (clampedLow * blackStrength).coerceIn(0.0, 68.0)
    val srcHigh = (255.0 - (255.0 - clampedHigh) * effWhiteStrength).coerceIn(max(srcLow + 68.0, 158.0), 255.0)
    val span = (srcHigh - srcLow).coerceAtLeast(1.0)

    return ByteArray(256) { i ->
        val rawT = ((i - srcLow) / span).coerceIn(0.0, 1.0)
        val gammaT = rawT.pow(gamma)
        val curved = (gammaT - contrastPunch * sin(2.0 * PI * gammaT) / (2.0 * PI)).coerceIn(0.0, 1.0)
        (curved * 255.0).roundToInt().coerceIn(0, 255).toByte()
    }
}

// Non-linear Lab vibrance + pre-boost white-balance correction LUT:
// Neutralizes indoor color cast first, then lifts muted/hazy colors more than already-vivid hues
// so colors gain clean depth without clipping into neon oversaturation.
internal fun buildVibranceLut(
    vibranceBoost: Double,
    wbShift: Double = 0.0,
    tintShift: Double = 0.0
): ByteArray = ByteArray(256) { i ->
    val centered = (i - 128.0) + wbShift
    val norm = centered / 128.0
    val protection = 1.0 - min(1.0, abs(norm) / 0.44)
    val boosted = centered * (1.0 + vibranceBoost * protection)
    (boosted + 128.0 + tintShift).roundToInt().coerceIn(0, 255).toByte()
}

internal object PhotoFilters {
    private data class Params(
        val blackStrength: Double,
        val whiteStrength: Double,
        val contrastPunch: Double,
        val gamma: Double,
        val wbStrength: Double,
        val vibrance: Double,
        val aTint: Double = 0.0,
        val bTint: Double = 0.0,
        val sharpenAmount: Double = 0.22,
        val adaptivePaperFlatten: Double = 0.0,
        val forcedPaperFlatten: Double = 0.0,
        val monochrome: Boolean = false
    )

    private fun paramsFor(filter: PhotoFilter): Params? = when (filter) {
        PhotoFilter.ORIGINAL -> null
        PhotoFilter.ENHANCE -> Params(
            blackStrength = 0.84,
            whiteStrength = 0.90,
            contrastPunch = 0.14,
            gamma = 0.97,
            wbStrength = 0.72,
            vibrance = 0.18,
            sharpenAmount = 0.22,
            adaptivePaperFlatten = 0.58
        )
        PhotoFilter.VIVID -> Params(
            blackStrength = 0.88,
            whiteStrength = 0.92,
            contrastPunch = 0.24,
            gamma = 0.96,
            wbStrength = 0.60,
            vibrance = 0.36,
            sharpenAmount = 0.26,
            adaptivePaperFlatten = 0.26
        )
        PhotoFilter.WARM -> Params(
            blackStrength = 0.78,
            whiteStrength = 0.84,
            contrastPunch = 0.12,
            gamma = 0.98,
            wbStrength = 0.25,
            vibrance = 0.12,
            aTint = 1.5,
            bTint = 5.5,
            sharpenAmount = 0.18,
            adaptivePaperFlatten = 0.28
        )
        PhotoFilter.DOCUMENT -> Params(
            blackStrength = 0.88,
            whiteStrength = 0.96,
            contrastPunch = 0.26,
            gamma = 0.93,
            wbStrength = 0.82,
            vibrance = 0.16,
            sharpenAmount = 0.30,
            forcedPaperFlatten = 0.76
        )
        PhotoFilter.MONO -> Params(
            blackStrength = 0.86,
            whiteStrength = 0.92,
            contrastPunch = 0.24,
            gamma = 0.97,
            wbStrength = 0.0,
            vibrance = 0.0,
            sharpenAmount = 0.26,
            adaptivePaperFlatten = 0.48,
            monochrome = true
        )
    }

    /**
     * Returns a newly allocated enhanced Bitmap, or [source] directly when [filter] is ORIGINAL.
     * Caller owns recycling of the returned bitmap when `result !== source`.
     */
    fun apply(source: Bitmap, filter: PhotoFilter): Bitmap {
        val params = paramsFor(filter) ?: return source
        if (!Vision.loaded || source.isRecycled || source.width < 2 || source.height < 2) return source
        return Mat().useMat { rgba ->
            Utils.bitmapToMat(source, rgba)
            Mat().useMat { rgb ->
                Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
                Mat().useMat { lab ->
                    Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
                    val channels = ArrayList<Mat>(3)
                    Core.split(lab, channels)
                    try {
                        val lMat = channels[0]
                        val aMat = channels[1]
                        val bMat = channels[2]

                        // 1. Analyze scene on a fast compact copy (< 1ms).
                        val scene = Mat().useMat { smallLab ->
                            val scale = min(1.0, 260.0 / max(lab.cols(), lab.rows()))
                            if (scale < 1.0) {
                                Imgproc.resize(lab, smallLab, Size(), scale, scale, Imgproc.INTER_AREA)
                            } else {
                                lab.copyTo(smallLab)
                            }
                            val sCh = ArrayList<Mat>(3)
                            Core.split(smallLab, sCh)
                            try {
                                val n = smallLab.rows() * smallLab.cols()
                                val lB = ByteArray(n).also { sCh[0].get(0, 0, it) }
                                val aB = ByteArray(n).also { sCh[1].get(0, 0, it) }
                                val bB = ByteArray(n).also { sCh[2].get(0, 0, it) }
                                analyzeLabScene(lB, aB, bB)
                            } finally {
                                sCh.forEach(Mat::release)
                            }
                        }

                        // 2. Morphological-closing illumination flattening:
                        // Erases ink/text cleanly before estimating the 2D lighting surface so phone shadows
                        // and uneven desk lamps flatten out with zero halos around text or stamps.
                        val flattenBlend = max(params.forcedPaperFlatten, params.adaptivePaperFlatten * scene.paperScore)
                        var pLow = scene.pLow
                        var pHigh = scene.pHigh
                        var meanL = scene.meanL
                        if (flattenBlend >= 0.06) {
                            Mat().useMat { bg ->
                                val down = min(1.0, 220.0 / max(lMat.cols(), lMat.rows()))
                                Mat().useMat { tiny ->
                                    Imgproc.resize(lMat, tiny, Size(), down, down, Imgproc.INTER_AREA)
                                    val kClose = (min(tiny.cols(), tiny.rows()) / 9).coerceIn(11, 29) or 1
                                    Imgproc.getStructuringElement(
                                        Imgproc.MORPH_ELLIPSE,
                                        Size(kClose.toDouble(), kClose.toDouble())
                                    ).useMat { kernel ->
                                        Imgproc.morphologyEx(tiny, tiny, Imgproc.MORPH_CLOSE, kernel)
                                    }
                                    val kSmooth = (kClose * 1.5).roundToInt().coerceIn(15, 45) or 1
                                    Imgproc.GaussianBlur(tiny, tiny, Size(kSmooth.toDouble(), kSmooth.toDouble()), 0.0)
                                    // Floor dark background estimate so shadows never blow up noise.
                                    Core.max(tiny, Scalar(48.0), tiny)
                                    Imgproc.resize(tiny, bg, lMat.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
                                }
                                Mat().useMat { flat ->
                                    Core.divide(lMat, bg, flat, 244.0)
                                    Core.addWeighted(lMat, 1.0 - flattenBlend, flat, flattenBlend, 0.0, lMat)
                                }
                            }
                            // Refresh luminance percentiles after shading normalization.
                            val stats = Mat().useMat { sample ->
                                val s = min(1.0, 260.0 / max(lMat.cols(), lMat.rows()))
                                if (s < 1.0) Imgproc.resize(lMat, sample, Size(), s, s, Imgproc.INTER_AREA)
                                else lMat.copyTo(sample)
                                val bytes = ByteArray(sample.rows() * sample.cols())
                                sample.get(0, 0, bytes)
                                computeLuminanceStats(bytes)
                            }
                            pLow = stats.first
                            pHigh = stats.second
                            meanL = stats.third
                        }

                        // 3. Clean filmic anti-haze luminance tone curve (no CLAHE haze/blotches).
                        val lLutBytes = buildToneCurveLut(
                            pLow = pLow,
                            pHigh = pHigh,
                            meanL = meanL,
                            blackStrength = params.blackStrength,
                            whiteStrength = params.whiteStrength,
                            contrastPunch = params.contrastPunch,
                            gamma = params.gamma
                        )
                        Mat(1, 256, CvType.CV_8UC1).useMat { lutMat ->
                            lutMat.put(0, 0, lLutBytes)
                            Core.LUT(lMat, lutMat, lMat)
                        }

                        // 4. Luminance-only crisp unsharp mask (never sharpens chroma noise or adds color fringes).
                        if (params.sharpenAmount > 0.0 && max(lMat.cols(), lMat.rows()) >= 240) {
                            Mat().useMat { blurredL ->
                                Imgproc.GaussianBlur(lMat, blurredL, Size(0.0, 0.0), 1.05)
                                Core.addWeighted(
                                    lMat,
                                    1.0 + params.sharpenAmount,
                                    blurredL,
                                    -params.sharpenAmount,
                                    0.0,
                                    lMat
                                )
                            }
                        }

                        // 5. Highlight-guided white balance + non-linear Vibrance (or pure monochrome).
                        if (params.monochrome) {
                            aMat.setTo(Scalar(128.0))
                            bMat.setTo(Scalar(128.0))
                        } else {
                            val wbA = (-scene.castA * params.wbStrength).coerceIn(-7.5, 7.5)
                            val wbB = (-scene.castB * params.wbStrength).coerceIn(-12.0, 12.0)
                            if (params.vibrance != 0.0 || abs(wbA) > 0.25 || abs(wbB) > 0.25 ||
                                params.aTint != 0.0 || params.bTint != 0.0
                            ) {
                                Mat(1, 256, CvType.CV_8UC1).useMat { lutMat ->
                                    lutMat.put(0, 0, buildVibranceLut(params.vibrance, wbA, params.aTint))
                                    Core.LUT(aMat, lutMat, aMat)
                                    lutMat.put(0, 0, buildVibranceLut(params.vibrance, wbB, params.bTint))
                                    Core.LUT(bMat, lutMat, bMat)
                                }
                            }
                        }

                        Core.merge(channels, lab)
                    } finally {
                        channels.forEach(Mat::release)
                    }

                    Imgproc.cvtColor(lab, rgb, Imgproc.COLOR_Lab2RGB)
                    Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
                }
            }
            Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also { out ->
                Utils.matToBitmap(rgba, out)
            }
        }
    }
}
