package app.postsnap

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import kotlin.math.min

data class Transcript(val text: String, val json: String)

internal data class TextBox(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height get() = (bottom - top).coerceAtLeast(1)
    val centerY get() = (top + bottom) / 2f
}

// Preserve reading order for both slightly tilted lines and two-column postcard backs.
internal fun orderTextBoxes(boxes: List<TextBox>, pageWidth: Int): List<TextBox> {
    if (boxes.size <= 1) return boxes
    fun orderColumn(items: List<TextBox>): List<TextBox> {
        val rows = mutableListOf<MutableList<TextBox>>()
        for (box in items.sortedBy { it.centerY }) {
            val row = rows.lastOrNull()
            if (row != null) {
                val avgY = row.map { it.centerY }.average().toFloat()
                val avgH = row.map { it.height }.average().toFloat()
                if (kotlin.math.abs(box.centerY - avgY) <= min(box.height.toFloat(), avgH) * 0.5f) {
                    row += box
                    continue
                }
            }
            rows += mutableListOf(box)
        }
        return rows.flatMap { row -> row.sortedBy { it.left } }
    }
    if (boxes.size >= 4 && pageWidth > 0) {
        val minSplit = (pageWidth * 0.35f).toInt()
        val maxSplit = (pageWidth * 0.65f).toInt()
        val sortedByLeft = boxes.sortedBy { it.left }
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
        if (bestGutter > 0 && bestGap >= pageWidth * 0.04f) {
            val leftCol = boxes.filter { it.right <= bestGutter }
            val rightCol = boxes.filter { it.left >= bestGutter }
            if (leftCol.size + rightCol.size == boxes.size) {
                return orderColumn(leftCol) + orderColumn(rightCol)
            }
        }
    }
    return orderColumn(boxes)
}

class OfflineReader {
    private val lock = Mutex()
    private val latin by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val chinese by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    private val japanese by lazy { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    private val korean by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private val devanagari by lazy { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) }
    private data class Line(val text: String, val bounds: Rect, val score: Float) {
        fun overlaps(other: Line): Boolean {
            val shared = Rect(bounds)
            if (!shared.intersect(other.bounds)) return false
            val smaller = min(bounds.width()*bounds.height(), other.bounds.width()*other.bounds.height())
            return shared.width()*shared.height() > smaller * .52f
        }
    }

    // Preview uses one bundled recognizer and yields to pending full-resolution jobs.
    suspend fun preview(bitmap: Bitmap): String = lock.withLock {
        chinese.process(InputImage.fromBitmap(bitmap, 0)).await().text
    }

    suspend fun read(bitmap: Bitmap): Transcript {
        val input = InputImage.fromBitmap(bitmap, 0)
        val candidates = mutableListOf<Line>()
        val readers = listOf(latin, chinese, japanese, korean, devanagari)
        var completed = 0
        for ((index, reader) in readers.withIndex()) {
            val result = try {
                lock.withLock { reader.process(input).await() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { continue }
            completed++
            result.textBlocks.flatMap { it.lines }.forEach { line ->
                val box = line.boundingBox ?: return@forEach
                val text = line.text.trim()
                if (text.isEmpty()) return@forEach
                val native = when (index) {
                    0 -> text.any { it.isLetterOrDigit() }
                    1 -> text.any { it in '\u3400'..'\u9fff' }
                    2 -> text.any { it in '\u3040'..'\u30ff' }
                    3 -> text.any { it in '\uac00'..'\ud7af' }
                    else -> text.any { it in '\u0900'..'\u097f' }
                }
                val bonus = if (!native) 0f else when (index) {
                    0 -> .13f
                    1 -> .29f
                    else -> .39f
                }
                val quality = line.confidence + bonus + min(30, text.length) * .008f
                candidates += Line(text, box, quality)
            }
        }
        check(completed != 0)
        val selected = mutableListOf<Line>()
        candidates.sortedByDescending { it.score }.forEach { item ->
            if (selected.none(item::overlaps)) selected.add(item)
        }
        val ordered = orderTextBoxes(
            selected.map { TextBox(it.text, it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom) },
            bitmap.width
        )
        val json = JSONArray()
        for (line in ordered) json.put(JSONArray().put(line.text).put(line.left)
            .put(line.top).put(line.right).put(line.bottom))
        return Transcript(ordered.joinToString("\n") { it.text }, json.toString())
    }
}
