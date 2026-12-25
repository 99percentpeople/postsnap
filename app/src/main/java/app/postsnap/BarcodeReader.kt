package app.postsnap

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.QRCodeDetector
import org.opencv.objdetect.QRCodeDetectorAruco
import zxingcpp.BarcodeReader
import kotlin.math.max
import kotlin.math.min

internal fun normalizeBarcodeFormat(raw: String): String = when (raw.trim().uppercase()) {
    "QR", "QR_CODE", "QRCODE" -> "QR_CODE"
    "MICRO_QR", "MICRO_QR_CODE" -> "MICRO_QR_CODE"
    "RMQR", "RMQR_CODE" -> "RMQR_CODE"
    "CODE128", "CODE_128" -> "CODE_128"
    "CODE39", "CODE_39" -> "CODE_39"
    "CODE93", "CODE_93" -> "CODE_93"
    "CODABAR" -> "CODABAR"
    "EAN13", "EAN_13" -> "EAN_13"
    "EAN8", "EAN_8" -> "EAN_8"
    "UPCA", "UPC_A" -> "UPC_A"
    "UPCE", "UPC_E" -> "UPC_E"
    "ITF", "ITF_14" -> "ITF"
    "PDF417", "PDF_417" -> "PDF_417"
    "AZTEC" -> "AZTEC"
    "DATAMATRIX", "DATA_MATRIX" -> "DATA_MATRIX"
    "DATABAR", "DATA_BAR", "RSS_14" -> "DATA_BAR"
    "DATA_BAR_EXPANDED", "RSS_EXPANDED" -> "DATA_BAR_EXPANDED"
    else -> raw.trim().uppercase().ifBlank { "QR_CODE" }
}

internal fun is2DBarcodeFormat(format: String): Boolean = when (normalizeBarcodeFormat(format)) {
    "QR_CODE", "MICRO_QR_CODE", "RMQR_CODE", "AZTEC", "DATA_MATRIX" -> true
    else -> false
}

internal fun formatBarcodeDisplayName(format: String): String = when (normalizeBarcodeFormat(format)) {
    "QR_CODE" -> "QR Code"
    "MICRO_QR_CODE" -> "Micro QR"
    "RMQR_CODE" -> "rMQR"
    "CODE_128" -> "Code 128"
    "CODE_39" -> "Code 39"
    "CODE_93" -> "Code 93"
    "CODABAR" -> "Codabar"
    "EAN_13" -> "EAN-13"
    "EAN_8" -> "EAN-8"
    "UPC_A" -> "UPC-A"
    "UPC_E" -> "UPC-E"
    "ITF" -> "ITF"
    "PDF_417" -> "PDF417"
    "AZTEC" -> "Aztec"
    "DATA_MATRIX" -> "Data Matrix"
    "DATA_BAR" -> "GS1 DataBar"
    "DATA_BAR_EXPANDED" -> "DataBar Expanded"
    else -> format
}

/**
 * 100% offline multi-format barcode reader powered by native ZXing-C++ (`zxing-cpp:android`),
 * with OpenCV ArUco QR fallback and crisp ZXing Core bitmap rendering for Detail/bright display.
 */
internal object OfflineBarcodeScanner {
    private const val TAG = "PostSnapBarcode"

    private val supportedFormats: Set<BarcodeReader.Format> = setOf(
        BarcodeReader.Format.QR_CODE,
        BarcodeReader.Format.MICRO_QR_CODE,
        BarcodeReader.Format.RMQR_CODE,
        BarcodeReader.Format.DATA_MATRIX,
        BarcodeReader.Format.AZTEC,
        BarcodeReader.Format.PDF_417,
        BarcodeReader.Format.CODE_128,
        BarcodeReader.Format.CODE_39,
        BarcodeReader.Format.CODE_93,
        BarcodeReader.Format.CODABAR,
        BarcodeReader.Format.EAN_13,
        BarcodeReader.Format.EAN_8,
        BarcodeReader.Format.UPC_A,
        BarcodeReader.Format.UPC_E,
        BarcodeReader.Format.ITF
    )

    private val reader: BarcodeReader? by lazy {
        runCatching {
            BarcodeReader(
                BarcodeReader.Options(
                    formats = supportedFormats,
                    tryHarder = true,
                    tryRotate = true,
                    tryInvert = true,
                    tryDownscale = true,
                    downscaleFactor = 2,
                    downscaleThreshold = 600,
                    minLineCount = 3,
                    maxNumberOfSymbols = 12,
                    textMode = BarcodeReader.TextMode.PLAIN
                )
            )
        }.onFailure {
            Log.w(TAG, "ZXing-C++ native reader unavailable, falling back to OpenCV QR", it)
        }.getOrNull()
    }

