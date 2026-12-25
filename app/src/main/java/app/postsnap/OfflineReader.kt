package app.postsnap

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.QRCodeDetector
import org.opencv.objdetect.QRCodeDetectorAruco
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Transcript(
    val text: String,
    val json: String,
    val qrPayloads: List<String> = emptyList(),
    val barcodes: List<CardBarcode> = emptyList()
)

data class TextBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width get() = (right - left).coerceAtLeast(1)
    val height get() = (bottom - top).coerceAtLeast(1)
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
}

internal data class OcrToken(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float,
    val scriptIndex: Int
) {
    val width get() = (right - left).coerceAtLeast(1)
    val height get() = (bottom - top).coerceAtLeast(1)
}

internal data class OcrLineCandidate(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float,
    val scriptIndex: Int,
    val elements: List<OcrToken> = emptyList()
) {
    val width get() = (right - left).coerceAtLeast(1)
    val height get() = (bottom - top).coerceAtLeast(1)
    val centerY get() = (top + bottom) / 2f
}

private val kanjiLikeKatakana = setOf(
    'ー', 'ロ', 'ニ', 'カ', 'タ', 'エ', 'ト', 'ハ', 'ノ', 'メ', 'ヘ', 'チ', 'ナ', 'リ', 'ミ', 'ム', 'ヒ'
)
private val invisibleChars = Regex("""[\u200B-\u200D\uFEFF]""")
private val structuredLatinToken = Regex("""(?i)(?:[a-z0-9._%+-]+@[a-z0-9.-]+|https?://\S+|www\.\S+|(?:\+?\d[\d\-().\s]{5,}\d)|[a-z0-9][a-z0-9._/-]*\.[a-z]{2,12})""")
private val pureAsciiToken = Regex("""^[A-Za-z0-9@._:+/()&#,'"-]{2,}$""")
private val dividerArtifactChars = setOf('|', '｜', '│', '┃', 'I', 'l', '!', '¡')

