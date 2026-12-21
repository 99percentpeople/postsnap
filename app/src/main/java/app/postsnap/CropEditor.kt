package app.postsnap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private val editorMint = Color(0xff81ffdb)
private val editorBg = Color(0xf40b1110)
private val editorSurface = Color(0xff172321)

private enum class CropToolTab { RATIO, FILTER }

internal data class PhotoEditSpec(
    val quad: Quad,
    val rotationSteps: Int,
    val forcedRatio: Double?,
    val preserveForcedOrientation: Boolean,
    val filter: PhotoFilter
)

internal data class CropResult(
    val staged: StagedFile,
    val preview: Bitmap,
    val signature: Signature,
    val quad: Quad,
    val rotationSteps: Int,
    val filter: PhotoFilter = PhotoFilter.ORIGINAL
)

internal fun isFullFrameQuad(quad: Quad): Boolean =
    quad.points.zip(fullFrameQuad.points).all { (a, b) ->
        kotlin.math.abs(a.x - b.x) < 0.004f && kotlin.math.abs(a.y - b.y) < 0.004f
    }

internal fun clampPreviewPan(
    pan: Offset,
    zoom: Float,
    fitWidth: Float,
    fitHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float
): Offset {
    if (zoom <= 1.01f) return Offset.Zero
    val maxX = ((fitWidth * zoom - viewportWidth) / 2f).coerceAtLeast(0f)
    val maxY = ((fitHeight * zoom - viewportHeight) / 2f).coerceAtLeast(0f)
    return Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
}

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
    forcedRatio: Double? = null,
    filter: PhotoFilter = PhotoFilter.DEFAULT,
    optics: CameraOptics? = null,
    preserveForcedOrientation: Boolean = false
): CropResult = withContext(Dispatchers.Default) {
    val raw = requireNotNull(BitmapFactory.decodeFile(sourceFile.path)) { "Missing crop source" }
    val normRot = ((rotationSteps % 4) + 4) % 4
    val activeOptics = if (normRot == 0) optics else null
    val oriented = try {
        val rot = rotateBitmap90Cw(raw, normRot)
        if (rot !== raw) raw.recycle()
        rot
    } catch (t: Throwable) {
        raw.recycle()
        throw t
    }
    val cropped = try {
        val isFull = forcedRatio == null && isFullFrameQuad(quad)
        if (isFull) oriented else Vision.cropBitmap(
            oriented,
            quad,
            maxSize = 3840,
            forcedRatio = forcedRatio,
            optics = activeOptics,
            preserveForcedOrientation = preserveForcedOrientation
        )
    } finally {
        // Keep oriented alive if cropped === oriented; recycle below after staging.
    }
    var filtered: Bitmap? = null
    try {
        val signature = Vision.savedSignature(cropped)
        filtered = PhotoFilters.apply(cropped, filter)
        val staged = shelf.stage(filtered)
        val preview = scalePreviewBitmap(filtered, 480)
        CropResult(staged, preview, signature, quad, normRot, filter)
    } finally {
        if (filtered != null && filtered !== cropped && filtered !== oriented && !filtered.isRecycled) {
            filtered.recycle()
        }
        if (cropped !== oriented && !cropped.isRecycled) cropped.recycle()
        if (!oriented.isRecycled) oriented.recycle()
    }
}

private fun presetDetailLabel(preset: AspectPreset, landscape: Boolean): String = when (preset) {
    AspectPreset.POSTCARD_STD -> if (landscape) "148×100" else "100×148"
    AspectPreset.POSTCARD_A6 -> if (landscape) "148×105" else "105×148"
    AspectPreset.PHOTO_4_6 -> if (landscape) "3:2" else "2:3"
    AspectPreset.CARD_5_7 -> if (landscape) "178×127" else "127×178"
    AspectPreset.NAME_CARD -> if (landscape) "90×54" else "54×90"
    AspectPreset.FOUR_THREE -> if (landscape) "4:3" else "3:4"
    AspectPreset.PANORAMA -> if (landscape) "2:1" else "1:2"
    else -> preset.detail
}

