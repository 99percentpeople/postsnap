package app.postsnap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private val editorMint = Color(0xff81ffdb)
private val editorBg = Color(0xf40b1110)
private val editorSurface = Color(0xff172321)

internal enum class AspectPreset(val label: String, val ratio: Double?) {
    AUTO("Auto ratio", null),
    CLASSIC_3_2("3:2", 1.5),
    POSTCARD_A6("A6", 1.4142),
    FOUR_THREE("4:3", 4.0 / 3.0),
    SQUARE("1:1", 1.0);

    fun next(): AspectPreset = entries[(ordinal + 1) % entries.size]
}

internal data class CropResult(
    val staged: StagedFile,
    val preview: Bitmap,
    val signature: Signature,
    val quad: Quad,
    val rotationSteps: Int
)

private fun rotateBitmap90Cw(source: Bitmap, steps: Int): Bitmap {
    val norm = ((steps % 4) + 4) % 4
    if (norm == 0) return source
    val matrix = Matrix().apply { postRotate(90f * norm) }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

internal fun rotateQuadCw(quad: Quad): Quad {
    val mapped = quad.points.map { p -> PointF(1f - p.y, p.x) }
    return Quad(listOf(mapped[3], mapped[0], mapped[1], mapped[2]))
}

internal fun isValidConvexQuad(points: List<PointF>): Boolean {
    if (points.size != 4) return false
    for (i in 0..3) {
        val a = points[i]
        val b = points[(i + 1) % 4]
        val c = points[(i + 2) % 4]
        if (hypot(b.x - a.x, b.y - a.y) < 0.06f) return false
        val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        if (cross <= 0.002f) return false
    }
    return true
}

private fun clampCornerMove(points: List<PointF>, index: Int, candidate: PointF): List<PointF> {
    val clamped = PointF(candidate.x.coerceIn(0f, 1f), candidate.y.coerceIn(0f, 1f))
    val direct = points.toMutableList().apply { this[index] = clamped }
    if (isValidConvexQuad(direct)) return direct
    // Slide gracefully to the furthest valid point along the move vector
    val origin = points[index]
    var lo = 0f
    var hi = 1f
    var best = points
    repeat(6) {
        val mid = (lo + hi) * 0.5f
        val probe = PointF(
            (origin.x + (clamped.x - origin.x) * mid).coerceIn(0f, 1f),
            (origin.y + (clamped.y - origin.y) * mid).coerceIn(0f, 1f)
        )
        val trial = points.toMutableList().apply { this[index] = probe }
        if (isValidConvexQuad(trial)) {
            best = trial
            lo = mid
        } else {
            hi = mid
        }
    }
    return best
}

private fun clampEdgeMove(points: List<PointF>, edgeIndex: Int, dx: Float, dy: Float): List<PointF> {
    val i1 = edgeIndex
    val i2 = (edgeIndex + 1) % 4
    val p1 = PointF((points[i1].x + dx).coerceIn(0f, 1f), (points[i1].y + dy).coerceIn(0f, 1f))
    val p2 = PointF((points[i2].x + dx).coerceIn(0f, 1f), (points[i2].y + dy).coerceIn(0f, 1f))
    val trial = points.toMutableList().apply {
        this[i1] = p1
        this[i2] = p2
    }
    return if (isValidConvexQuad(trial)) trial else points
}

private fun pointToSegmentDistance(p: Offset, a: Offset, b: Offset): Float {
    val ab = b - a
    val lenSq = ab.x * ab.x + ab.y * ab.y
    if (lenSq < 1e-4f) return (p - a).getDistance()
    val t = (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / lenSq).coerceIn(0f, 1f)
    val proj = Offset(a.x + t * ab.x, a.y + t * ab.y)
    return (p - proj).getDistance()
}

private fun scalePreviewBitmap(bitmap: Bitmap, maxSide: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxSide) return bitmap.copy(Bitmap.Config.ARGB_8888, false)
    val ratio = maxSide.toFloat() / longest
    return Bitmap.createScaledBitmap(
        bitmap,
        (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
        (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
        true
    )
}

internal suspend fun applyPerspectiveCrop(
    sourceFile: File,
    quad: Quad,
    rotationSteps: Int,
    shelf: Shelf,
    forcedRatio: Double? = null
): CropResult = withContext(Dispatchers.Default) {
    val raw = requireNotNull(BitmapFactory.decodeFile(sourceFile.path)) { "Missing crop source" }
    val oriented = try {
        val rot = rotateBitmap90Cw(raw, rotationSteps)
        if (rot !== raw) raw.recycle()
        rot
    } catch (t: Throwable) {
        raw.recycle()
        throw t
    }
    val cropped = try {
        val isFull = forcedRatio == null && quad.points.zip(fullFrameQuad.points).all { (a, b) ->
            kotlin.math.abs(a.x - b.x) < 0.004f && kotlin.math.abs(a.y - b.y) < 0.004f
        }
        if (isFull) oriented else Vision.cropBitmap(oriented, quad, maxSize = 2400, forcedRatio = forcedRatio)
    } finally {
        // Keep oriented alive if cropped === oriented; recycle below after staging.
    }
    try {
        val staged = shelf.stage(cropped)
        val signature = Vision.savedSignature(cropped)
        val preview = scalePreviewBitmap(cropped, 480)
        CropResult(staged, preview, signature, quad, ((rotationSteps % 4) + 4) % 4)
    } finally {
        if (cropped !== oriented && !cropped.isRecycled) cropped.recycle()
        if (!oriented.isRecycled) oriented.recycle()
    }
}

@Composable
internal fun CropEditorOverlay(
    sourceFile: File,
    initialQuad: Quad,
    autoQuad: Quad?,
    initialRotationSteps: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApply: (Quad, Int, Double?) -> Unit
) {
    BackHandler(enabled = !busy) { onDismiss() }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var rotationSteps by remember(sourceFile, initialRotationSteps) { mutableIntStateOf(((initialRotationSteps % 4) + 4) % 4) }
    var points by remember(sourceFile, initialQuad) { mutableStateOf(initialQuad.points) }
    var baseAutoPoints by remember(sourceFile, autoQuad) { mutableStateOf(autoQuad?.points) }
    var aspectPreset by remember(sourceFile) { mutableStateOf(AspectPreset.AUTO) }
    var activeCorner by remember { mutableIntStateOf(-1) }
    var activeEdge by remember { mutableIntStateOf(-1) }

    // Decode a display-resolution copy of the source photo; re-orient cleanly when user taps Rotate.
    val rawDisplay by produceState<Bitmap?>(null, sourceFile) {
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.path, bounds)
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longest / (sample * 2) >= 1440) sample *= 2
            BitmapFactory.decodeFile(sourceFile.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
    val displayBitmap = remember(rawDisplay, rotationSteps) {
        val bmp = rawDisplay ?: return@remember null
        rotateBitmap90Cw(bmp, rotationSteps)
    }
    val displayImage = remember(displayBitmap) { displayBitmap?.asImageBitmap() }

    Column(
        Modifier
            .fillMaxSize()
            .background(editorBg)
            .safeDrawingPadding()
    ) {
        // Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDismiss, enabled = !busy) {
                Icon(Icons.Default.Close, "Cancel crop", tint = Color.White)
            }
            Column(Modifier.weight(1f).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Adjust corners", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Drag corners or edges to refine crop",
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 11.sp
                )
            }
            TextButton(
                onClick = {
                    if (!busy) {
                        val nextRot = (rotationSteps + 1) % 4
                        rotationSteps = nextRot
                        points = rotateQuadCw(Quad(points)).points
                        baseAutoPoints = baseAutoPoints?.let { rotateQuadCw(Quad(it)).points }
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                },
                enabled = !busy
            ) {
                Icon(Icons.Default.Refresh, null, tint = editorMint, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Rotate", color = editorMint, fontSize = 13.sp)
            }
        }

        // Interactive 4-corner canvas with generous outer touch margin so edge corners never fight system back gestures
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            val img = displayImage
            if (img == null) {
                CircularProgressIndicator(color = editorMint)
            } else {
                val maxW = constraints.maxWidth.toFloat()
                val maxH = constraints.maxHeight.toFloat()
                val scale = min(maxW / img.width.toFloat(), maxH / img.height.toFloat())
                val imgW = img.width * scale
                val imgH = img.height * scale
                val imgLeft = (maxW - imgW) / 2f
                val imgTop = (maxH - imgH) / 2f
                val imageRect = Rect(imgLeft, imgTop, imgLeft + imgW, imgTop + imgH)

                val latestPoints by rememberUpdatedState(points)
                val cornerHitPx = with(density) { 42.dp.toPx() }
                val edgeHitPx = with(density) { 26.dp.toPx() }

                Box(Modifier.fillMaxSize()) {
                    // Base photo
                    Image(
                        bitmap = img,
                        contentDescription = "Postcard crop source",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .offset { IntOffset(imgLeft.roundToInt(), imgTop.roundToInt()) }
                            .size(with(density) { imgW.toDp() }, with(density) { imgH.toDp() })
                            .clip(RoundedCornerShape(4.dp))
                    )

                    // Interactive dimmed mask, perspective grid, handles, and gesture detector
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(imageRect, busy) {
                                if (busy) return@pointerInput
                                fun toScreen(p: PointF) = Offset(
                                    imageRect.left + p.x * imageRect.width,
                                    imageRect.top + p.y * imageRect.height
                                )
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val startPts = latestPoints
                                    val screenPts = startPts.map(::toScreen)

                                    var grabbedCorner = -1
                                    var bestCornerDist = cornerHitPx
                                    for (i in 0..3) {
                                        val d = (down.position - screenPts[i]).getDistance()
                                        if (d < bestCornerDist) {
                                            bestCornerDist = d
                                            grabbedCorner = i
                                        }
                                    }
                                    var grabbedEdge = -1
                                    if (grabbedCorner < 0) {
                                        var bestEdgeDist = edgeHitPx
                                        for (i in 0..3) {
                                            val d = pointToSegmentDistance(down.position, screenPts[i], screenPts[(i + 1) % 4])
                                            if (d < bestEdgeDist) {
                                                bestEdgeDist = d
                                                grabbedEdge = i
                                            }
                                        }
                                    }

                                    if (grabbedCorner >= 0 || grabbedEdge >= 0) {
                                        activeCorner = grabbedCorner
                                        activeEdge = grabbedEdge
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        down.consume()
                                        var lastPos = down.position
                                        do {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            val delta = change.position - lastPos
                                            lastPos = change.position
                                            if (change.pressed && delta != Offset.Zero) {
                                                val dxNorm = delta.x / imageRect.width.coerceAtLeast(1f)
                                                val dyNorm = delta.y / imageRect.height.coerceAtLeast(1f)
                                                points = if (grabbedCorner >= 0) {
                                                    val cur = latestPoints[grabbedCorner]
                                                    clampCornerMove(latestPoints, grabbedCorner, PointF(cur.x + dxNorm, cur.y + dyNorm))
                                                } else {
                                                    clampEdgeMove(latestPoints, grabbedEdge, dxNorm, dyNorm)
                                                }
                                                change.consume()
                                            }
                                        } while (event.changes.any { it.pressed })
                                        activeCorner = -1
                                        activeEdge = -1
                                    }
                                }
                            }
                    ) {
                        val pts = points.map {
                            Offset(imageRect.left + it.x * imageRect.width, imageRect.top + it.y * imageRect.height)
                        }
                        val quadPath = Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            lineTo(pts[1].x, pts[1].y)
                            lineTo(pts[2].x, pts[2].y)
                            lineTo(pts[3].x, pts[3].y)
                            close()
                        }

                        // EvenOdd mask dimming outside the crop quad
                        val maskPath = Path().apply {
                            fillType = PathFillType.EvenOdd
                            addRect(imageRect)
                            addPath(quadPath)
                        }
                        drawPath(maskPath, Color.Black.copy(alpha = 0.58f))

                        // Subtle 3x3 perspective alignment grid inside the quad
                        val gridAlpha = if (activeCorner >= 0 || activeEdge >= 0) 0.42f else 0.18f
                        for (k in 1..2) {
                            val t = k / 3f
                            val topP = Offset(pts[0].x + (pts[1].x - pts[0].x) * t, pts[0].y + (pts[1].y - pts[0].y) * t)
                            val botP = Offset(pts[3].x + (pts[2].x - pts[3].x) * t, pts[3].y + (pts[2].y - pts[3].y) * t)
                            val leftP = Offset(pts[0].x + (pts[3].x - pts[0].x) * t, pts[0].y + (pts[3].y - pts[0].y) * t)
                            val rightP = Offset(pts[1].x + (pts[2].x - pts[1].x) * t, pts[1].y + (pts[2].y - pts[1].y) * t)
                            drawLine(Color.White.copy(alpha = gridAlpha), topP, botP, strokeWidth = 1.dp.toPx())
                            drawLine(Color.White.copy(alpha = gridAlpha), leftP, rightP, strokeWidth = 1.dp.toPx())
                        }

                        // Crisp quad outline (highlight active edge if dragging an edge)
                        drawPath(quadPath, Color.Black.copy(alpha = 0.45f), style = Stroke(4.5.dp.toPx(), join = StrokeJoin.Round))
                        drawPath(quadPath, editorMint, style = Stroke(2.2.dp.toPx(), join = StrokeJoin.Round))
                        if (activeEdge in 0..3) {
                            drawLine(
                                Color.White,
                                pts[activeEdge],
                                pts[(activeEdge + 1) % 4],
                                strokeWidth = 3.5.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        // Subtle midpoint pills on each edge
                        for (i in 0..3) {
                            val mid = (pts[i] + pts[(i + 1) % 4]) / 2f
                            val hot = activeEdge == i
                            drawCircle(Color.Black.copy(alpha = 0.45f), if (hot) 7.dp.toPx() else 5.dp.toPx(), mid)
                            drawCircle(if (hot) Color.White else editorMint, if (hot) 5.5.dp.toPx() else 3.5.dp.toPx(), mid)
                        }

                        // Large touch-friendly corner rings
                        for (i in 0..3) {
                            val hot = activeCorner == i
                            val outerR = if (hot) 15.dp.toPx() else 12.dp.toPx()
                            val innerR = if (hot) 7.5.dp.toPx() else 5.5.dp.toPx()
                            drawCircle(Color.Black.copy(alpha = 0.45f), outerR + 2.dp.toPx(), pts[i])
                            drawCircle(Color.White, outerR, pts[i])
                            drawCircle(editorMint, outerR - 2.5.dp.toPx(), pts[i])
                            drawCircle(Color(0xff0b1c19), innerR, pts[i])
                        }
                    }

                    // 2.4x Magnifier loupe floating opposite the user's active corner!
                    if (activeCorner in 0..3) {
                        val pt = points[activeCorner]
                        val loupeAlignment = if (pt.x < 0.5f && pt.y < 0.45f) Alignment.TopEnd else Alignment.TopStart
                        val loupeSize = 96.dp
                        Box(
                            Modifier
                                .align(loupeAlignment)
                                .padding(6.dp)
                                .size(loupeSize)
                                .clip(CircleShape)
                                .background(Color.Black)
                                .border(2.5.dp, editorMint, CircleShape)
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                val srcW = img.width
                                val srcH = img.height
                                val px = (pt.x * srcW).roundToInt()
                                val py = (pt.y * srcH).roundToInt()
                                val span = (min(srcW, srcH) * 0.18f).roundToInt().coerceAtLeast(48)
                                val half = span / 2
                                val srcLeft = (px - half).coerceIn(0, (srcW - span).coerceAtLeast(0))
                                val srcTop = (py - half).coerceIn(0, (srcH - span).coerceAtLeast(0))
                                val actualW = span.coerceAtMost(srcW - srcLeft).coerceAtLeast(1)
                                val actualH = span.coerceAtMost(srcH - srcTop).coerceAtLeast(1)
                                drawImage(
                                    image = img,
                                    srcOffset = IntOffset(srcLeft, srcTop),
                                    srcSize = IntSize(actualW, actualH),
                                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                                )
                                // Crosshair positioned at exact corner point inside the loupe crop
                                val cx = ((px - srcLeft).toFloat() / actualW) * size.width
                                val cy = ((py - srcTop).toFloat() / actualH) * size.height
                                val arm = 12.dp.toPx()
                                drawLine(Color.Black.copy(alpha = 0.65f), Offset(cx - arm, cy), Offset(cx + arm, cy), 3.dp.toPx())
                                drawLine(Color.Black.copy(alpha = 0.65f), Offset(cx, cy - arm), Offset(cx, cy + arm), 3.dp.toPx())
                                drawLine(editorMint, Offset(cx - arm, cy), Offset(cx + arm, cy), 1.6.dp.toPx())
                                drawLine(editorMint, Offset(cx, cy - arm), Offset(cx, cy + arm), 1.6.dp.toPx())
                                drawCircle(Color.White, 3.dp.toPx(), Offset(cx, cy), style = Stroke(1.5.dp.toPx()))
                            }
                        }
                    }
                }
            }
        }

        // Bottom toolbar: Auto / Full / Ratio preset / Apply
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val autoPts = baseAutoPoints
            if (autoPts != null) {
                OutlinedButton(
                    onClick = {
                        points = autoPts
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
                ) { Text("Auto", fontSize = 12.sp) }
            }
            OutlinedButton(
                onClick = {
                    points = fullFrameQuad.points
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                enabled = !busy,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
            ) { Text("Full", fontSize = 12.sp) }
            OutlinedButton(
                onClick = {
                    aspectPreset = aspectPreset.next()
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                enabled = !busy,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = if (aspectPreset == AspectPreset.AUTO) Color.White else editorMint
                ),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (aspectPreset == AspectPreset.AUTO) Color.White.copy(alpha = 0.35f) else editorMint.copy(alpha = 0.75f)
                ),
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
            ) { Text(aspectPreset.label, fontSize = 12.sp) }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { onApply(Quad(points), rotationSteps, aspectPreset.ratio) },
                enabled = !busy && displayImage != null,
                colors = ButtonDefaults.buttonColors(containerColor = editorMint, contentColor = Color(0xff062620)),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xff062620))
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(Icons.Default.Check, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (busy) "Cropping…" else "Apply", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
