package app.postsnap

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ExportProgress(val done: Int, val total: Int, val label: String)
data class ZipExportResult(val cardCount: Int, val photoCount: Int)
data class ZipImportResult(val restored: Int, val skipped: Int, val failed: Int)

private val invalidFileChars = Regex("""[\\/:*?"<>|\p{Cntrl}]+""")
private val multiUnderscore = Regex("""[_\s]+""")

internal fun safeExportStem(label: String, created: Long, index: Int): String {
    val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(if (created > 0L) created else System.currentTimeMillis()))
    val cleaned = label.trim()
        .replace(invalidFileChars, "_")
        .replace(multiUnderscore, "_")
        .trim('_', '.')
        .take(36)
        .trim('_', '.')
    return if (cleaned.isNotEmpty()) "PostSnap_${date}_$cleaned" else "PostSnap_${date}_card$index"
}

internal fun allocateExportFileName(
    stem: String,
    suffix: String,
    ext: String,
    usedLower: MutableSet<String>
): String {
    var candidate = "$stem$suffix.$ext"
    var attempt = 2
    while (!usedLower.add(candidate.lowercase(Locale.ROOT))) {
        candidate = "${stem}${suffix}_$attempt.$ext"
        attempt++
    }
    return candidate
}

private fun keyExportLabel(card: Card): String =
    card.title.trim()
        .ifBlank { card.name.trim() }
        .ifBlank { card.company.trim() }

internal fun defaultZipFileName(cards: List<Card>): String {
    val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    return if (cards.size == 1) {
        val cleaned = keyExportLabel(cards.single())
            .replace(invalidFileChars, "_")
            .replace(multiUnderscore, "_")
            .trim('_', '.')
            .take(28)
            .trim('_', '.')
        if (cleaned.isNotEmpty()) "PostSnap_${cleaned}_$date.zip" else "PostSnap_$date.zip"
    } else {
        "PostSnap_backup_$date.zip"
    }
}

internal fun csvEscape(value: String): String {
    val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    return if (!needsQuotes) value else "\"${value.replace("\"", "\"\"")}\""
}

private fun jsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) append(String.format(Locale.US, "\\u%04x", ch.code)) else append(ch)
        }
    }
    append('"')
}

internal fun buildBackupCsv(cards: List<Card>, imagePaths: Map<String, String>): String {
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    val sb = StringBuilder()
    sb.append('\uFEFF') // UTF-8 BOM so Excel/Numbers detects CJK cleanly
    sb.append("Title,Name,Job Title,Department,Company,Phone,Email,Social,Address,Tags,Notes,Created,Front Image,Back Image\r\n")
    for (card in cards) {
        val phones = card.methods.filter { it.type == ContactType.PHONE }.joinToString("; ") { it.value }
        val emails = card.methods.filter { it.type == ContactType.EMAIL }.joinToString("; ") { it.value }
        val social = card.methods.filter {
            it.type != ContactType.PHONE && it.type != ContactType.EMAIL && it.type != ContactType.ADDRESS
        }.joinToString("; ") { "${it.platform}: ${it.value}" }
        val addresses = card.methods.filter { it.type == ContactType.ADDRESS }.joinToString("; ") { it.value }
        val backPath = card.back?.let { imagePaths[it.file] }.orEmpty()
        val row = listOf(
            card.title,
            card.name,
            card.role,
            card.department,
            card.company,
            phones,
            emails,
            social,
            addresses,
            card.tags.joinToString("; "),
            card.notes,
            if (card.created > 0L) fmt.format(Date(card.created)) else "",
            imagePaths[card.front.file].orEmpty(),
            backPath
        )
        sb.append(row.joinToString(",", transform = ::csvEscape))
        sb.append("\r\n")
    }
    return sb.toString()
}

