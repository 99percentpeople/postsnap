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
    ENHANCE("enhance", "Enhance", "Clears gray haze with crisp whites & natural color"),
    VIVID("vivid", "Vivid", "Richer colors & punchier contrast"),
    WARM("warm", "Warm", "Soft archival paper warmth"),
    DOCUMENT("document", "Clean Doc", "Bright white paper & sharp text"),
    MONO("mono", "B&W", "High-contrast monochrome print");

    companion object {
        val DEFAULT: PhotoFilter = ENHANCE
        fun fromKey(key: String?): PhotoFilter = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

private inline fun <T : Mat, R> T.useMat(block: (T) -> R): R = try {
    block(this)
} finally {
    release()
}

// Pure-Kotlin monotonic 256-entry tone curve for anti-haze dynamic range recovery & subtle S-curve punch.
internal fun buildToneCurveLut(
    pLow: Int,
    pHigh: Int,
    meanL: Double,
    blackStrength: Double,
    whiteStrength: Double,
    contrastPunch: Double,
    gamma: Double
): ByteArray {
    // Protect intentionally dark/night postcards from being over-brightened into washed-out gray.
    val darkGuard = ((meanL - 55.0) / 55.0).coerceIn(0.35, 1.0)
    val effWhiteStrength = if (pHigh < 130) whiteStrength * 0.35 else whiteStrength * darkGuard

    val clampedLow = pLow.coerceIn(0, 74).toDouble()
    val clampedHigh = pHigh.coerceIn(135, 255).toDouble()
    val srcLow = (clampedLow * blackStrength).coerceIn(0.0, 64.0)
    val srcHigh = (255.0 - (255.0 - clampedHigh) * effWhiteStrength).coerceIn(max(srcLow + 72.0, 162.0), 255.0)
    val span = (srcHigh - srcLow).coerceAtLeast(1.0)

    return ByteArray(256) { i ->
        val rawT = ((i - srcLow) / span).coerceIn(0.0, 1.0)
        // Soft shoulder/toe roll-off avoids clipping paper grain or shadow details.
        val gammaT = rawT.pow(gamma)
        val curved = (gammaT - contrastPunch * sin(2.0 * PI * gammaT) / (2.0 * PI)).coerceIn(0.0, 1.0)
        (curved * 255.0).roundToInt().coerceIn(0, 255).toByte()
    }
}

internal fun buildChromaLut(scale: Double, shift: Double = 0.0): ByteArray = ByteArray(256) { i ->
    val v = (i - 128.0) * scale + 128.0 + shift
    v.roundToInt().coerceIn(0, 255).toByte()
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
    val lowTarget = (total * 0.015).toInt().coerceAtLeast(1)
    val highTarget = (total * 0.985).toInt().coerceAtMost(total)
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

internal object PhotoFilters {
    private data class Params(
        val blackStrength: Double,
        val whiteStrength: Double,
        val contrastPunch: Double,
        val gamma: Double,
        val claheClip: Double,
        val claheBlend: Double,
        val chromaScale: Double,
        val aShift: Double = 0.0,
        val bShift: Double = 0.0,
        val sharpenAmount: Double = 0.20,
        val flattenPaper: Boolean = false,
        val monochrome: Boolean = false
    )

    private fun paramsFor(filter: PhotoFilter): Params? = when (filter) {
        PhotoFilter.ORIGINAL -> null
        PhotoFilter.ENHANCE -> Params(
            blackStrength = 0.72,
            whiteStrength = 0.80,
            contrastPunch = 0.12,
            gamma = 0.96,
            claheClip = 1.5,
            claheBlend = 0.20,
            chromaScale = 1.14,
            sharpenAmount = 0.22
        )
        PhotoFilter.VIVID -> Params(
            blackStrength = 0.78,
            whiteStrength = 0.84,
            contrastPunch = 0.22,
            gamma = 0.95,
            claheClip = 2.0,
            claheBlend = 0.26,
            chromaScale = 1.32,
            sharpenAmount = 0.28
        )
        PhotoFilter.WARM -> Params(
            blackStrength = 0.68,
            whiteStrength = 0.76,
            contrastPunch = 0.11,
            gamma = 0.97,
            claheClip = 1.4,
            claheBlend = 0.18,
            chromaScale = 1.08,
            aShift = 1.5,
            bShift = 5.5,
            sharpenAmount = 0.18
        )
        PhotoFilter.DOCUMENT -> Params(
            blackStrength = 0.80,
            whiteStrength = 0.92,
            contrastPunch = 0.24,
            gamma = 0.92,
            claheClip = 1.8,
            claheBlend = 0.18,
            chromaScale = 1.18,
            sharpenAmount = 0.32,
            flattenPaper = true
        )
        PhotoFilter.MONO -> Params(
            blackStrength = 0.78,
            whiteStrength = 0.84,
            contrastPunch = 0.22,
            gamma = 0.97,
            claheClip = 2.1,
            claheBlend = 0.28,
            chromaScale = 0.0,
            sharpenAmount = 0.26,
            monochrome = true
        )
    }

    /**
     * Returns a newly allocated filtered Bitmap, or [source] directly when [filter] is ORIGINAL.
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

                        // 1. Optional uneven-shadow flattening for Clean Doc mode
                        if (params.flattenPaper) {
                            Mat().useMat { bg ->
                                val down = min(1.0, 240.0 / max(lMat.cols(), lMat.rows()))
                                Mat().useMat { tiny ->
                                    Imgproc.resize(lMat, tiny, Size(), down, down, Imgproc.INTER_AREA)
                                    val k = (min(tiny.cols(), tiny.rows()) / 6).coerceIn(11, 41) or 1
                                    Imgproc.GaussianBlur(tiny, tiny, Size(k.toDouble(), k.toDouble()), 0.0)
                                    Imgproc.resize(tiny, bg, lMat.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
                                }
                                Mat().useMat { flat ->
                                    Core.divide(lMat, bg, flat, 244.0)
                                    Core.addWeighted(lMat, 0.44, flat, 0.56, 0.0, lMat)
                                }
                            }
                        }

                        // Measure luminance histogram on a compact downscaled copy (< 1ms).
                        val (pLow, pHigh, meanL) = Mat().useMat { sample ->
                            val scale = min(1.0, 280.0 / max(lMat.cols(), lMat.rows()))
                            if (scale < 1.0) {
                                Imgproc.resize(lMat, sample, Size(), scale, scale, Imgproc.INTER_AREA)
                            } else {
                                lMat.copyTo(sample)
                            }
                            val bytes = ByteArray(sample.rows() * sample.cols())
                            sample.get(0, 0, bytes)
                            computeLuminanceStats(bytes)
                        }

                        // 2. Anti-haze tone LUT stretch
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

                        // 3. Soft local clarity (CLAHE blended subtly to avoid halos)
                        if (params.claheBlend > 0.0) {
                            Mat().useMat { claheL ->
                                val clahe = Imgproc.createCLAHE(params.claheClip, Size(8.0, 8.0))
                                clahe.apply(lMat, claheL)
                                Core.addWeighted(lMat, 1.0 - params.claheBlend, claheL, params.claheBlend, 0.0, lMat)
                            }
                        }

                        // 4. Color vibrancy / archival warmth / monochrome
                        if (params.monochrome) {
                            aMat.setTo(Scalar(128.0))
                            bMat.setTo(Scalar(128.0))
                        } else if (params.chromaScale != 1.0 || params.aShift != 0.0 || params.bShift != 0.0) {
                            Mat(1, 256, CvType.CV_8UC1).useMat { lutMat ->
                                lutMat.put(0, 0, buildChromaLut(params.chromaScale, params.aShift))
                                Core.LUT(aMat, lutMat, aMat)
                                lutMat.put(0, 0, buildChromaLut(params.chromaScale, params.bShift))
                                Core.LUT(bMat, lutMat, bMat)
                            }
                        }

                        Core.merge(channels, lab)
                    } finally {
                        channels.forEach(Mat::release)
                    }

                    Imgproc.cvtColor(lab, rgb, Imgproc.COLOR_Lab2RGB)

                    // 5. Crisp micro-sharpen (scaled gently for smaller preview thumbnails)
                    if (params.sharpenAmount > 0.0 && max(rgb.cols(), rgb.rows()) >= 240) {
                        Mat().useMat { blurred ->
                            Imgproc.GaussianBlur(rgb, blurred, Size(0.0, 0.0), 1.15)
                            Core.addWeighted(rgb, 1.0 + params.sharpenAmount, blurred, -params.sharpenAmount, 0.0, rgb)
                        }
                    }

                    Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
                }
            }
            Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also { out ->
                Utils.matToBitmap(rgba, out)
            }
        }
    }
}