    fun scan(source: Bitmap, isBack: Boolean = false): List<CardBarcode> {
        if (source.isRecycled || source.width < 48 || source.height < 48) return emptyList()
        val found = LinkedHashMap<Pair<String, String>, CardBarcode>()

        // 1. Primary: native ZXing-C++ (handles QR, Code128, Code39, EAN, UPC, PDF417, Aztec, DataMatrix, etc.)
        val activeReader = reader
        if (activeReader != null) {
            val longest = max(source.width, source.height)
            val workBmp = if (longest > 1800) {
                val r = 1800f / longest
                Bitmap.createScaledBitmap(
                    source,
                    (source.width * r).toInt().coerceAtLeast(1),
                    (source.height * r).toInt().coerceAtLeast(1),
                    true
                )
            } else source
            try {
                val results = runCatching { activeReader.read(workBmp) }
                    .onFailure { Log.w(TAG, "ZXing-C++ read failed", it) }
                    .getOrDefault(emptyList())
                for (res in results) {
                    val value = res.text?.trim().orEmpty()
                    if (value.isEmpty() || res.format == BarcodeReader.Format.NONE) continue
                    val fmt = normalizeBarcodeFormat(res.format.name)
                    found.putIfAbsent(fmt to value, CardBarcode(format = fmt, value = value, back = isBack))
                }
            } finally {
                if (workBmp !== source && !workBmp.isRecycled) workBmp.recycle()
            }
        }

        // 2. Backup: OpenCV 4.12 ArUco/classic QR detector (catches warped/perspective QRs ZXing-C++ may skip).
        if (found.values.none { it.format == "QR_CODE" } && Vision.loaded) {
            for (payload in decodeOpenCvQr(source)) {
                found.putIfAbsent("QR_CODE" to payload, CardBarcode(format = "QR_CODE", value = payload, back = isBack))
            }
        }

        return found.values.toList()
    }

    private fun decodeOpenCvQr(source: Bitmap): List<String> = runCatching {
        val rgba = Mat()
        val gray = Mat()
        val work = Mat()
        try {
            Utils.bitmapToMat(source, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val scale = min(1.0, 1600.0 / max(gray.cols(), gray.rows()))
            if (scale < 0.99) Imgproc.resize(gray, work, Size(), scale, scale, Imgproc.INTER_AREA)
            else gray.copyTo(work)

            val found = mutableListOf<String>()
            runCatching {
                val aruco = QRCodeDetectorAruco()
                val decoded = ArrayList<String>()
                if (aruco.detectAndDecodeMulti(work, decoded)) {
                    decoded.map(String::trim).filter(String::isNotEmpty).forEach(found::add)
                }
            }
            if (found.isEmpty()) {
                runCatching {
                    val classic = QRCodeDetector()
                    val decoded = ArrayList<String>()
                    if (classic.detectAndDecodeMulti(work, decoded)) {
                        decoded.map(String::trim).filter(String::isNotEmpty).forEach(found::add)
                    } else {
                        classic.detectAndDecode(work).trim().takeIf(String::isNotEmpty)?.let(found::add)
                    }
                }
            }
            found.distinct()
        } finally {
            work.release()
            gray.release()
            rgba.release()
        }
    }.getOrDefault(emptyList())

    /**
     * Re-renders a saved [CardBarcode] as a crisp black-on-white scannable Bitmap using ZXing Core.
     */
    fun renderBitmap(barcode: CardBarcode, width: Int, height: Int): Bitmap? {
        if (barcode.value.isBlank() || width <= 0 || height <= 0) return null
        val zxingFormat = when (normalizeBarcodeFormat(barcode.format)) {
            "QR_CODE", "MICRO_QR_CODE", "RMQR_CODE" -> BarcodeFormat.QR_CODE
            "CODE_128" -> BarcodeFormat.CODE_128
            "CODE_39" -> BarcodeFormat.CODE_39
            "CODE_93" -> BarcodeFormat.CODE_93
            "CODABAR" -> BarcodeFormat.CODABAR
            "EAN_13" -> BarcodeFormat.EAN_13
            "EAN_8" -> BarcodeFormat.EAN_8
            "UPC_A" -> BarcodeFormat.UPC_A
            "UPC_E" -> BarcodeFormat.UPC_E
            "ITF" -> BarcodeFormat.ITF
            "PDF_417" -> BarcodeFormat.PDF_417
            "AZTEC" -> BarcodeFormat.AZTEC
            "DATA_MATRIX" -> BarcodeFormat.DATA_MATRIX
            else -> BarcodeFormat.QR_CODE
        }
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1
            )
            val matrix = MultiFormatWriter().encode(barcode.value, zxingFormat, width, height, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h) { idx ->
                if (matrix.get(idx % w, idx / w)) Color.BLACK else Color.WHITE
            }
            Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }
}