internal fun buildBackupJson(
    cards: List<Card>,
    imagePaths: Map<String, String>,
    exportedAt: Long = System.currentTimeMillis()
): String = buildString {
    fun appendSide(side: Side, relPath: String, indent: String) {
        append("{\n")
        append("$indent  \"file\": ${jsonString(relPath)},\n")
        append("$indent  \"aspect\": ${String.format(Locale.US, "%.6f", side.aspect)}\n")
        append("$indent}")
    }
    append("{\n")
    append("  \"version\": 1,\n")
    append("  \"app\": \"PostSnap\",\n")
    append("  \"exportedAt\": $exportedAt,\n")
    append("  \"cards\": [\n")
    cards.forEachIndexed { idx, card ->
        val frontPath = imagePaths[card.front.file].orEmpty()
        val backSide = card.back?.takeIf { imagePaths.containsKey(it.file) }
        append("    {\n")
        append("      \"created\": ${card.created},\n")
        append("      \"cardType\": ${jsonString(card.cardType.key)},\n")
        append("      \"title\": ${jsonString(card.title)},\n")
        append("      \"name\": ${jsonString(card.name)},\n")
        append("      \"role\": ${jsonString(card.role)},\n")
        append("      \"department\": ${jsonString(card.department)},\n")
        append("      \"company\": ${jsonString(card.company)},\n")
        append("      \"notes\": ${jsonString(card.notes)},\n")
        append("      \"tags\": [${card.tags.joinToString(", ", transform = ::jsonString)}],\n")
        append("      \"methods\": [")
        card.methods.forEachIndexed { mIdx, method ->
            if (mIdx > 0) append(", ")
            append("{\"type\": ${jsonString(method.type.name)}, \"value\": ${jsonString(method.value)}, \"label\": ${jsonString(method.label)}}")
        }
        append("],\n")
        append("      \"fields\": [")
        card.fields.forEachIndexed { fIdx, field ->
            if (fIdx > 0) append(", ")
            append("{\"key\": ${jsonString(field.key)}, \"value\": ${jsonString(field.value)}, \"label\": ${jsonString(field.label)}}")
        }
        append("],\n")
        append("      \"barcodes\": [")
        card.barcodes.forEachIndexed { bIdx, barcode ->
            if (bIdx > 0) append(", ")
            append("{\"format\": ${jsonString(barcode.normalizedFormat)}, \"value\": ${jsonString(barcode.value)}, \"back\": ${barcode.back}}")
        }
        append("],\n")
        append("      \"front\": ")
        appendSide(card.front, frontPath, "      ")
        append(",\n")
        append("      \"back\": ")
        if (backSide != null) appendSide(backSide, imagePaths[backSide.file].orEmpty(), "      ")
        else append("null")
        append("\n    }")
        if (idx < cards.lastIndex) append(",")
        append("\n")
    }
    append("  ]\n")
    append("}\n")
}

private data class ExportPhotoItem(val card: Card, val side: Side, val isBack: Boolean, val fileName: String)

private fun buildPhotoPlan(cards: List<Card>, includeBacks: Boolean): List<ExportPhotoItem> {
    val used = mutableSetOf<String>()
    return buildList {
        cards.forEachIndexed { index, card ->
            val stem = safeExportStem(keyExportLabel(card), card.created, index + 1)
            val frontSuffix = if (includeBacks && card.back != null) "_front" else ""
            add(ExportPhotoItem(card, card.front, false, allocateExportFileName(stem, frontSuffix, "jpg", used)))
            if (includeBacks && card.back != null) {
                add(ExportPhotoItem(card, card.back, true, allocateExportFileName(stem, "_back", "jpg", used)))
            }
        }
    }
}

suspend fun exportToGallery(
    context: Context,
    shelf: Shelf,
    cards: List<Card>,
    includeBacks: Boolean = true,
    onProgress: (ExportProgress) -> Unit = {}
): Int = withContext(Dispatchers.IO) {
    check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        "Gallery save requires Android 10 or newer"
    }
    val items = buildPhotoPlan(cards, includeBacks)
    val resolver = context.contentResolver
    var saved = 0
    items.forEachIndexed { index, item ->
        onProgress(ExportProgress(index, items.size, "Saving photo ${index + 1} of ${items.size}…"))
        val src = shelf.file(item.side)
        if (!src.isFile) return@forEachIndexed
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, item.fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PostSnap")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Couldn't create gallery image")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("Couldn't open gallery output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            saved++
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
    onProgress(ExportProgress(items.size, items.size, "Done"))
    saved
}

suspend fun prepareShareUris(
    context: Context,
    shelf: Shelf,
    cards: List<Card>,
    includeBacks: Boolean = true,
    onProgress: (ExportProgress) -> Unit = {}
): ArrayList<Uri> = withContext(Dispatchers.IO) {
    val exportDir = File(context.cacheDir, "exports").apply {
        deleteRecursively()
        mkdirs()
    }
    val items = buildPhotoPlan(cards, includeBacks)
    val authority = "${context.packageName}.fileprovider"
    val uris = ArrayList<Uri>(items.size)
    items.forEachIndexed { index, item ->
        onProgress(ExportProgress(index, items.size, "Preparing photo ${index + 1} of ${items.size}…"))
        val src = shelf.file(item.side)
        if (!src.isFile) return@forEachIndexed
        val dst = File(exportDir, item.fileName)
        src.copyTo(dst, overwrite = true)
        uris += FileProvider.getUriForFile(context, authority, dst)
    }
    onProgress(ExportProgress(items.size, items.size, "Ready"))
    uris
}