@Composable
internal fun CropEditorOverlay(
    sourceFile: File,
    initialQuad: Quad,
    autoQuad: Quad?,
    initialRotationSteps: Int,
    initialFilter: PhotoFilter = PhotoFilter.DEFAULT,
    initialOptics: CameraOptics? = null,
    alreadyCropped: Boolean = false,
    applyLabel: String = "Apply",
    busy: Boolean,
    onDismiss: () -> Unit,
    onApply: (PhotoEditSpec) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val rotateIconAngle = remember(sourceFile) { Animatable(0f) }

    var rotationSteps by remember(sourceFile, initialRotationSteps) { mutableIntStateOf(((initialRotationSteps % 4) + 4) % 4) }
    var points by remember(sourceFile, initialQuad) { mutableStateOf(initialQuad.points) }
    var baseAutoPoints by remember(sourceFile, autoQuad) { mutableStateOf(autoQuad?.points) }
    var aspectPreset by remember(sourceFile) { mutableStateOf(AspectPreset.AUTO) }
    var swapRatioOrientation by remember(sourceFile) { mutableStateOf(false) }
    var customRatio by remember(sourceFile) { mutableStateOf<Double?>(null) }
    var customRatioTag by remember(sourceFile) { mutableStateOf("") }
    var showCustomRatioDialog by remember { mutableStateOf(false) }
    var customWidthDraft by remember { mutableStateOf("148") }
    var customHeightDraft by remember { mutableStateOf("100") }
    var selectedFilter by remember(sourceFile, initialFilter) { mutableStateOf(initialFilter) }
    var toolTab by remember(sourceFile) { mutableStateOf(CropToolTab.RATIO) }
    var previewMode by remember(sourceFile, alreadyCropped) { mutableStateOf(alreadyCropped) }
    var previewZoom by remember(sourceFile) { mutableFloatStateOf(1f) }
    var previewPan by remember(sourceFile) { mutableStateOf(Offset.Zero) }
    var zoomAnimJob by remember(sourceFile) { mutableStateOf<Job?>(null) }
    fun animatePreviewZoom(targetZoom: Float, targetPan: Offset) {
        zoomAnimJob?.cancel()
        val startZoom = previewZoom
        val startPan = previewPan
        zoomAnimJob = scope.launch {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f)
            ) { t, _ ->
                previewZoom = startZoom + (targetZoom - startZoom) * t
                previewPan = Offset(
                    startPan.x + (targetPan.x - startPan.x) * t,
                    startPan.y + (targetPan.y - startPan.y) * t
                )
            }
            previewZoom = targetZoom
            previewPan = targetPan
        }
    }
    BackHandler(enabled = !busy) {
        when {
            previewMode && previewZoom > 1.05f -> animatePreviewZoom(1f, Offset.Zero)
            previewMode != alreadyCropped -> previewMode = alreadyCropped
            else -> onDismiss()
        }
    }
    var previewBitmap by remember(sourceFile) { mutableStateOf<Bitmap?>(null) }
    var filterThumbBitmaps by remember(sourceFile) { mutableStateOf<Map<PhotoFilter, Bitmap>>(emptyMap()) }
    var renderingPreview by remember { mutableStateOf(false) }
    var activeCorner by remember { mutableIntStateOf(-1) }
    var activeEdge by remember { mutableIntStateOf(-1) }

    // Decode a display-resolution copy of the source photo; re-orient cleanly when user taps Rotate.
    val rawDisplay by produceState<Bitmap?>(null, sourceFile) {
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.path, bounds)
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longest / (sample * 2) >= 1800) sample *= 2
            BitmapFactory.decodeFile(sourceFile.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
    val displayBitmap = remember(rawDisplay, rotationSteps) {
        val bmp = rawDisplay ?: return@remember null
        rotateBitmap90Cw(bmp, rotationSteps)
    }
    val displayImage = remember(displayBitmap) { displayBitmap?.asImageBitmap() }
    val isFullAutoQuad = remember(points) { isFullFrameQuad(Quad(points)) }
    val isNaturallyLandscape = remember(displayBitmap, points, isFullAutoQuad) {
        val bmp = displayBitmap ?: return@remember true
        if (isFullAutoQuad) return@remember bmp.width >= bmp.height
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val top = hypot((points[1].x - points[0].x) * w, (points[1].y - points[0].y) * h)
        val bot = hypot((points[2].x - points[3].x) * w, (points[2].y - points[3].y) * h)
        val left = hypot((points[3].x - points[0].x) * w, (points[3].y - points[0].y) * h)
        val right = hypot((points[2].x - points[1].x) * w, (points[2].y - points[1].y) * h)
        (top + bot) >= (left + right)
    }
    val wantLandscapeRatio = remember(aspectPreset, isNaturallyLandscape, swapRatioOrientation, customRatio) {
        when (aspectPreset) {
            AspectPreset.CUSTOM -> (customRatio ?: 1.0) >= 1.0
            AspectPreset.SQUARE -> true
            else -> isNaturallyLandscape xor swapRatioOrientation
        }
    }
    val selectedRatio: Double? = remember(aspectPreset, customRatio, wantLandscapeRatio) {
        when (aspectPreset) {
            AspectPreset.AUTO -> null
            AspectPreset.CUSTOM -> customRatio
            AspectPreset.SQUARE -> 1.0
            else -> aspectPreset.ratio?.let { r -> if (wantLandscapeRatio) r else 1.0 / r }
        }
    }
    val canFlipRatioOrientation = aspectPreset != AspectPreset.AUTO &&
        aspectPreset != AspectPreset.SQUARE &&
        (aspectPreset != AspectPreset.CUSTOM || (customRatio != null && kotlin.math.abs(customRatio!! - 1.0) > 0.02))

    val autoMatchedPreset = remember(displayBitmap, points, isFullAutoQuad, rotationSteps, initialOptics) {
        val bmp = displayBitmap ?: return@remember null
        if (isFullAutoQuad) return@remember null
        val optics = if (rotationSteps % 4 == 0) initialOptics else null
        CardGeometry.resolve(Quad(points), bmp.width, bmp.height, optics = optics).matchedPreset
    }

    LaunchedEffect(previewMode, rotationSteps, selectedRatio, points) {
        zoomAnimJob?.cancel()
        previewZoom = 1f
        previewPan = Offset.Zero
    }

    LaunchedEffect(previewMode, displayBitmap, points, selectedRatio, selectedFilter, rotationSteps, initialOptics) {
        if (!previewMode) return@LaunchedEffect
        val bmp = displayBitmap ?: return@LaunchedEffect
        renderingPreview = true
        val optics = if (rotationSteps % 4 == 0) initialOptics else null
        val rendered = withContext(Dispatchers.Default) {
            runCatching {
                val isFull = selectedRatio == null && isFullFrameQuad(Quad(points))
                val base = if (isFull) bmp.copy(Bitmap.Config.ARGB_8888, false)
                else Vision.cropBitmap(
                    bmp,
                    Quad(points),
                    maxSize = 1600,
                    forcedRatio = selectedRatio,
                    optics = optics,
                    preserveForcedOrientation = selectedRatio != null
                )
                val out = PhotoFilters.apply(base, selectedFilter)
                if (out !== base && !base.isRecycled) base.recycle()
                out
            }.getOrNull()
        }
        val old = previewBitmap
        previewBitmap = rendered
        renderingPreview = false
        if (old != null && old !== rendered && !old.isRecycled) old.recycle()
    }

    // Generate crisp live mini-thumbnails for all 6 filters whenever the Filter strip is active.
    LaunchedEffect(toolTab, displayBitmap, points, selectedRatio, rotationSteps, initialOptics) {
        if (toolTab != CropToolTab.FILTER) return@LaunchedEffect
        val bmp = displayBitmap ?: return@LaunchedEffect
        val optics = if (rotationSteps % 4 == 0) initialOptics else null
        val nextMap = withContext(Dispatchers.Default) {
            runCatching {
                val base = Vision.cropBitmap(
                    bmp,
                    Quad(points),
                    maxSize = 168,
                    forcedRatio = selectedRatio,
                    optics = optics,
                    preserveForcedOrientation = selectedRatio != null
                )
                val map = LinkedHashMap<PhotoFilter, Bitmap>(PhotoFilter.entries.size)
                try {
                    for (f in PhotoFilter.entries) {
                        map[f] = if (f == PhotoFilter.ORIGINAL) {
                            base.copy(Bitmap.Config.ARGB_8888, false)
                        } else {
                            PhotoFilters.apply(base, f)
                        }
                    }
                    map
                } finally {
                    if (!base.isRecycled) base.recycle()
                }
            }.getOrNull()
        } ?: return@LaunchedEffect
        val old = filterThumbBitmaps
        filterThumbBitmaps = nextMap
        old.values.forEach { if (!it.isRecycled) it.recycle() }
    }

    DisposableEffect(sourceFile) {
        onDispose {
            previewBitmap?.let { if (!it.isRecycled) it.recycle() }
            previewBitmap = null
            filterThumbBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
            filterThumbBitmaps = emptyMap()
        }
    }
    val previewImage = remember(previewBitmap) {
        previewBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    val filterThumbImages = remember(filterThumbBitmaps) {
        filterThumbBitmaps.mapValues { (_, bmp) -> bmp.takeIf { !it.isRecycled }?.asImageBitmap() }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = editorBg
    ) {
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
    ) {
        // Compact top bar: Close | Animated Corners/Preview segmented pill | Rotate
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDismiss, enabled = !busy) {
                Icon(Icons.Default.Close, "Cancel crop", tint = Color.White)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val tabWidth = 84.dp
                val tabHeight = 32.dp
                val indicatorOffset by animateDpAsState(
                    targetValue = if (previewMode) tabWidth else 0.dp,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                    label = "cropTabSlide"
                )
                val cornersColor by animateColorAsState(
                    targetValue = if (!previewMode) Color(0xff062620) else Color.White.copy(alpha = 0.78f),
                    animationSpec = tween(180),
                    label = "cornersTabColor"
                )
                val previewColor by animateColorAsState(
                    targetValue = if (previewMode) Color(0xff062620) else Color.White.copy(alpha = 0.78f),
                    animationSpec = tween(180),
                    label = "previewTabColor"
                )
                Surface(
                    shape = CircleShape,
                    color = editorSurface,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                ) {
                    Box(Modifier.padding(3.dp).width(tabWidth * 2).height(tabHeight)) {
                        Box(
                            Modifier
                                .offset(x = indicatorOffset)
                                .width(tabWidth)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(editorMint)
                        )
                        Row(Modifier.fillMaxSize()) {
                            Box(
                                Modifier
                                    .width(tabWidth)
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .clickable(
                                        enabled = !busy,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        if (previewMode) {
                                            previewMode = false
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "Corners",
                                    color = cornersColor,
                                    fontSize = 12.sp,
                                    fontWeight = if (!previewMode) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                            Box(
                                Modifier
                                    .width(tabWidth)
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .clickable(
                                        enabled = !busy,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        if (!previewMode) {
                                            previewMode = true
                                            activeCorner = -1
                                            activeEdge = -1
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "Preview",
                                    color = previewColor,
                                    fontSize = 12.sp,
                                    fontWeight = if (previewMode) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
            IconButton(
                onClick = {
                    if (!busy) {
                        val nextRot = (rotationSteps + 1) % 4
                        rotationSteps = nextRot
                        points = rotateQuadCw(Quad(points)).points
                        baseAutoPoints = baseAutoPoints?.let { rotateQuadCw(Quad(it)).points }
                        if (aspectPreset == AspectPreset.CUSTOM && customRatio != null) {
                            customRatio = 1.0 / customRatio!!
                            val tmpW = customWidthDraft
                            customWidthDraft = customHeightDraft
                            customHeightDraft = tmpW
                            customRatioTag = "${customWidthDraft.trim()}×${customHeightDraft.trim()}"
                        }
                        scope.launch {
                            rotateIconAngle.animateTo(
                                rotateIconAngle.value + 90f,
                                spring(dampingRatio = 0.72f, stiffness = 360f)
                            )
                        }
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                },
                enabled = !busy,
                modifier = Modifier.semantics { contentDescription = "Rotate 90°" }
            ) {
                CompositionLocalProvider(LocalContentColor provides editorMint) {
                    RotateRightIcon(Modifier.size(21.dp).graphicsLayer { rotationZ = rotateIconAngle.value })
                }
            }
        }

        // Main stage: Interactive 4-corner editor OR live perspective-rectified preview (with smooth animated transition)
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            val img = displayImage
            if (img == null) {
                CircularProgressIndicator(color = editorMint)
            } else {
                AnimatedContent(
                    targetState = previewMode,
                    transitionSpec = {
                        if (targetState) {
                            (fadeIn(tween(220)) + scaleIn(tween(240, easing = FastOutSlowInEasing), initialScale = 0.94f))
                                .togetherWith(fadeOut(tween(140)))
                        } else {
                            (fadeIn(tween(200)) + scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 1.03f))
                                .togetherWith(fadeOut(tween(140)))
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    label = "cropStageTransition"
                ) { showingPreview ->
                    if (showingPreview) {
                        val pImg = previewImage
                        BoxWithConstraints(
                            Modifier
                                .fillMaxSize()
                                .clipToBounds(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (pImg != null) {
                                val viewportW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                                val viewportH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                                val marginX = with(density) { 22.dp.toPx() }
                                val marginY = with(density) { 10.dp.toPx() }
                                val availW = (viewportW - marginX * 2f).coerceAtLeast(1f)
                                val availH = (viewportH - marginY * 2f).coerceAtLeast(1f)
                                val fitScale = min(
                                    availW / pImg.width.coerceAtLeast(1).toFloat(),
                                    availH / pImg.height.coerceAtLeast(1).toFloat()
                                )
                                val fitW = pImg.width * fitScale
                                val fitH = pImg.height * fitScale
                                val previewW = with(density) { fitW.toDp() }
                                val previewH = with(density) { fitH.toDp() }
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .pointerInput(fitW, fitH, viewportW, viewportH, busy) {
                                            if (busy) return@pointerInput
                                            val touchSlop = viewConfiguration.touchSlop
                                            awaitEachGesture {
                                                awaitFirstDown(requireUnconsumed = false)
                                                var panAccum = Offset.Zero
                                                var pastSlop = false
                                                var multiTouch = false
                                                do {
                                                    val event = awaitPointerEvent()
                                                    val pressedCount = event.changes.count { it.pressed }
                                                    if (pressedCount == 0) break
                                                    if (pressedCount >= 2) multiTouch = true
                                                    val zoomChange = event.calculateZoom()
                                                    val panChange = event.calculatePan()
                                                    val curZoom = previewZoom
                                                    val curPan = previewPan
                                                    val canTransform = multiTouch || curZoom > 1.01f
                                                    if (!canTransform) continue
                                                    if (!pastSlop) {
                                                        panAccum += panChange
                                                        if (multiTouch ||
                                                            kotlin.math.abs(zoomChange - 1f) > 0.01f ||
                                                            panAccum.getDistance() > touchSlop
                                                        ) {
                                                            pastSlop = true
                                                            zoomAnimJob?.cancel()
                                                        }
                                                    }
                                                    if (pastSlop) {
                                                        val centroid = event.calculateCentroid(useCurrent = false)
                                                        val nextZoom = (curZoom * zoomChange).coerceIn(1f, 5f)
                                                        val nextPan = if (nextZoom <= 1.01f) {
                                                            Offset.Zero
                                                        } else {
                                                            val c = if (centroid.isSpecified) {
                                                                centroid - Offset(viewportW / 2f, viewportH / 2f)
                                                            } else Offset.Zero
                                                            val ratio = if (curZoom > 0f) nextZoom / curZoom else 1f
                                                            val rawPan = (curPan - c) * ratio + c + panChange
                                                            clampPreviewPan(rawPan, nextZoom, fitW, fitH, viewportW, viewportH)
                                                        }
                                                        previewZoom = if (nextZoom <= 1.01f) 1f else nextZoom
                                                        previewPan = nextPan
                                                        event.changes.forEach { if (it.pressed) it.consume() }
                                                    }
                                                } while (event.changes.any { it.pressed })
                                                if (previewZoom < 1.03f) {
                                                    previewZoom = 1f
                                                    previewPan = Offset.Zero
                                                }
                                            }
                                        }
                                        .pointerInput(fitW, fitH, viewportW, viewportH, busy) {
                                            if (busy) return@pointerInput
                                            detectTapGestures(
                                                onDoubleTap = { tapOffset ->
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    if (previewZoom > 1.05f) {
                                                        animatePreviewZoom(1f, Offset.Zero)
                                                    } else {
                                                        val targetZoom = 2.5f
                                                        val c = tapOffset - Offset(viewportW / 2f, viewportH / 2f)
                                                        val targetPan = clampPreviewPan(
                                                            -c * (targetZoom - 1f),
                                                            targetZoom,
                                                            fitW,
                                                            fitH,
                                                            viewportW,
                                                            viewportH
                                                        )
                                                        animatePreviewZoom(targetZoom, targetPan)
                                                    }
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color.Transparent,
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                                        modifier = Modifier
                                            .size(previewW, previewH)
                                            .graphicsLayer {
                                                scaleX = previewZoom
                                                scaleY = previewZoom
                                                translationX = previewPan.x
                                                translationY = previewPan.y
                                                transformOrigin = TransformOrigin.Center
                                            }
                                    ) {
                                        Image(
                                            bitmap = pImg,
                                            contentDescription = "Cropped postcard preview",
                                            contentScale = ContentScale.FillBounds,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            } else {
                                CircularProgressIndicator(color = editorMint)
                            }
                            if (renderingPreview && pImg != null) {
                                CircularProgressIndicator(
                                    Modifier.size(28.dp),
                                    color = editorMint,
                                    strokeWidth = 2.5.dp
                                )
                            }
                        }
                    } else {
                        BoxWithConstraints(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = 22.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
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
                                // Base photo (sharp corners match the EvenOdd crop mask exactly without clipping corner pixels)
                                Image(
                                    bitmap = img,
                                    contentDescription = "Postcard crop source",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .offset { IntOffset(imgLeft.roundToInt(), imgTop.roundToInt()) }
                                        .size(with(density) { imgW.toDp() }, with(density) { imgH.toDp() })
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

                                // Finger-tracking magnifier loupe hovering cleanly near the active corner
                                val loupeSize = 108.dp
                                val loupeSizePx = with(density) { loupeSize.toPx() }
                                val loupeR = loupeSizePx * 0.5f
                                val edgePadPx = with(density) { 4.dp.toPx() }
                                val aboveOffsetPx = loupeR + with(density) { 36.dp.toPx() }
                                val sideOffsetPx = loupeR + with(density) { 42.dp.toPx() }
                                val activePt = if (activeCorner in 0..3) points[activeCorner] else null
                                val cornerScreenX = activePt?.let { imageRect.left + it.x * imageRect.width } ?: (maxW * 0.5f)
                                val cornerScreenY = activePt?.let { imageRect.top + it.y * imageRect.height } ?: (maxH * 0.5f)
                                val fitsAbove = cornerScreenY - aboveOffsetPx - loupeR >= edgePadPx
                                val targetRelDx = when {
                                    fitsAbove -> 0f
                                    cornerScreenX < maxW * 0.5f -> sideOffsetPx
                                    else -> -sideOffsetPx
                                }
                                val targetRelDy = if (fitsAbove) -aboveOffsetPx else with(density) { 12.dp.toPx() }
                                val relDx by animateFloatAsState(
                                    targetValue = targetRelDx,
                                    animationSpec = spring(dampingRatio = 0.84f, stiffness = 620f),
                                    label = "loupeRelDx"
                                )
                                val relDy by animateFloatAsState(
                                    targetValue = targetRelDy,
                                    animationSpec = spring(dampingRatio = 0.84f, stiffness = 620f),
                                    label = "loupeRelDy"
                                )

                                if (activeCorner in 0..3 && activePt != null) {
                                    val centerX = (cornerScreenX + relDx).coerceIn(loupeR + edgePadPx, (maxW - loupeR - edgePadPx).coerceAtLeast(loupeR + edgePadPx))
                                    val centerY = (cornerScreenY + relDy).coerceIn(loupeR + edgePadPx, (maxH - loupeR - edgePadPx).coerceAtLeast(loupeR + edgePadPx))
                                    val loupeLeft = (centerX - loupeR).roundToInt()
                                    val loupeTop = (centerY - loupeR).roundToInt()
                                    Box(
                                        Modifier
                                            .offset { IntOffset(loupeLeft, loupeTop) }
                                            .size(loupeSize)
                                            .clip(CircleShape)
                                            .background(Color.Black)
                                            .border(1.5.dp, editorMint.copy(alpha = 0.92f), CircleShape)
                                    ) {
                                        Canvas(Modifier.fillMaxSize()) {
                                            val srcW = img.width
                                            val srcH = img.height
                                            val px = activePt.x * srcW
                                            val py = activePt.y * srcH
                                            val span = (min(srcW, srcH) * 0.15f).roundToInt().coerceAtLeast(44)
                                            val half = span / 2
                                            val srcLeft = (px.roundToInt() - half).coerceIn(0, (srcW - span).coerceAtLeast(0))
                                            val srcTop = (py.roundToInt() - half).coerceIn(0, (srcH - span).coerceAtLeast(0))
                                            val actualW = span.coerceAtMost(srcW - srcLeft).coerceAtLeast(1)
                                            val actualH = span.coerceAtMost(srcH - srcTop).coerceAtLeast(1)
                                            drawImage(
                                                image = img,
                                                srcOffset = IntOffset(srcLeft, srcTop),
                                                srcSize = IntSize(actualW, actualH),
                                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                                            )

                                            fun toLoupe(p: PointF) = Offset(
                                                ((p.x * srcW - srcLeft) / actualW.toFloat()) * size.width,
                                                ((p.y * srcH - srcTop) / actualH.toFloat()) * size.height
                                            )
                                            val loupePts = points.map(::toLoupe)
                                            val loupeQuad = Path().apply {
                                                moveTo(loupePts[0].x, loupePts[0].y)
                                                lineTo(loupePts[1].x, loupePts[1].y)
                                                lineTo(loupePts[2].x, loupePts[2].y)
                                                lineTo(loupePts[3].x, loupePts[3].y)
                                                close()
                                            }
                                            // Subtle dim outside the crop boundary right inside the loupe
                                            val loupeMask = Path().apply {
                                                fillType = PathFillType.EvenOdd
                                                addRect(Rect(0f, 0f, size.width, size.height))
                                                addPath(loupeQuad)
                                            }
                                            drawPath(loupeMask, Color.Black.copy(alpha = 0.34f))

                                            // Draw the magnified connecting crop edges meeting at the active corner
                                            val corner = loupePts[activeCorner]
                                            val prevCorner = loupePts[(activeCorner + 3) % 4]
                                            val nextCorner = loupePts[(activeCorner + 1) % 4]
                                            val edgeHaloW = 1.7.dp.toPx()
                                            val edgeLineW = 0.9.dp.toPx()
                                            val halo = Color.Black.copy(alpha = 0.48f)
                                            drawLine(halo, prevCorner, corner, edgeHaloW, StrokeCap.Round)
                                            drawLine(halo, corner, nextCorner, edgeHaloW, StrokeCap.Round)
                                            drawLine(editorMint, prevCorner, corner, edgeLineW, StrokeCap.Round)
                                            drawLine(editorMint, corner, nextCorner, edgeLineW, StrokeCap.Round)

                                            // Ultra-fine white optical crosshair with an unobstructed center window around the corner
                                            val cx = corner.x
                                            val cy = corner.y
                                            val arm = 15.dp.toPx()
                                            val gap = 5.dp.toPx()
                                            val tickHaloW = 1.25.dp.toPx()
                                            val tickLineW = 0.65.dp.toPx()
                                            val tickColor = Color.White.copy(alpha = 0.85f)
                                            val arms = listOf(
                                                Offset(cx - arm, cy) to Offset(cx - gap, cy),
                                                Offset(cx + gap, cy) to Offset(cx + arm, cy),
                                                Offset(cx, cy - arm) to Offset(cx, cy - gap),
                                                Offset(cx, cy + gap) to Offset(cx, cy + arm)
                                            )
                                            for ((start, end) in arms) {
                                                drawLine(halo, start, end, tickHaloW, StrokeCap.Round)
                                                drawLine(tickColor, start, end, tickLineW, StrokeCap.Round)
                                            }
                                            drawCircle(halo, 1.7.dp.toPx(), corner)
                                            drawCircle(Color.White, 1.05.dp.toPx(), corner)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compact Ratio | Filter strip switcher
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .padding(top = 2.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                CropToolTab.RATIO to "Ratio",
                CropToolTab.FILTER to "Filter · ${selectedFilter.label}"
            ).forEach { (tab, label) ->
                val active = toolTab == tab
                Surface(
                    onClick = {
                        if (!busy && toolTab != tab) {
                            toolTab = tab
                            if (tab == CropToolTab.FILTER && !previewMode) previewMode = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    shape = CircleShape,
                    color = if (active) editorMint.copy(alpha = 0.18f) else Color.Transparent,
                    border = BorderStroke(
                        1.dp,
                        if (active) editorMint.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.16f)
                    )
                ) {
                    Row(
                        Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (tab == CropToolTab.FILTER) {
                            CompositionLocalProvider(
                                LocalContentColor provides (if (active) editorMint else Color.White.copy(alpha = 0.75f))
                            ) {
                                FilterMagicIcon(Modifier.size(13.dp))
                            }
                        }
                        Text(
                            label,
                            color = if (active) editorMint else Color.White.copy(alpha = 0.78f),
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(visible = toolTab == CropToolTab.RATIO && canFlipRatioOrientation) {
                Surface(
                    onClick = {
                        if (!busy) {
                            if (aspectPreset == AspectPreset.CUSTOM && customRatio != null) {
                                customRatio = 1.0 / customRatio!!
                                val tmp = customWidthDraft
                                customWidthDraft = customHeightDraft
                                customHeightDraft = tmp
                                customRatioTag = "${customWidthDraft.trim()}×${customHeightDraft.trim()}"
                            } else {
                                swapRatioOrientation = !swapRatioOrientation
                            }
                            if (!previewMode) previewMode = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    shape = CircleShape,
                    color = editorSurface,
                    border = BorderStroke(1.dp, editorMint.copy(alpha = 0.45f)),
                    modifier = Modifier.semantics { contentDescription = "Swap ratio orientation" }
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        CompositionLocalProvider(LocalContentColor provides editorMint) {
                            SwapIcon(Modifier.size(13.dp))
                        }
                        Text(
                            if (wantLandscapeRatio) "Landscape" else "Portrait",
                            color = editorMint,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Scrollable Aspect Ratio presets OR live-thumbnail Filter picker
        AnimatedContent(
            targetState = toolTab,
            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(110)) },
            label = "cropToolStrip"
        ) { activeTab ->
            if (activeTab == CropToolTab.RATIO) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(AspectPreset.entries, key = { it.name }) { preset ->
                        val selected = aspectPreset == preset
                        val title = if (preset == AspectPreset.AUTO && alreadyCropped && isFullAutoQuad) "Original" else preset.label
                        val subtext = when (preset) {
                            AspectPreset.AUTO -> if (alreadyCropped && isFullAutoQuad) "Keep" else autoMatchedPreset?.label ?: preset.detail
                            AspectPreset.CUSTOM -> customRatioTag.ifBlank { preset.detail }
                            else -> presetDetailLabel(preset, if (selected) wantLandscapeRatio else isNaturallyLandscape)
                        }
                        Surface(
                            onClick = {
                                if (!busy) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    when {
                                        preset == AspectPreset.CUSTOM -> {
                                            if (customRatio == null) {
                                                customWidthDraft = if (isNaturallyLandscape) "148" else "100"
                                                customHeightDraft = if (isNaturallyLandscape) "100" else "148"
                                            }
                                            showCustomRatioDialog = true
                                        }
                                        preset == AspectPreset.AUTO -> {
                                            aspectPreset = AspectPreset.AUTO
                                            swapRatioOrientation = false
                                        }
                                        selected && preset != AspectPreset.SQUARE -> {
                                            swapRatioOrientation = !swapRatioOrientation
                                            if (!previewMode) previewMode = true
                                        }
                                        else -> {
                                            aspectPreset = preset
                                            swapRatioOrientation = false
                                            if (!previewMode) previewMode = true
                                        }
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) editorMint.copy(alpha = 0.18f) else editorSurface,
                            border = BorderStroke(
                                1.dp,
                                if (selected) editorMint else Color.White.copy(alpha = 0.16f)
                            )
                        ) {
                            Column(
                                Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    title,
                                    color = if (selected) editorMint else Color.White.copy(alpha = 0.92f),
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                )
                                Text(
                                    subtext,
                                    color = if (selected) editorMint.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.55f),
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(PhotoFilter.entries, key = { it.name }) { filter ->
                        val selected = selectedFilter == filter
                        val thumb = filterThumbImages[filter]
                        Surface(
                            onClick = {
                                if (!busy) {
                                    selectedFilter = filter
                                    if (!previewMode) previewMode = true
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) editorMint.copy(alpha = 0.16f) else editorSurface,
                            border = BorderStroke(
                                if (selected) 1.5.dp else 1.dp,
                                if (selected) editorMint else Color.White.copy(alpha = 0.16f)
                            )
                        ) {
                            Column(
                                Modifier.width(64.dp).padding(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.Black.copy(alpha = 0.45f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb,
                                            contentDescription = filter.label,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Text(
                                    filter.label,
                                    color = if (selected) editorMint else Color.White.copy(alpha = 0.88f),
                                    fontSize = 10.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom toolbar: Auto corners / Full (or Edit corners in preview) / Apply
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (previewMode) {
                OutlinedButton(
                    onClick = { previewMode = false },
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                ) { Text("Edit corners", fontSize = 12.sp) }
                AnimatedVisibility(
                    visible = previewZoom > 1.05f,
                    enter = fadeIn(tween(150)) + scaleIn(tween(170), initialScale = 0.85f),
                    exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.85f)
                ) {
                    Surface(
                        onClick = {
                            if (!busy) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                animatePreviewZoom(1f, Offset.Zero)
                            }
                        },
                        shape = CircleShape,
                        color = editorSurface,
                        border = BorderStroke(1.dp, editorMint.copy(alpha = 0.48f)),
                        modifier = Modifier
                            .size(38.dp)
                            .semantics { contentDescription = "Reset zoom" }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            CompositionLocalProvider(LocalContentColor provides editorMint) {
                                FitScreenIcon(Modifier.size(18.dp))
                            }
                        }
                    }
                }
            } else {
                val autoPts = baseAutoPoints
                if (autoPts != null) {
                    OutlinedButton(
                        onClick = {
                            points = autoPts
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                    ) { Text("Auto corners", fontSize = 12.sp) }
                }
                OutlinedButton(
                    onClick = {
                        points = fullFrameQuad.points
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                ) { Text("Full", fontSize = 12.sp) }
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    onApply(
                        PhotoEditSpec(
                            quad = Quad(points),
                            rotationSteps = rotationSteps,
                            forcedRatio = selectedRatio,
                            preserveForcedOrientation = selectedRatio != null,
                            filter = selectedFilter
                        )
                    )
                },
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
                Text(
                    if (busy) (if (applyLabel == "Apply") "Cropping…" else "Saving…") else applyLabel,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
    }

    if (showCustomRatioDialog) {
        val wVal = customWidthDraft.trim().toDoubleOrNull()
        val hVal = customHeightDraft.trim().toDoubleOrNull()
        val computedRatio = if (wVal != null && hVal != null && wVal > 0.0 && hVal > 0.0) {
            val r = wVal / hVal
            r.takeIf { it in 0.2..5.0 }
        } else null
        AlertDialog(
            onDismissRequest = { showCustomRatioDialog = false },
            title = { Text("Custom aspect ratio") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Enter width × height (mm, inches, or ratio). Example: 148 × 100 for landscape, 100 × 148 for portrait.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = customWidthDraft,
                            onValueChange = { if (it.length <= 8) customWidthDraft = it },
                            label = { Text("Width") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        Text("×", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = customHeightDraft,
                            onValueChange = { if (it.length <= 8) customHeightDraft = it },
                            label = { Text("Height") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomRatioDialog = false }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    enabled = computedRatio != null,
                    onClick = {
                        val ratio = computedRatio ?: return@TextButton
                        customRatio = ratio
                        customRatioTag = "${customWidthDraft.trim()}×${customHeightDraft.trim()}"
                        aspectPreset = AspectPreset.CUSTOM
                        swapRatioOrientation = false
                        if (!previewMode) previewMode = true
                        showCustomRatioDialog = false
                    }
                ) { Text("Set") }
            }
        )
    }
}