private fun isHanzi(c: Char) = c in '\u3400'..'\u9fff'
private fun isHiragana(c: Char) = c in '\u3040'..'\u309f'
private fun isKatakana(c: Char) = c in '\u30a0'..'\u30ff'
private fun isHangul(c: Char) = c in '\uac00'..'\ud7af' || c in '\u3130'..'\u318f'
private fun isIndicScript(c: Char) = c in '\u0900'..'\u0dff'
private fun isDevanagari(c: Char) = c in '\u0900'..'\u097f'
private fun isLatinWordChar(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in '\u00c0'..'\u024f'

internal fun parseTextBoxesJson(json: String?): List<TextBox> {
    if (json.isNullOrBlank() || json == "[]") return emptyList()
    return runCatching {
        val arr = JSONArray(json)
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONArray(i) ?: continue
                if (item.length() < 5) continue
                val text = item.optString(0).trim()
                if (text.isEmpty()) continue
                add(
                    TextBox(
                        text = text,
                        left = item.optInt(1),
                        top = item.optInt(2),
                        right = item.optInt(3),
                        bottom = item.optInt(4)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}

// Proportional script-native bonus: rewards genuinely native script text while preventing
// a single hallucinated Korean/Devanagari/Katakana glyph inside Latin/Chinese text from hijacking the line.
internal fun scriptNativeBonus(scriptIndex: Int, text: String): Float {
    val nonSpace = text.count { !it.isWhitespace() }
    if (nonSpace == 0) return 0f
    return when (scriptIndex) {
        0 -> {
            val latin = text.count(::isLatinWordChar)
            if (latin == 0) 0f else (0.14f * (latin.toFloat() / nonSpace).coerceIn(0.35f, 1f))
        }
        1 -> {
            val hanzi = text.count(::isHanzi)
            if (hanzi == 0) 0f else (0.14f + 0.16f * (hanzi.toFloat() / nonSpace).coerceIn(0f, 1f))
        }
        2 -> {
            val hira = text.count(::isHiragana)
            val allKata = text.count(::isKatakana)
            val clearKata = text.count { isKatakana(it) && it !in kanjiLikeKatakana }
            val hanzi = text.count(::isHanzi)
            when {
                hira > 0 -> {
                    val jpShare = ((hira + allKata + hanzi).toFloat() / nonSpace).coerceIn(0.4f, 1f)
                    0.22f + 0.18f * jpShare
                }
                clearKata >= 1 || (allKata >= 2 && allKata >= hanzi) -> {
                    val jpShare = ((allKata + hanzi).toFloat() / nonSpace).coerceIn(0.4f, 1f)
                    0.22f + 0.18f * jpShare
                }
                else -> 0f
            }
        }
        3 -> {
            val hangul = text.count(::isHangul)
            if (hangul == 0) 0f
            else {
                val frac = hangul.toFloat() / nonSpace
                if (hangul == 1 && nonSpace >= 4) 0.04f else 0.16f + 0.24f * frac
            }
        }
        4 -> {
            val deva = text.count(::isDevanagari)
            if (deva == 0) 0f
            else {
                val frac = deva.toFloat() / nonSpace
                if (deva <= 1 && nonSpace >= 4) 0.04f else 0.16f + 0.24f * frac
            }
        }
        // Script 5: PP-OCRv5 Mobile (unified Simplified/Traditional Chinese, Japanese, English & handwriting).
        else -> {
            val hanzi = text.count(::isHanzi)
            val hira = text.count(::isHiragana)
            val kata = text.count(::isKatakana)
            val latin = text.count(::isLatinWordChar)
            val cjk = hanzi + hira + kata
            when {
                cjk > 0 -> 0.20f + 0.18f * (cjk.toFloat() / nonSpace).coerceIn(0f, 1f)
                latin > 0 -> 0.14f * (latin.toFloat() / nonSpace).coerceIn(0.35f, 1f)
                else -> 0f
            }
        }
    }
}

private fun noisePenalty(text: String): Float {
    val nonSpace = text.count { !it.isWhitespace() }
    if (nonSpace == 0) return 1f
    val useful = text.count { it.isLetterOrDigit() || it in "@._+-:/()#" }
    val ratio = useful.toFloat() / nonSpace
    return if (ratio < 0.45f) 0.28f * (1f - ratio) else 0f
}

private fun structuredLatinBonus(scriptIndex: Int, text: String, confidence: Float): Float {
    if (scriptIndex != 0 || confidence < 0.45f) return 0f
    if (structuredLatinToken.containsMatchIn(text)) return 0.20f
    if (pureAsciiToken.matches(text) && text.any(Char::isLetterOrDigit)) return 0.12f
    return 0f
}

private fun joinFusedTokens(tokens: List<OcrToken>): String {
    if (tokens.isEmpty()) return ""
    val sb = StringBuilder(tokens[0].text)
    for (i in 1 until tokens.size) {
        val prev = tokens[i - 1]
        val cur = tokens[i]
        val a = prev.text.last()
        val b = cur.text.first()
        val gap = cur.left - prev.right
        val avgH = (prev.height + cur.height) * 0.5f
        val bothAscii = a.code < 128 && b.code < 128
        val asciiNeedsSpace = bothAscii &&
            (a.isLetterOrDigit() || a in ",.;:!?)]}") &&
            (b.isLetterOrDigit() || b in "+(@#([")
        val wideVisualGap = gap > avgH * 0.42f && !(isHanzi(a) && isHanzi(b) && gap < avgH * 0.75f)
        val scriptBoundaryGap = (a.code < 128) != (b.code < 128) && gap > avgH * 0.18f
        if (asciiNeedsSpace || wideVisualGap || scriptBoundaryGap) sb.append(' ')
        sb.append(cur.text)
    }
    return sb.toString().trim()
}

private fun boxOverlapRatio(aL: Int, aT: Int, aR: Int, aB: Int, bL: Int, bT: Int, bR: Int, bB: Int): Float {
    val iw = (min(aR, bR) - max(aL, bL)).coerceAtLeast(0)
    val ih = (min(aB, bB) - max(aT, bT)).coerceAtLeast(0)
    if (iw == 0 || ih == 0) return 0f
    val smaller = min((aR - aL).coerceAtLeast(1) * (aB - aT).coerceAtLeast(1),
        (bR - bL).coerceAtLeast(1) * (bB - bT).coerceAtLeast(1))
    return (iw * ih).toFloat() / smaller.toFloat()
}

private fun verticalOverlapRatio(aT: Int, aB: Int, bT: Int, bB: Int): Float {
    val ih = (min(aB, bB) - max(aT, bT)).coerceAtLeast(0)
    val minH = min((aB - aT).coerceAtLeast(1), (bB - bT).coerceAtLeast(1))
    return ih.toFloat() / minH.toFloat()
}

private fun horizontalOverlapRatio(aL: Int, aR: Int, bL: Int, bR: Int): Float {
    val iw = (min(aR, bR) - max(aL, bL)).coerceAtLeast(0)
    val minW = min((aR - aL).coerceAtLeast(1), (bR - bL).coerceAtLeast(1))
    return iw.toFloat() / minW.toFloat()
}

/**
 * Pure-Kotlin multi-script OCR fusion engine:
 * 1. Computes page-level script evidence so isolated hallucinated scripts cannot hijack clean lines.
 * 2. Clusters overlapping multi-script candidate lines.
 * 3. Performs element/token-level horizontal fusion on mixed-script lines (e.g. "林小明 Alice · alice@studio.com")
 *    so CJK recognizers keep CJK tokens while Latin keeps emails/URLs/phones/English words on the SAME line!
 * 4. Orders the fused lines cleanly into reading order.
 */
internal fun fuseMultiScriptLines(
    candidates: List<OcrLineCandidate>,
    pageWidth: Int
): List<TextBox> {
    if (candidates.isEmpty()) return emptyList()

    // 1. Page-level native script distribution (universal statistical prior across all scripts).
    val pageScriptChars = IntArray(5)
    for (c in candidates) {
        if (c.confidence < 0.58f) continue
        when (c.scriptIndex) {
            0 -> pageScriptChars[0] += c.text.count(::isLatinWordChar)
            1 -> pageScriptChars[1] += c.text.count(::isHanzi)
            2 -> pageScriptChars[2] += c.text.count { isHiragana(it) || (isKatakana(it) && it !in kanjiLikeKatakana) }
            3 -> pageScriptChars[3] += c.text.count(::isHangul)
            4 -> pageScriptChars[4] += c.text.count(::isIndicScript)
            5 -> {
                pageScriptChars[0] += c.text.count(::isLatinWordChar)
                pageScriptChars[1] += c.text.count(::isHanzi)
                pageScriptChars[2] += c.text.count { isHiragana(it) || (isKatakana(it) && it !in kanjiLikeKatakana) }
                pageScriptChars[3] += c.text.count(::isHangul)
                pageScriptChars[4] += c.text.count(::isIndicScript)
            }
        }
    }
    val dominantChars = pageScriptChars[0] + pageScriptChars[1] + pageScriptChars[2]
    val dominantNonRare = (pageScriptChars[0] + pageScriptChars[1]) >= 8
    val totalPageScriptChars = (pageScriptChars[0] + pageScriptChars[1] + pageScriptChars[2] + pageScriptChars[3] + pageScriptChars[4]).coerceAtLeast(1)
    // A script with <= 4 characters AND < 4% of page text on a well-populated page is statistically
    // absent and almost always originates from a graphic/logo/QR hallucination.
    val absentHangul = dominantChars >= 12 && pageScriptChars[3] <= 4 &&
        (pageScriptChars[3].toFloat() / totalPageScriptChars) < 0.04f
    val absentIndic = dominantChars >= 12 && pageScriptChars[4] <= 4 &&
        (pageScriptChars[4].toFloat() / totalPageScriptChars) < 0.04f

    fun isIsolatedMinorityNoise(c: OcrLineCandidate): Boolean {
        val text = c.text.trim()
        if (text.isEmpty()) return true
        val indic = text.count(::isIndicScript)
        val hangul = text.count(::isHangul)
        val main = text.count { isLatinWordChar(it) || isHanzi(it) || isHiragana(it) || isKatakana(it) }
        if (absentIndic && indic > 0 && indic <= 4 && main <= 2) return true
        if (absentHangul && hangul > 0 && hangul <= 3 && main <= 2) return true
        if (dominantChars >= 12 && c.scriptIndex in 3..4 && main == 0 && (indic + hangul) <= 2 && c.confidence < 0.90f) return true
        return false
    }

    val filteredCandidates = candidates.filterNot(::isIsolatedMinorityNoise)
    if (filteredCandidates.isEmpty()) return emptyList()

    fun pagePriorPenalty(scriptIndex: Int, text: String, confidence: Float): Float {
        // Only rare single-script ML Kit recognizers (2=Japanese, 3=Korean, 4=Devanagari) are penalized;
        // script 0 (Latin), 1 (Chinese), and 5 (PP-OCRv5 unified CJK+Latin) never suffer rare-script penalties.
        if (!dominantNonRare || scriptIndex !in 2..4) return 0f
        if (pageScriptChars[scriptIndex] >= 2) return 0f
        // Suppress lone low/medium-confidence hallucinations in a script absent elsewhere on the card.
        val nativeCount = when (scriptIndex) {
            2 -> text.count { isHiragana(it) || (isKatakana(it) && it !in kanjiLikeKatakana) }
            3 -> text.count(::isHangul)
            else -> text.count(::isIndicScript)
        }
        return if (nativeCount <= 2 && confidence < 0.88f) 0.22f else 0f
    }

    fun scoreLine(c: OcrLineCandidate): Float {
        val bonus = scriptNativeBonus(c.scriptIndex, c.text)
        val latinBoost = structuredLatinBonus(c.scriptIndex, c.text, c.confidence)
        val lenBonus = min(30, c.text.length) * 0.007f
        return c.confidence + bonus + latinBoost + lenBonus -
            noisePenalty(c.text) - pagePriorPenalty(c.scriptIndex, c.text, c.confidence)
    }

    fun scoreToken(t: OcrToken): Float {
        val bonus = scriptNativeBonus(t.scriptIndex, t.text)
        val latinBoost = structuredLatinBonus(t.scriptIndex, t.text, t.confidence)
        val lenBonus = min(20, t.text.length) * 0.005f
        return t.confidence + bonus + latinBoost + lenBonus -
            noisePenalty(t.text) - pagePriorPenalty(t.scriptIndex, t.text, t.confidence)
    }

    // 2. Group overlapping line candidates across scripts into visual-line clusters.
    val sorted = filteredCandidates.sortedByDescending(::scoreLine)
    val clusters = mutableListOf<MutableList<OcrLineCandidate>>()
    for (cand in sorted) {
        val cluster = clusters.firstOrNull { group ->
            group.any { existing ->
                val areaOv = boxOverlapRatio(
                    cand.left, cand.top, cand.right, cand.bottom,
                    existing.left, existing.top, existing.right, existing.bottom
                )
                val vOv = verticalOverlapRatio(cand.top, cand.bottom, existing.top, existing.bottom)
                val hOv = horizontalOverlapRatio(cand.left, cand.right, existing.left, existing.right)
                areaOv >= 0.48f || (vOv >= 0.58f && hOv >= 0.35f)
            }
        }
        if (cluster != null) cluster += cand else clusters += mutableListOf(cand)
    }

    // 3. Resolve each cluster: use element-level fusion when complementary scripts share the same line.
    val fused = mutableListOf<Pair<Float, TextBox>>()
    for (cluster in clusters) {
        val bestWhole = cluster.maxBy(::scoreLine)
        val bestWholeScore = scoreLine(bestWhole)
        val distinctScripts = cluster.map { it.scriptIndex }.distinct()
        val allTokens = cluster.flatMap { it.elements }.filter { it.text.isNotBlank() }

        val chosenBox: TextBox = if (distinctScripts.size >= 2 && allTokens.size >= 2) {
            val picked = mutableListOf<OcrToken>()
            for (tok in allTokens.sortedByDescending(::scoreToken)) {
                val overlapsPicked = picked.any { p ->
                    verticalOverlapRatio(tok.top, tok.bottom, p.top, p.bottom) >= 0.35f &&
                        horizontalOverlapRatio(tok.left, tok.right, p.left, p.right) >= 0.42f
                }
                if (!overlapsPicked) picked += tok
            }
            val orderedTokens = picked.sortedBy { it.left }
            val usedScripts = orderedTokens.map { it.scriptIndex }.distinct()
            val hasComplementaryMix = usedScripts.size >= 2 && orderedTokens.size >= 2
            if (hasComplementaryMix) {
                val joined = joinFusedTokens(orderedTokens)
                val avgTokScore = orderedTokens.map(::scoreToken).average().toFloat()
                // Do not let lower-scoring ML Kit token fragments downgrade a stronger PP-OCRv5 whole line.
                val minFusionScore = if (bestWhole.scriptIndex !in usedScripts) bestWholeScore + 0.04f else bestWholeScore - 0.12f
                if (joined.isNotBlank() && avgTokScore >= minFusionScore) {
                    TextBox(
                        text = joined,
                        left = orderedTokens.minOf { it.left },
                        top = orderedTokens.minOf { it.top },
                        right = orderedTokens.maxOf { it.right },
                        bottom = orderedTokens.maxOf { it.bottom }
                    )
                } else {
                    TextBox(bestWhole.text, bestWhole.left, bestWhole.top, bestWhole.right, bestWhole.bottom)
                }
            } else {
                TextBox(bestWhole.text, bestWhole.left, bestWhole.top, bestWhole.right, bestWhole.bottom)
            }
        } else {
            TextBox(bestWhole.text, bestWhole.left, bestWhole.top, bestWhole.right, bestWhole.bottom)
        }
        fused += bestWholeScore to chosenBox
    }

    // Final non-overlap guard in case element-merged bounds now overlap a neighbor.
    val selected = mutableListOf<TextBox>()
    for ((_, box) in fused.sortedByDescending { it.first }) {
        val dup = selected.any { ex ->
            boxOverlapRatio(box.left, box.top, box.right, box.bottom, ex.left, ex.top, ex.right, ex.bottom) > 0.52f
        }
        if (!dup) selected += box
    }
    return orderTextBoxes(selected, pageWidth)
}

// Preserve reading order for tilted lines, two-column cards (both 50/50 postcards and 30/70
// business/artist cards), full-width header/footer banners, and vertical divider artifacts.
internal fun orderTextBoxes(boxes: List<TextBox>, pageWidth: Int): List<TextBox> {
    if (boxes.size <= 1) return boxes

    fun isDividerArtifact(box: TextBox): Boolean {
        if (pageWidth <= 0) return false
        val t = box.text.trim()
        if (t.length > 2 || !t.all { it in dividerArtifactChars }) return false
        val relX = box.centerX / pageWidth.toFloat()
        val relW = box.width.toFloat() / pageWidth.toFloat()
        return relX in 0.24f..0.76f && relW < 0.035f
    }

    fun orderColumn(items: List<TextBox>): List<TextBox> {
        val rows = mutableListOf<MutableList<TextBox>>()
        for (box in items.sortedBy { it.centerY }) {
            val row = rows.lastOrNull()
            if (row != null) {
                val avgY = row.map { it.centerY }.average().toFloat()
                val avgH = row.map { it.height }.average().toFloat()
                if (abs(box.centerY - avgY) <= min(box.height.toFloat(), avgH) * 0.52f) {
                    row += box
                    continue
                }
            }
            rows += mutableListOf(box)
        }
        return rows.flatMap { row -> row.sortedBy { it.left } }
    }

    fun findColumnSplit(items: List<TextBox>): Pair<List<TextBox>, List<TextBox>>? {
        if (items.size < 4 || pageWidth <= 0) return null
        // Ignore thin vertical divider artifacts in the center gutter when looking for column whitespace.
        val clean = items.filterNot(::isDividerArtifact)
        if (clean.size < 4) return null
        val minSplit = (pageWidth * 0.24f).toInt()
        val maxSplit = (pageWidth * 0.76f).toInt()
        val sortedByLeft = clean.sortedBy { it.left }
        var maxRight = Int.MIN_VALUE
        var bestGutter = -1
        var bestGap = 0
        for (i in 0 until sortedByLeft.lastIndex) {
            maxRight = maxOf(maxRight, sortedByLeft[i].right)
            val nextLeft = sortedByLeft[i + 1].left
            val gap = nextLeft - maxRight
            if (gap > bestGap) {
                val mid = (maxRight + nextLeft) / 2
                if (mid in minSplit..maxSplit) {
                    val leftCount = i + 1
                    val rightCount = sortedByLeft.size - leftCount
                    if (leftCount >= 2 && rightCount >= 2) {
                        bestGap = gap
                        bestGutter = mid
                    }
                }
            }
        }
        if (bestGutter <= 0 || bestGap < pageWidth * 0.04f) return null
        val leftCol = clean.filter { it.right <= bestGutter }
        val rightCol = clean.filter { it.left >= bestGutter }
        return if (leftCol.size + rightCol.size == clean.size) leftCol to rightCol else null
    }

    findColumnSplit(boxes)?.let { (leftCol, rightCol) ->
        return orderColumn(leftCol) + orderColumn(rightCol)
    }

    if (boxes.size >= 5 && pageWidth > 0) {
        val (wide, narrow) = boxes.partition { (it.right - it.left) > pageWidth * 0.54f }
        if (wide.isNotEmpty() && narrow.size >= 4) {
            findColumnSplit(narrow)?.let { (leftCol, rightCol) ->
                val colTop = narrow.minOf { it.top }
                val colBottom = narrow.maxOf { it.bottom }
                val headers = wide.filter { it.centerY < colTop }
                val footers = wide.filter { it.centerY > colBottom }
                if (headers.size + footers.size == wide.size) {
                    return orderColumn(headers) + orderColumn(leftCol) + orderColumn(rightCol) + orderColumn(footers)
                }
            }
        }
    }
    return orderColumn(boxes)
}

internal fun scoreOrientationProbe(lines: List<Pair<String, Float>>, angles: List<Float>): Float {
    if (lines.isEmpty()) return 0f
    var score = 0f
    for (i in lines.indices) {
        val (raw, conf) = lines[i]
        val text = raw.replace(invisibleChars, "").trim()
        if (text.isEmpty()) continue
        val readable = text.count { it.isLetterOrDigit() }
        if (readable == 0) continue
        val angle = abs(angles.getOrElse(i) { 0f })
        val angleFactor = when {
            angle <= 20f -> 1.0f
            angle <= 45f -> 0.72f
            else -> 0.35f
        }
        score += min(24, readable) * conf.coerceIn(0.1f, 1f) * angleFactor
    }
    return score
}

private inline fun <T : Mat, R> T.useOcrMat(block: (T) -> R): R = try {
    block(this)
} finally {
    release()
}

class OfflineReader {
    private val lock = Mutex()
    private val previewWaiting = AtomicInteger(0)
    private val latin by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val chinese by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    private val japanese by lazy { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    private val korean by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private val devanagari by lazy { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) }

    private suspend fun yieldForPreview() {
        var waits = 0
        while (previewWaiting.get() > 0 && waits < 8) {
            delay(20)
            waits++
        }
    }

    // Orientation-aware preview OCR using one bundled recognizer, prioritized ahead of background jobs.
    // Upright cards exit after 1 call; `fast = true` skips blind 4-way rotation on textless fronts.
    suspend fun preview(bitmap: Bitmap, fast: Boolean = false): String {
        previewWaiting.incrementAndGet()
        try {
            suspend fun runAt(deg: Int): Pair<String, Triple<Float, Int, Float>> {
                val res = try {
                    lock.withLock { chinese.process(InputImage.fromBitmap(bitmap, deg)).await() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return "" to Triple(0f, 0, 0f)
                }
                val lines = res.textBlocks.flatMap { it.lines }
                val pairs = lines.map { it.text to it.confidence }
                val angles = lines.map { it.angle }
                val readable = lines.sumOf { l -> l.text.count(Char::isLetterOrDigit) }
                val score = scoreOrientationProbe(pairs, angles)
                val medianAngle = if (angles.isNotEmpty()) angles.map(::abs).sorted()[angles.size / 2] else 0f
                return res.text to Triple(score, readable, medianAngle)
            }

            val (text0, meta0) = runAt(0)
            val (score0, chars0, angle0) = meta0
            val avgConf0 = if (chars0 > 0) score0 / chars0 else 0f
            if (chars0 >= 4 && avgConf0 >= 0.72f && angle0 <= 24f) return text0
            if (fast && chars0 == 0) return text0

            var bestText = text0
            var bestScore = score0
            val rotations = if (fast) intArrayOf(180) else intArrayOf(180, 90, 270)
            for (deg in rotations) {
                val (txt, meta) = runAt(deg)
                val (sc, ch, _) = meta
                val clearWin = (chars0 < 3 && ch >= 4 && sc > bestScore * 1.10f) ||
                    (sc > bestScore * 1.22f && ch >= max(3, chars0))
                if (clearWin) {
                    bestText = txt
                    bestScore = sc
                    if (ch >= 10 && sc / ch >= 0.78f) break
                }
            }
            return bestText
        } finally {
            previewWaiting.decrementAndGet()
        }
    }

    private data class PreparedOcrImage(
        val bitmap: Bitmap,
        val ownsBitmap: Boolean,
        val isDarkBackground: Boolean
    )

    // Create an in-memory OCR-optimized copy (never modifying the saved card image):
    // - Scales giant 4K crops down to <=2048px (2-3x faster & better line segmentation) and upscales tiny crops.
    // - Applies gentle Lab illumination normalization & CLAHE only when low contrast / shadows are detected.
    private fun prepareOcrBitmap(source: Bitmap): PreparedOcrImage {
        val longest = max(source.width, source.height)
        val targetBmp: Bitmap
        val scaledOwned: Boolean
        if (longest > 2048) {
            val r = 2048f / longest
            targetBmp = Bitmap.createScaledBitmap(
                source,
                (source.width * r).roundToInt().coerceAtLeast(1),
                (source.height * r).roundToInt().coerceAtLeast(1),
                true
            )
            scaledOwned = targetBmp !== source
        } else if (longest in 32..639) {
            val r = 960f / longest
            targetBmp = Bitmap.createScaledBitmap(
                source,
                (source.width * r).roundToInt().coerceAtLeast(1),
                (source.height * r).roundToInt().coerceAtLeast(1),
                true
            )
            scaledOwned = targetBmp !== source
        } else {
            targetBmp = source
            scaledOwned = false
        }

        if (!Vision.loaded || targetBmp.width < 32 || targetBmp.height < 32) {
            return PreparedOcrImage(targetBmp, scaledOwned, isDarkBackground = false)
        }

        return runCatching {
            Mat().useOcrMat { rgba ->
                Utils.bitmapToMat(targetBmp, rgba)
                Mat().useOcrMat { rgb ->
                    Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
                    Mat().useOcrMat { lab ->
                        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
                        val channels = ArrayList<Mat>(3)
                        Core.split(lab, channels)
                        try {
                            val lMat = channels[0]
                            val (pLow, pHigh, meanL) = Mat().useOcrMat { sample ->
                                val s = min(1.0, 240.0 / max(lMat.cols(), lMat.rows()))
                                if (s < 1.0) Imgproc.resize(lMat, sample, Size(), s, s, Imgproc.INTER_AREA)
                                else lMat.copyTo(sample)
                                val bytes = ByteArray(sample.rows() * sample.cols())
                                sample.get(0, 0, bytes)
                                computeLuminanceStats(bytes)
                            }
                            val isDark = meanL < 92.0
                            val needsContrastHelp = (pHigh - pLow) < 165 || meanL < 120.0 || pLow > 28
                            if (!needsContrastHelp) {
                                return@runCatching PreparedOcrImage(targetBmp, scaledOwned, isDark)
                            }
                            // Mild shadow flattening on light/mid cards + gentle CLAHE for crisp text strokes.
                            if (!isDark) {
                                Mat().useOcrMat { bg ->
                                    val down = min(1.0, 200.0 / max(lMat.cols(), lMat.rows()))
                                    Mat().useOcrMat { tiny ->
                                        Imgproc.resize(lMat, tiny, Size(), down, down, Imgproc.INTER_AREA)
                                        val kClose = (min(tiny.cols(), tiny.rows()) / 9).coerceIn(11, 27) or 1
                                        Imgproc.getStructuringElement(
                                            Imgproc.MORPH_ELLIPSE,
                                            Size(kClose.toDouble(), kClose.toDouble())
                                        ).useOcrMat { kernel ->
                                            Imgproc.morphologyEx(tiny, tiny, Imgproc.MORPH_CLOSE, kernel)
                                        }
                                        val kBlur = (kClose * 1.4).roundToInt().coerceIn(15, 41) or 1
                                        Imgproc.GaussianBlur(tiny, tiny, Size(kBlur.toDouble(), kBlur.toDouble()), 0.0)
                                        Core.max(tiny, Scalar(52.0), tiny)
                                        Imgproc.resize(tiny, bg, lMat.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
                                    }
                                    Mat().useOcrMat { flat ->
                                        Core.divide(lMat, bg, flat, 240.0)
                                        Core.addWeighted(lMat, 0.65, flat, 0.35, 0.0, lMat)
                                    }
                                }
                            }
                            val clahe = Imgproc.createCLAHE(1.6, Size(8.0, 8.0))
                            clahe.apply(lMat, lMat)
                            Mat().useOcrMat { blur ->
                                Imgproc.GaussianBlur(lMat, blur, Size(0.0, 0.0), 1.0)
                                Core.addWeighted(lMat, 1.18, blur, -0.18, 0.0, lMat)
                            }
                            Core.merge(channels, lab)
                            Imgproc.cvtColor(lab, rgb, Imgproc.COLOR_Lab2RGB)
                            Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
                            val out = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
                            Utils.matToBitmap(rgba, out)
                            if (scaledOwned && targetBmp !== source) targetBmp.recycle()
                            PreparedOcrImage(out, ownsBitmap = true, isDarkBackground = isDark)
                        } finally {
                            channels.forEach(Mat::release)
                        }
                    }
                }
            }
        }.getOrElse {
            PreparedOcrImage(targetBmp, scaledOwned, isDarkBackground = false)
        }
    }

    private fun invertLuminance(source: Bitmap): Bitmap? {
        if (!Vision.loaded) return null
        return runCatching {
            Mat().useOcrMat { rgba ->
                Utils.bitmapToMat(source, rgba)
                Mat().useOcrMat { gray ->
                    Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                    Core.bitwise_not(gray, gray)
                    val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
                    clahe.apply(gray, gray)
                    Imgproc.cvtColor(gray, rgba, Imgproc.COLOR_GRAY2RGBA)
                }
                Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also {
                    Utils.matToBitmap(rgba, it)
                }
            }
        }.getOrNull()
    }

    // Offline QR code extraction via OpenCV 4.12's bundled ArUco + standard QR detectors.
    private fun decodeQrCodes(source: Bitmap): List<String> {
        if (!Vision.loaded || source.width < 64 || source.height < 64) return emptyList()
        return runCatching {
            Mat().useOcrMat { rgba ->
                Utils.bitmapToMat(source, rgba)
                Mat().useOcrMat { gray ->
                    Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                    val scale = min(1.0, 1600.0 / max(gray.cols(), gray.rows()))
                    Mat().useOcrMat { work ->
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
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun extractCandidates(result: Text, scriptIndex: Int): List<OcrLineCandidate> = buildList {
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val text = line.text.replace(invisibleChars, "").trim()
                if (text.isEmpty()) continue
                val tokens = line.elements.mapNotNull { el ->
                    val eb = el.boundingBox ?: return@mapNotNull null
                    val et = el.text.replace(invisibleChars, "").trim()
                    if (et.isEmpty()) return@mapNotNull null
                    OcrToken(et, eb.left, eb.top, eb.right, eb.bottom, el.confidence, scriptIndex)
                }
                add(
                    OcrLineCandidate(
                        text = text,
                        left = box.left,
                        top = box.top,
                        right = box.right,
                        bottom = box.bottom,
                        confidence = line.confidence,
                        scriptIndex = scriptIndex,
                        elements = tokens
                    )
                )
            }
        }
    }

    // Fast automatic 0/90/180/270 orientation detector using ML Kit's line angles & confidence.
    // Upright cards exit immediately after 1 probe with zero extra latency.
    private suspend fun detectBestRotation(bitmap: Bitmap): Int {
        val longest = max(bitmap.width, bitmap.height)
        val probe = if (longest > 960) {
            val r = 960f / longest
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * r).roundToInt().coerceAtLeast(1),
                (bitmap.height * r).roundToInt().coerceAtLeast(1),
                true
            )
        } else bitmap
        try {
            suspend fun probeAt(deg: Int): Triple<Float, Int, List<Float>> {
                val res = try {
                    lock.withLock { chinese.process(InputImage.fromBitmap(probe, deg)).await() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return Triple(0f, 0, emptyList())
                }
                val lines = res.textBlocks.flatMap { it.lines }
                val pairs = lines.map { it.text to it.confidence }
                val angles = lines.map { it.angle }
                val readableChars = lines.sumOf { l -> l.text.count(Char::isLetterOrDigit) }
                return Triple(scoreOrientationProbe(pairs, angles), readableChars, angles)
            }

            val (score0, chars0, angles0) = probeAt(0)
            val meanAngle0 = if (angles0.isNotEmpty()) {
                angles0.map(::abs).sorted()[angles0.size / 2]
            } else 0f
            val avgConfPerChar0 = if (chars0 > 0) score0 / chars0 else 0f
            // Fast path: upright text with confident horizontal lines.
            if (chars0 >= 4 && avgConfPerChar0 >= 0.76f && meanAngle0 <= 22f) return 0

            var bestDeg = 0
            var bestScore = score0
            var bestChars = chars0
            for (deg in intArrayOf(180, 90, 270)) {
                val (sc, ch, _) = probeAt(deg)
                val clearWin = (chars0 < 3 && ch >= 4 && sc > bestScore * 1.10f) ||
                    (sc > bestScore * 1.22f && ch >= max(3, chars0))
                if (clearWin) {
                    bestDeg = deg
                    bestScore = sc
                    bestChars = ch
                }
            }
            return if (bestChars >= 3) bestDeg else 0
        } finally {
            if (probe !== bitmap && !probe.isRecycled) probe.recycle()
        }
    }

    private fun rotateBitmap(source: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return source
        val m = android.graphics.Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
    }

    suspend fun read(bitmap: Bitmap, isBack: Boolean = false): Transcript {
        val barcodes = OfflineBarcodeScanner.scan(bitmap, isBack = isBack)
        val qrPayloads = barcodes
            .filter { is2DBarcodeFormat(it.format) }
            .map { it.value }
            .distinct()
        val prepared = prepareOcrBitmap(bitmap)
        try {
            val ocrBmp = prepared.bitmap
            val rotation = detectBestRotation(ocrBmp)
            val candidates = mutableListOf<OcrLineCandidate>()

            // 1. Primary offline engine: PP-OCRv5 Mobile on ONNX Runtime (strong Chinese/Traditional/
            // Japanese/mixed/vertical/handwritten recognition).
            val uprightForPp = rotateBitmap(ocrBmp, rotation)
            val ppLines = try {
                PpOcrEngine.recognize(uprightForPp, scriptIndex = 5)
            } finally {
                if (uprightForPp !== ocrBmp && !uprightForPp.isRecycled) uprightForPp.recycle()
            }
            candidates += ppLines

            // 2. Complementary ML Kit multi-script recognizers (covers Korean, Devanagari, accented
            // Latin, and serves as automatic fallback when PP-OCRv5 is unavailable).
            val input = InputImage.fromBitmap(ocrBmp, rotation)
            val readers = listOf(latin, chinese, japanese, korean, devanagari)
            var completed = if (ppLines.isNotEmpty()) 1 else 0
            for ((index, reader) in readers.withIndex()) {
                yieldForPreview()
                val result = try {
                    lock.withLock { reader.process(input).await() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                }
                completed++
                candidates += extractCandidates(result, index)
            }
            check(completed != 0)

            // Dark-background / light-text rescue pass (white or gold ink on black/navy cards).
            val confidentChars = candidates
                .filter { it.confidence >= 0.62f }
                .sumOf { it.text.count(Char::isLetterOrDigit) }
            if (prepared.isDarkBackground && confidentChars < 12) {
                invertLuminance(ocrBmp)?.let { inverted ->
                    try {
                        val invUpright = rotateBitmap(inverted, rotation)
                        try {
                            candidates += PpOcrEngine.recognize(invUpright, scriptIndex = 5)
                        } finally {
                            if (invUpright !== inverted && !invUpright.isRecycled) invUpright.recycle()
                        }
                        val invInput = InputImage.fromBitmap(inverted, rotation)
                        for ((index, reader) in listOf(latin, chinese).withIndex()) {
                            val invRes = try {
                                lock.withLock { reader.process(invInput).await() }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                continue
                            }
                            candidates += extractCandidates(invRes, index)
                        }
                    } finally {
                        inverted.recycle()
                    }
                }
            }

            val orientedWidth = if (rotation % 180 == 0) ocrBmp.width else ocrBmp.height
            val ordered = fuseMultiScriptLines(candidates, orientedWidth)
            val json = JSONArray()
            for (line in ordered) {
                json.put(
                    JSONArray()
                        .put(line.text)
                        .put(line.left)
                        .put(line.top)
                        .put(line.right)
                        .put(line.bottom)
                )
            }
            return Transcript(ordered.joinToString("\n") { it.text }, json.toString(), qrPayloads, barcodes)
        } finally {
            if (prepared.ownsBitmap && !prepared.bitmap.isRecycled) {
                prepared.bitmap.recycle()
            }
        }
    }
}