fun launchShareImages(
    context: Context,
    uris: ArrayList<Uri>,
    chooserTitle: String = "Share postcards",
    text: String? = null,
    subject: String? = null
): Boolean {
    if (uris.isEmpty()) return false
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uris.first())
            if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
            if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            clipData = ClipData.newRawUri("Postcard", uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/jpeg"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
            if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            val clip = ClipData.newRawUri("Postcards", uris.first())
            for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    val chooser = Intent.createChooser(intent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return runCatching { context.startActivity(chooser); true }.getOrDefault(false)
}

internal fun hasStructuredShareText(card: Card): Boolean =
    card.title.isNotBlank() ||
        card.name.isNotBlank() ||
        card.role.isNotBlank() ||
        card.department.isNotBlank() ||
        card.company.isNotBlank() ||
        card.fields.isNotEmpty() ||
        card.barcodes.isNotEmpty() ||
        card.methods.isNotEmpty() ||
        card.tags.isNotEmpty() ||
        card.notes.isNotBlank()

// Share only parsed and user-formatted details — never raw OCR text.
internal fun formatCardShareText(card: Card): String {
    val blocks = mutableListOf<String>()
    val headerLines = buildList {
        card.title.trim().takeIf(String::isNotEmpty)?.let(::add)
        val who = listOf(card.name.trim(), card.role.trim(), card.department.trim(), card.company.trim())
            .filter(String::isNotEmpty)
            .joinToString(" · ")
        if (who.isNotEmpty()) add(who)
    }
    if (headerLines.isNotEmpty()) blocks += headerLines.joinToString("\n")

    if (card.fields.isNotEmpty()) {
        blocks += card.fields.joinToString("\n") { "${it.displayLabel}: ${it.value}" }
    }

    val contactLines = buildList {
        card.methods.filter { it.type != ContactType.ADDRESS }.forEach { method ->
            add("${method.platform}: ${method.value}")
        }
        card.methods.filter { it.type == ContactType.ADDRESS }.forEach { addr ->
            add("Address: ${addr.value}")
        }
    }
    if (contactLines.isNotEmpty()) blocks += contactLines.joinToString("\n")

    if (card.tags.isNotEmpty()) {
        blocks += card.tags.joinToString(" ") { "#$it" }
    }
    card.notes.trim().takeIf(String::isNotEmpty)?.let { blocks += it }
    return blocks.joinToString("\n\n").trim()
}

internal fun formatCardsShareText(cards: List<Card>): String =
    cards.map(::formatCardShareText).filter(String::isNotBlank).joinToString("\n\n---\n\n")

fun launchShareText(context: Context, text: String, subject: String = "Postcard"): Boolean {
    if (text.isBlank()) return false
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(intent, "Share postcard text")
    return runCatching { context.startActivity(chooser); true }.getOrDefault(false)
}

private fun decodeScaledForShowcase(file: File, targetLongSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / (sample * 2) >= targetLongSide) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun buildShowcaseTextLayout(
    text: String,
    paint: TextPaint,
    widthPx: Int,
    maxLines: Int,
    extraSpacing: Float = 8f
): StaticLayout = StaticLayout.Builder
    .obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
    .setIncludePad(false)
    .setLineSpacing(extraSpacing, 1f)
    .setMaxLines(maxLines)
    .setEllipsize(TextUtils.TruncateAt.END)
    .build()

// Compose a clean archival postcard showcase image (front + optional back + structured formatted details).
internal fun renderPostcardShowcase(shelf: Shelf, card: Card, includeBack: Boolean = true): Bitmap? {
    val frontBmp = decodeScaledForShowcase(shelf.file(card.front), 1500) ?: return null
    val backBmp = if (includeBack && card.back != null) {
        decodeScaledForShowcase(shelf.file(card.back), 1500)
    } else null
    try {
        val canvasWidth = 1440
        val padX = 88f
        val padTop = 88f
        val innerW = canvasWidth - padX * 2f
        val maxFaceH = 1520f
        val gapY = 52f

        fun fitFace(bmp: Bitmap): Pair<Float, Float> {
            val aspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
            var w = innerW
            var h = w / aspect
            if (h > maxFaceH) {
                h = maxFaceH
                w = h * aspect
            }
            return w to h
        }

        val (fw, fh) = fitFace(frontBmp)
        val backSize = backBmp?.let(::fitFace)

        val textWidthPx = (innerW - 16f).toInt()
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(36, 34, 31)
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val whoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(104, 98, 90)
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val contactPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(54, 50, 46)
            textSize = 27f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val notesPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(88, 83, 76)
            textSize = 26f
        }
        val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(154, 72, 52)
            textSize = 25f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(138, 132, 122)
            textSize = 23f
        }

        val captionTitle = card.title.trim().ifBlank { card.name.trim() }
        val captionWho = buildList {
            if (card.title.isNotBlank() && card.name.isNotBlank()) add(card.name.trim())
            if (card.role.isNotBlank()) add(card.role.trim())
            if (card.department.isNotBlank()) add(card.department.trim())
            if (card.company.isNotBlank()) add(card.company.trim())
        }.joinToString("  ·  ")
        val allContactEntries = buildList {
            card.methods.filter { it.type != ContactType.ADDRESS }.forEach { m ->
                add("${m.platform}: ${m.value}")
            }
            card.methods.filter { it.type == ContactType.ADDRESS }.forEach { a ->
                add("Address: ${a.value}")
            }
        }
        val shownContactEntries = if (allContactEntries.size > 10) {
            allContactEntries.take(9) + "+${allContactEntries.size - 9} more"
        } else allContactEntries
        val notesText = card.notes.trim()
        val tagsText = card.tags.joinToString("   ") { "#$it" }
        val dateText = if (card.created > 0L) SimpleDateFormat("yyyy.MM.dd", Locale.US).format(Date(card.created)) else ""

        data class FooterBlock(val topGap: Float, val drawRuleBefore: Boolean, val layout: StaticLayout)
        val footerBlocks = mutableListOf<FooterBlock>()
        var hasHeaderBlock = false
        if (captionTitle.isNotEmpty()) {
            footerBlocks += FooterBlock(52f, false, buildShowcaseTextLayout(captionTitle, titlePaint, textWidthPx, 2, 10f))
            hasHeaderBlock = true
        }
        if (captionWho.isNotEmpty()) {
            footerBlocks += FooterBlock(if (hasHeaderBlock) 12f else 52f, false, buildShowcaseTextLayout(captionWho, whoPaint, textWidthPx, 2, 8f))
            hasHeaderBlock = true
        }
        if (shownContactEntries.isNotEmpty()) {
            shownContactEntries.forEachIndexed { idx, line ->
                val isFirst = idx == 0
                footerBlocks += FooterBlock(
                    topGap = when {
                        isFirst && hasHeaderBlock -> 34f
                        isFirst -> 52f
                        else -> 12f
                    },
                    drawRuleBefore = isFirst && hasHeaderBlock,
                    layout = buildShowcaseTextLayout(line, contactPaint, textWidthPx, 2, 6f)
                )
            }
        }
        if (notesText.isNotEmpty()) {
            footerBlocks += FooterBlock(
                topGap = if (footerBlocks.isEmpty()) 52f else 26f,
                drawRuleBefore = false,
                layout = buildShowcaseTextLayout(notesText, notesPaint, textWidthPx, 5, 8f)
            )
        }
        if (tagsText.isNotEmpty()) {
            footerBlocks += FooterBlock(
                topGap = if (footerBlocks.isEmpty()) 52f else 22f,
                drawRuleBefore = false,
                layout = buildShowcaseTextLayout(tagsText, tagPaint, textWidthPx, 2, 8f)
            )
        }
        if (dateText.isNotEmpty()) {
            footerBlocks += FooterBlock(
                topGap = if (footerBlocks.isEmpty()) 48f else 22f,
                drawRuleBefore = false,
                layout = buildShowcaseTextLayout(dateText, datePaint, textWidthPx, 1, 0f)
            )
        }

        val footerH = footerBlocks.sumOf { (it.topGap + it.layout.height).toDouble() }.toFloat()
        val contentH = fh + (backSize?.let { gapY + it.second } ?: 0f)
        val canvasHeight = (padTop + contentH + footerH + 84f).toInt().coerceAtLeast(480)
        val out = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(out)
        canvas.drawColor(AndroidColor.rgb(244, 241, 234))

        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(218, 212, 200)
            strokeWidth = 2f
        }
        val radius = 18f

        fun drawFramedFace(bmp: Bitmap, w: Float, h: Float, top: Float) {
            val left = (canvasWidth - w) / 2f
            val rect = RectF(left, top, left + w, top + h)
            // Soft layered drop shadow (software-canvas safe)
            for (layer in 3 downTo 1) {
                val expand = layer * 6f
                val shadowRect = RectF(
                    rect.left - expand * 0.4f,
                    rect.top + layer * 5f,
                    rect.right + expand * 0.4f,
                    rect.bottom + layer * 9f
                )
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = AndroidColor.argb(14 + (4 - layer) * 6, 30, 26, 22)
                }
                canvas.drawRoundRect(shadowRect, radius + expand * 0.3f, radius + expand * 0.3f, shadowPaint)
            }
            val clipPath = AndroidPath().apply { addRoundRect(rect, radius, radius, AndroidPath.Direction.CW) }
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, null, rect, bmpPaint)
            canvas.restore()
            canvas.drawRoundRect(rect, radius, radius, framePaint)
        }

        drawFramedFace(frontBmp, fw, fh, padTop)
        var cursorY = padTop + fh
        if (backBmp != null && backSize != null) {
            cursorY += gapY
            drawFramedFace(backBmp, backSize.first, backSize.second, cursorY)
            cursorY += backSize.second
        }

        val textX = padX + 8f
        for (block in footerBlocks) {
            if (block.drawRuleBefore) {
                val ruleY = cursorY + block.topGap * 0.48f
                canvas.drawLine(textX, ruleY, canvasWidth - padX - 8f, ruleY, rulePaint)
            }
            cursorY += block.topGap
            canvas.save()
            canvas.translate(textX, cursorY)
            block.layout.draw(canvas)
            canvas.restore()
            cursorY += block.layout.height
        }
        return out
    } finally {
        frontBmp.recycle()
        backBmp?.recycle()
    }
}

suspend fun prepareShowcaseShareUris(
    context: Context,
    shelf: Shelf,
    cards: List<Card>,
    includeBacks: Boolean = true,
    onProgress: (ExportProgress) -> Unit = {}
): ArrayList<Uri> = withContext(Dispatchers.IO) {
    val exportDir = File(context.cacheDir, "exports").apply {
        deleteRecursively()
        mkdirs()
    }
    val authority = "${context.packageName}.fileprovider"
    val used = mutableSetOf<String>()
    val uris = ArrayList<Uri>(cards.size)
    cards.forEachIndexed { index, card ->
        onProgress(ExportProgress(index, cards.size, "Rendering postcard ${index + 1} of ${cards.size}…"))
        val bmp = renderPostcardShowcase(shelf, card, includeBacks) ?: return@forEachIndexed
        try {
            val stem = safeExportStem(card.label, card.created, index + 1)
            val fileName = allocateExportFileName(stem, "_card", "jpg", used)
            val dst = File(exportDir, fileName)
            dst.outputStream().use { out ->
                check(bmp.compress(Bitmap.CompressFormat.JPEG, 92, out))
            }
            uris += FileProvider.getUriForFile(context, authority, dst)
        } finally {
            bmp.recycle()
        }
    }
    onProgress(ExportProgress(cards.size, cards.size, "Ready"))
    uris
}

suspend fun prepareZipShareUri(
    context: Context,
    shelf: Shelf,
    cards: List<Card>,
    includeBacks: Boolean = true,
    onProgress: (ExportProgress) -> Unit = {}
): Uri = withContext(Dispatchers.IO) {
    val exportDir = File(context.cacheDir, "exports").apply {
        deleteRecursively()
        mkdirs()
    }
    val dst = File(exportDir, defaultZipFileName(cards))
    dst.outputStream().use { out ->
        exportZipToStream(shelf, cards, out, includeBacks, onProgress)
    }
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dst)
}

fun launchShareZip(context: Context, uri: Uri, chooserTitle: String = "Share postcard backup"): Boolean {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("PostSnap Backup", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return runCatching { context.startActivity(chooser); true }.getOrDefault(false)
}

suspend fun exportZipToStream(
    shelf: Shelf,
    cards: List<Card>,
    output: OutputStream,
    includeBacks: Boolean = true,
    onProgress: (ExportProgress) -> Unit = {}
): ZipExportResult = withContext(Dispatchers.IO) {
    val items = buildPhotoPlan(cards, includeBacks)
    val totalSteps = items.size + 2
    val imagePaths = LinkedHashMap<String, String>(items.size)
    var photoCount = 0
    ZipOutputStream(BufferedOutputStream(output)).use { zip ->
        items.forEachIndexed { index, item ->
            onProgress(ExportProgress(index, totalSteps, "Packing photo ${index + 1} of ${items.size}…"))
            val src = shelf.file(item.side)
            if (!src.isFile) return@forEachIndexed
            val relPath = "images/${item.fileName}"
            zip.putNextEntry(ZipEntry(relPath))
            src.inputStream().use { input -> input.copyTo(zip) }
            zip.closeEntry()
            imagePaths[item.side.file] = relPath
            photoCount++
        }
        onProgress(ExportProgress(items.size, totalSteps, "Writing metadata…"))
        val jsonBytes = buildBackupJson(cards, imagePaths).toByteArray(Charsets.UTF_8)
        zip.putNextEntry(ZipEntry("postcards.json"))
        zip.write(jsonBytes)
        zip.closeEntry()

        val csvBytes = buildBackupCsv(cards, imagePaths).toByteArray(Charsets.UTF_8)
        zip.putNextEntry(ZipEntry("postcards.csv"))
        zip.write(csvBytes)
        zip.closeEntry()
    }
    onProgress(ExportProgress(totalSteps, totalSteps, "Done"))
    ZipExportResult(cards.size, photoCount)
}

suspend fun exportZipArchive(
    context: Context,
    shelf: Shelf,
    cards: List<Card>,
    targetUri: Uri,
    includeBacks: Boolean = true,
    onProgress: (ExportProgress) -> Unit = {}
): ZipExportResult = withContext(Dispatchers.IO) {
    val stream = context.contentResolver.openOutputStream(targetUri, "wt")
        ?: context.contentResolver.openOutputStream(targetUri)
        ?: throw IllegalStateException("Couldn't open destination file")
    stream.use { out ->
        exportZipToStream(shelf, cards, out, includeBacks, onProgress)
    }
}

private fun computeRestoredSignature(imageFile: File): Signature {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(imageFile.path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / (sample * 2) >= 720) sample *= 2
    val bmp = BitmapFactory.decodeFile(imageFile.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: return Signature(ByteArray(432))
    return try {
        if (Vision.loaded) Vision.savedSignature(bmp) else Signature(ByteArray(432))
    } finally {
        bmp.recycle()
    }
}

internal fun isDuplicateOfExisting(
    existing: List<Card>,
    created: Long,
    title: String,
    name: String,
    role: String,
    department: String,
    company: String,
    notes: String,
    hasBack: Boolean
): Boolean {
    if (created <= 0L) return false
    val cleanTitle = title.trim()
    val cleanName = name.trim()
    val cleanRole = role.trim()
    val cleanDepartment = department.trim()
    val cleanCompany = company.trim()
    val cleanNotes = notes.trim()
    return existing.any { card ->
        card.created == created &&
            card.title == cleanTitle &&
            card.name == cleanName &&
            card.role == cleanRole &&
            card.department == cleanDepartment &&
            card.company == cleanCompany &&
            card.notes == cleanNotes &&
            (card.back != null) == hasBack
    }
}

suspend fun importZipFromStream(
    cacheDir: File,
    shelf: Shelf,
    input: InputStream,
    onProgress: (ExportProgress) -> Unit = {}
): ZipImportResult = withContext(Dispatchers.IO) {
    val workDir = File(cacheDir, "import-zip-${UUID.randomUUID()}").apply { mkdirs() }
    val canonicalWork = workDir.canonicalFile
    try {
        onProgress(ExportProgress(0, 1, "Reading archive…"))
        var entryCount = 0
        var totalBytes = 0L
        val maxEntries = 5000
        val maxTotalBytes = 1024L * 1024L * 1024L
        val maxJsonBytes = 32L * 1024L * 1024L
        val extracted = HashMap<String, File>()
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(BufferedInputStream(input)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                check(entryCount <= maxEntries) { "Backup archive has too many entries" }
                val normalized = entry.name.replace('\\', '/').trimStart('/')
                if (entry.isDirectory || normalized.isEmpty() || normalized.startsWith("__MACOSX/")) {
                    zip.closeEntry()
                    continue
                }
                if (normalized.split('/').any { it == ".." || it.isEmpty() }) {
                    throw IllegalArgumentException("Invalid archive path")
                }
                val wanted = normalized == "postcards.json" || normalized.startsWith("images/")
                if (!wanted) {
                    zip.closeEntry()
                    continue
                }
                val dest = File(workDir, normalized).canonicalFile
                if (!dest.path.startsWith(canonicalWork.path + File.separator)) {
                    throw IllegalArgumentException("Invalid archive path")
                }
                dest.parentFile?.mkdirs()
                var entryBytes = 0L
                dest.outputStream().use { out ->
                    while (true) {
                        val read = zip.read(buffer)
                        if (read <= 0) break
                        entryBytes += read
                        totalBytes += read
                        if (normalized == "postcards.json" && entryBytes > maxJsonBytes) {
                            throw IllegalArgumentException("Backup metadata is too large")
                        }
                        if (totalBytes > maxTotalBytes) {
                            throw IllegalArgumentException("Backup archive exceeds size limit")
                        }
                        out.write(buffer, 0, read)
                    }
                }
                extracted[normalized] = dest
                zip.closeEntry()
            }
        }

        val jsonFile = extracted["postcards.json"]
            ?: throw IllegalArgumentException("Not a valid PostSnap backup")
        val root = JSONObject(jsonFile.readText(Charsets.UTF_8))
        val version = root.optInt("version", 0)
        if (version != 1) throw IllegalArgumentException("Unsupported backup version")
        val cardsArray = root.optJSONArray("cards")
            ?: throw IllegalArgumentException("Not a valid PostSnap backup")

        val total = cardsArray.length()
        if (total == 0) return@withContext ZipImportResult(0, 0, 0)

        var restored = 0
        var skipped = 0
        var failed = 0

        // Exported cards are newest-first; restore oldest-first so library ID order stays identical.
        for (step in 0 until total) {
            val idx = total - 1 - step
            onProgress(ExportProgress(step, total, "Restoring postcard ${step + 1} of $total…"))
            val obj = cardsArray.optJSONObject(idx)
            if (obj == null) { failed++; continue }
            val frontObj = obj.optJSONObject("front")
            if (frontObj == null) { failed++; continue }
            val frontKey = frontObj.optString("file").replace('\\', '/').trimStart('/')
            val frontFile = extracted[frontKey]?.takeIf(File::isFile)
            if (frontFile == null) { failed++; continue }

            val backObj = obj.optJSONObject("back")
            val backFile = backObj?.optString("file")
                ?.replace('\\', '/')?.trimStart('/')
                ?.let { extracted[it]?.takeIf(File::isFile) }

            val created = obj.optLong("created", 0L)
            val cardType = CardType.fromKey(obj.optString("cardType", CardType.POSTCARD.key))
            val title = obj.optString("title", "")
            val name = obj.optString("name", "")
            val role = obj.optString("role", "")
            val department = obj.optString("department", "")
            val company = obj.optString("company", "")
            val notes = obj.optString("notes", "")

            if (isDuplicateOfExisting(
                    existing = shelf.cards.value,
                    created = created,
                    title = title,
                    name = name,
                    role = role,
                    department = department,
                    company = company,
                    notes = notes,
                    hasBack = backFile != null
                )
            ) {
                skipped++
                continue
            }

            val tags = buildList {
                val arr = obj.optJSONArray("tags")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val t = arr.optString(i, "")
                        if (t.isNotBlank()) add(t)
                    }
                }
            }
            val methods = buildList {
                val arr = obj.optJSONArray("methods")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i) ?: continue
                        val type = ContactType.entries.firstOrNull { it.name == m.optString("type") } ?: ContactType.OTHER
                        val value = m.optString("value", "")
                        val label = m.optString("label", "")
                        if (value.isNotBlank()) add(ContactMethod(type, value, label))
                    }
                }
            }
            val fields = buildList {
                val arr = obj.optJSONArray("fields")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val f = arr.optJSONObject(i) ?: continue
                        val key = f.optString("key", "")
                        val value = f.optString("value", "")
                        val label = f.optString("label", "")
                        if (key.isNotBlank() && value.isNotBlank()) add(CardField(key, value, label))
                    }
                }
            }
            val barcodes = buildList {
                val arr = obj.optJSONArray("barcodes")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val b = arr.optJSONObject(i) ?: continue
                        val format = b.optString("format", "QR_CODE")
                        val value = b.optString("value", "")
                        val back = b.optBoolean("back", false)
                        if (value.isNotBlank()) add(CardBarcode(format, value, back))
                    }
                }
            }

            // Import only key structured details and images; never import or auto-run raw OCR text.
            val frontSide = RestoredSide(
                file = frontFile,
                aspect = frontObj.optDouble("aspect", 1.5).toFloat(),
                raw = "",
                correction = null,
                state = "ready",
                signature = computeRestoredSignature(frontFile)
            )
            val backSide = if (backObj != null && backFile != null) {
                RestoredSide(
                    file = backFile,
                    aspect = backObj.optDouble("aspect", 1.5).toFloat(),
                    raw = "",
                    correction = null,
                    state = "ready",
                    signature = computeRestoredSignature(backFile)
                )
            } else null

            runCatching {
                shelf.restoreCard(
                    RestoredCard(
                        created = created,
                        title = title,
                        name = name,
                        company = company,
                        notes = notes,
                        methods = methods,
                        tags = tags,
                        front = frontSide,
                        back = backSide,
                        role = role,
                        department = department,
                        cardType = cardType,
                        fields = fields,
                        barcodes = barcodes
                    )
                )
            }.onSuccess { restored++ }.onFailure { failed++ }
        }
        onProgress(ExportProgress(total, total, "Done"))
        ZipImportResult(restored, skipped, failed)
    } finally {
        workDir.deleteRecursively()
    }
}

suspend fun importZipArchive(
    context: Context,
    shelf: Shelf,
    sourceUri: Uri,
    onProgress: (ExportProgress) -> Unit = {}
): ZipImportResult = withContext(Dispatchers.IO) {
    val stream = context.contentResolver.openInputStream(sourceUri)
        ?: throw IllegalStateException("Couldn't read selected archive")
    stream.use { input ->
        importZipFromStream(context.cacheDir, shelf, input, onProgress)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(
    cards: List<Card>,
    album: Album,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasAnyBack = remember(cards) { cards.any { it.back != null } }
    var includeBacks by remember(cards) { mutableStateOf(true) }
    var progress by remember { mutableStateOf<ExportProgress?>(null) }
    val busy = progress != null
    val photoCount = remember(cards, includeBacks) {
        cards.sumOf { 1 + if (includeBacks && it.back != null) 1 else 0 }
    }

    val createZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            progress = ExportProgress(0, photoCount + 2, "Creating archive…")
            try {
                val res = exportZipArchive(context, album.shelf, cards, uri, includeBacks) {
                    progress = it
                }
                progress = null
                onDone(
                    if (res.cardCount == 1) "Exported postcard archive (.zip)"
                    else "Exported ${res.cardCount} postcards (${res.photoCount} photos)"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                progress = null
                album.message("Couldn't export archive")
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !busy || it != SheetValue.Hidden }
        )
    ) {
        val singleCard = cards.singleOrNull()
        val formattedShareText = remember(cards) { formatCardsShareText(cards) }
        val hasShareableText = formattedShareText.isNotBlank()
        val shareSubject = singleCard?.title?.trim()?.ifBlank { singleCard.name.trim() }?.ifBlank { "Postcard" } ?: "Postcards"
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    if (cards.size == 1) "Share & export" else "Share & export (${cards.size})",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium
                )
                val subtitle = buildString {
                    append("$photoCount photo${if (photoCount == 1) "" else "s"}")
                    if (singleCard != null) append(" · ${singleCard.label}")
                }
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (hasAnyBack) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { includeBacks = !includeBacks }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Include back sides", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (includeBacks) "Include both front and back" else "Front side only",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = includeBacks,
                            onCheckedChange = { if (!busy) includeBacks = it },
                            enabled = !busy
                        )
                    }
                }
            }

            val activeProgress = progress
            if (activeProgress != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(activeProgress.label, style = MaterialTheme.typography.bodyMedium)
                        val fraction = if (activeProgress.total > 0) {
                            (activeProgress.done.toFloat() / activeProgress.total.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Share to apps",
                        Modifier.padding(horizontal = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    CardActionGroup {
                        ExportActionRow(
                            title = "Share photo & info",
                            subtitle = when {
                                singleCard != null && includeBacks && singleCard.back != null ->
                                    "Front & back showcase card with saved details"
                                singleCard != null -> "Framed postcard image with saved details"
                                else -> "Showcase images & saved details (${cards.size})"
                            },
                            icon = { PostcardShowcaseIcon() }
                        ) {
                            scope.launch {
                                progress = ExportProgress(0, cards.size, "Rendering postcard…")
                                try {
                                    val uris = prepareShowcaseShareUris(context, album.shelf, cards, includeBacks) {
                                        progress = it
                                    }
                                    progress = null
                                    if (launchShareImages(
                                            context = context,
                                            uris = uris,
                                            chooserTitle = "Share photo & info",
                                            text = formattedShareText.ifBlank { null },
                                            subject = shareSubject
                                        )
                                    ) {
                                        onDismiss()
                                    } else {
                                        album.message("No app available to share")
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    progress = null
                                    album.message("Couldn't prepare postcard to share")
                                }
                            }
                        }
                        HorizontalDivider(
                            Modifier.padding(start = 52.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        ExportActionRow(
                            title = "Share text only",
                            subtitle = if (hasShareableText) "Saved title, contacts, tags & notes" else "No saved details yet",
                            enabled = hasShareableText,
                            icon = { ShareTextIcon() }
                        ) {
                            if (launchShareText(context, formattedShareText, shareSubject)) {
                                onDismiss()
                            } else {
                                album.message("No app available to share text")
                            }
                        }
                        HorizontalDivider(
                            Modifier.padding(start = 52.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        ExportActionRow(
                            title = "Share photos only",
                            subtitle = if (photoCount > 24) "Large batch · ZIP recommended" else "Original cropped photos without text",
                            icon = { ImportPhotoIcon(Modifier.size(20.dp)) }
                        ) {
                            scope.launch {
                                progress = ExportProgress(0, photoCount, "Preparing photos…")
                                try {
                                    val uris = prepareShareUris(context, album.shelf, cards, includeBacks) {
                                        progress = it
                                    }
                                    progress = null
                                    if (launchShareImages(context, uris, "Share photos")) {
                                        onDismiss()
                                    } else {
                                        album.message("No app available to share photos")
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    progress = null
                                    album.message("Couldn't prepare photos to share")
                                }
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Save & backup",
                        Modifier.padding(horizontal = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    CardActionGroup {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ExportActionRow(
                                title = "Save photos to Gallery",
                                subtitle = "Pictures/PostSnap",
                                icon = { GallerySaveIcon() }
                            ) {
                                scope.launch {
                                    progress = ExportProgress(0, photoCount, "Saving to Gallery…")
                                    try {
                                        val saved = exportToGallery(context, album.shelf, cards, includeBacks) {
                                            progress = it
                                        }
                                        progress = null
                                        onDone(
                                            if (saved == 1) "Saved photo to Pictures/PostSnap"
                                            else "Saved $saved photos to Pictures/PostSnap"
                                        )
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        progress = null
                                        album.message("Couldn't save photos to Gallery")
                                    }
                                }
                            }
                            HorizontalDivider(
                                Modifier.padding(start = 52.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        }
                        ExportActionRow(
                            title = "Save backup (.zip)",
                            subtitle = "Photos & key details (JSON + CSV)",
                            icon = { ImportBackupIcon() }
                        ) {
                            createZipLauncher.launch(defaultZipFileName(cards))
                        }
                        HorizontalDivider(
                            Modifier.padding(start = 52.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        ExportActionRow(
                            title = "Share backup (.zip)",
                            subtitle = "Send full archive to another app or phone",
                            icon = { ArchiveZipIcon() }
                        ) {
                            scope.launch {
                                progress = ExportProgress(0, photoCount + 2, "Packing backup…")
                                try {
                                    val uri = prepareZipShareUri(context, album.shelf, cards, includeBacks) {
                                        progress = it
                                    }
                                    progress = null
                                    if (launchShareZip(context, uri)) {
                                        onDismiss()
                                    } else {
                                        album.message("No app available to share archive")
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    progress = null
                                    album.message("Couldn't prepare archive to share")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportActionRow(
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val contentAlpha = if (enabled) 1f else 0.45f
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 58.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha)) {
            icon()
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha)
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
            )
        }
    }
}
