package app.postsnap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import java.io.File
import java.util.Locale
import kotlin.math.*

private val ink = Color(0xe615201f)
private val mint = Color(0xff81ffdb)
private val gold = Color(0xffffda80)
private val sky = Color(0xff9ddaff)
private val danger = Color(0xffff6b6b)

private data class Shot(
    val target: Target,
    val image: Bitmap,
    val preview: Bitmap = image,
    val source: Bitmap? = null,
    val cropQuad: Quad = fullFrameQuad,
    val filter: PhotoFilter = PhotoFilter.DEFAULT,
    val optics: CameraOptics? = null
)
private sealed interface ReviewKind {
    data class Duplicate(val matchedBack: Boolean) : ReviewKind
    data class DuplicateForTrayBack(val armed: StagedCard, val matchedBack: Boolean) : ReviewKind
    data class DuplicateForExistingBack(val pairTarget: Card, val matchedBack: Boolean) : ReviewKind
}

private data class Review(val shot: Shot, val card: Card, val kind: ReviewKind)
private data class StagedCard(
    val id: Long,
    val trackId: Long,
    val file: File,
    val aspect: Float,
    val signature: Signature,
    val preview: Bitmap,
    val flipped: Boolean = false,
    val sourceFile: File? = null,
    val cropQuad: Quad = fullFrameQuad,
    val autoQuad: Quad? = null,
    val rotationSteps: Int = 0,
    val needsCropHint: Boolean = false,
    val filter: PhotoFilter = PhotoFilter.DEFAULT,
    val optics: CameraOptics? = null
) {
    fun toSide() = StagedSide(file, aspect, signature, preview)
}

private sealed interface TrayUndo {
    data class Staged(val stagedId: Long) : TrayUndo
    data class StagedBatch(val stagedIds: List<Long>) : TrayUndo
    data class AutoPaired(val albumCardId: Long, val front: StagedCard, val backTrackId: Long) : TrayUndo
    data class Merged(val albumCardId: Long, val front: StagedCard, val back: StagedCard) : TrayUndo
    data class SentToAlbum(val albumCardId: Long, val card: StagedCard) : TrayUndo
    data class SentBatch(val items: List<Pair<Long, StagedCard>>) : TrayUndo
    data class PairedExisting(val albumCardId: Long, val backFile: String, val trackId: Long) : TrayUndo
}

private sealed interface DirectCropTask {
    val sourceFile: File
    val initialQuad: Quad
    val autoQuad: Quad?
    val optics: CameraOptics?
    val cleanupSources: List<ImportedSource>
    val tempFiles: List<File>
    val applyLabel: String

    data class AttachBack(
        override val sourceFile: File,
        override val initialQuad: Quad,
        override val autoQuad: Quad?,
        override val optics: CameraOptics? = null,
        override val cleanupSources: List<ImportedSource> = emptyList(),
        override val tempFiles: List<File> = emptyList(),
        val armed: StagedCard
    ) : DirectCropTask {
        override val applyLabel: String get() = "Save back"
    }

    data class PairExisting(
        override val sourceFile: File,
        override val initialQuad: Quad,
        override val autoQuad: Quad?,
        override val optics: CameraOptics? = null,
        override val cleanupSources: List<ImportedSource> = emptyList(),
        override val tempFiles: List<File> = emptyList(),
        val card: Card,
        val trackId: Long? = null
    ) : DirectCropTask {
        override val applyLabel: String get() = "Save back"
    }

    data class RetakeCard(
        override val sourceFile: File,
        override val initialQuad: Quad,
        override val autoQuad: Quad?,
        override val optics: CameraOptics? = null,
        override val cleanupSources: List<ImportedSource> = emptyList(),
        override val tempFiles: List<File> = emptyList(),
        val request: Retake,
        val original: Card
    ) : DirectCropTask {
        override val applyLabel: String get() = "Replace ${request.label}"
    }
}

private enum class DropZone { NONE, ALBUM, TRASH, MERGE }

private data class QuadFlash(val id: Long, val quad: Quad, val color: Color = mint)
private data class StatusToast(val id: Long, val text: String, val accent: Color = mint)

private sealed interface CardMotion {
    val id: Long

    data class Fly(
        override val id: Long,
        val preview: Bitmap,
        val start: Rect,
        val end: Rect,
        val arcLiftPx: Float = 0f,
        val durationMs: Int = 320,
        val delayMs: Int = 0,
        val startScale: Float = 1f,
        val endScale: Float = 1f,
        val startRotation: Float = 0f,
        val endRotation: Float = 0f,
        val fadeOutEnd: Boolean = false,
        val borderColor: Color = Color.White,
        val useSpring: Boolean = false,
        val targetCardId: Long? = null,
        val triggersAlbumPulse: Boolean = false,
        val triggersTrashPulse: Boolean = false
    ) : CardMotion

    data class PairAndFly(
        override val id: Long,
        val frontPreview: Bitmap,
        val backPreview: Bitmap,
        val backStart: Rect,
        val mergeSpot: Rect,
        val albumTarget: Rect,
        val leg1Ms: Int = 230,
        val holdMs: Int = 150,
        val leg2Ms: Int = 340
    ) : CardMotion
}

private class Readout(val signature: Signature, val text: String) {
    val label = contactsIn(text).firstOrNull()
        ?: text.lineSequence().firstOrNull { it.trim().length >= 3 }.orEmpty().take(60)
}

private fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun scalePreview(bitmap: Bitmap, maxSide: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxSide) return bitmap
    val ratio = maxSide.toFloat() / longest
    return Bitmap.createScaledBitmap(
        bitmap,
        (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
        (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
        true
    )
}

@Composable
fun Scanner(album: Album, cards: List<Card>) {
    fun leave() {
        when {
            album.retake != null -> album.finishRetake(false)
            album.pairing != null -> album.finishPair(false)
            else -> album.closeScanner()
        }
    }
    BackHandler { leave() }
    CameraGate(::leave) {
        FullScreenPreview()
        val context = LocalContext.current
        val main = remember { ContextCompat.getMainExecutor(context) }
        var error by remember { mutableStateOf(false) }
        var frame by remember { mutableStateOf(Frame()) }
        var controls by remember { mutableStateOf<CameraControls?>(null) }
        val analyzer = remember {
            FrameAnalyzer({ next -> main.execute { frame = next; controls?.meter(next); error = false } }, { main.execute { error = true } })
        }
        DisposableEffect(analyzer) { onDispose { analyzer.close() } }
        var torch by remember { mutableStateOf(false) }
        fun toggle(on: Boolean) {
            val current = controls?.camera ?: return
            controls?.resetColors()
            val result = current.cameraControl.enableTorch(on)
            torch = on
            result.addListener({
                if (current == controls?.camera && torch == on && runCatching { result.get() }.isFailure) {
                    torch = false
                    if (on) album.message("Couldn't turn on the flash")
                }
            }, main)
        }
        LaunchedEffect(Unit) {
            while (true) {
                delay(250)
                if (frame.targets.isNotEmpty() && SystemClock.elapsedRealtime() - frame.time > 550) frame = Frame()
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            CameraStream(analyzer, { controls = it }, { error = true }, {
                if (torch) toggle(false)
                frame = Frame()
            })
            key(album.retake) {
                ScanSurface(album, cards, frame.targets, analyzer::take, ::leave,
                    controls?.camera?.cameraInfo?.hasFlashUnit() == true, torch, { toggle(!torch) }, error, controls,
                    ownsBitmaps = true,
                    captureCard = { selected ->
                        val target = analyzer.latest(selected)
                        val camera = controls?.capture
                        when {
                            target == null -> null
                            camera == null -> withContext(Dispatchers.Default) { analyzer.takeWithSource(target, 1280) }
                            else -> camera.readOnce { Vision.selectedCapture(it, target, analyzer.optics) }
                                ?: withContext(Dispatchers.Default) {
                                    analyzer.latest(selected)?.takeIf { it.hits >= 4 }?.let { analyzer.takeWithSource(it, 1280) }
                                }
                        }
                    })
            }
        }
    }
}

@Composable
internal fun ScanSurface(
    album: Album, cards: List<Card>, targets: List<Target>, take: (Target, Int) -> Bitmap?,
    leave: () -> Unit, hasFlash: Boolean = false, torch: Boolean = false,
    toggleFlash: () -> Unit = {}, error: Boolean = false, controls: CameraControls? = null,
    ownsBitmaps: Boolean = false,
    capture: suspend (Target) -> Bitmap? = { take(it, 1280) },
    captureCard: suspend (Target) -> CapturedCard? = { target ->
        capture(target)?.let { CapturedCard(it, it, fullFrameQuad) }
    }
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val trayListState = rememberLazyListState()

    var nextTrayId by remember { mutableLongStateOf(1L) }
    var nextEffectId by remember { mutableLongStateOf(1L) }
    val tray = remember { mutableStateListOf<StagedCard>() }
    val undoStack = remember { mutableStateListOf<TrayUndo>() }

    // Photo import & interactive 4-corner crop fine-tuning state
    var importing by remember { mutableStateOf(false) }
    var croppingCard by remember { mutableStateOf<StagedCard?>(null) }
    var lastCroppingCard by remember { mutableStateOf<StagedCard?>(null) }
    var directCropTask by remember { mutableStateOf<DirectCropTask?>(null) }
    var lastDirectCropTask by remember { mutableStateOf<DirectCropTask?>(null) }
    var lastCropWasDirect by remember { mutableStateOf(false) }
    if (croppingCard != null) {
        lastCroppingCard = croppingCard
        lastCropWasDirect = false
    }
    if (directCropTask != null) {
        lastDirectCropTask = directCropTask
        lastCropWasDirect = true
    }
    var applyingCrop by remember { mutableStateOf(false) }
    fun cleanupDirectCropTask(task: DirectCropTask, keepFiles: Set<File> = emptySet()) {
        album.run {
            if (task.cleanupSources.isNotEmpty()) {
                cleanupUnusedImportFiles(task.cleanupSources, album.shelf, keepFiles)
            }
            for (temp in task.tempFiles) {
                if (temp !in keepFiles) runCatching { album.shelf.discardStaged(temp) }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            directCropTask?.let { pending -> cleanupDirectCropTask(pending) }
        }
    }

    // Visual motion state (non-blocking overlays & pulses)
    val quadFlashes = remember { mutableStateListOf<QuadFlash>() }
    val motions = remember { mutableStateListOf<CardMotion>() }
    val hiddenCardIds = remember { mutableStateMapOf<Long, Int>() }
    var albumPulseCount by remember { mutableIntStateOf(0) }
    var trashPulseCount by remember { mutableIntStateOf(0) }
    var statusToast by remember { mutableStateOf<StatusToast?>(null) }

    var acquiring by remember { mutableStateOf(false) }
    var busyCommit by remember { mutableStateOf(false) }
    val busy = remember { mutableStateMapOf<Long, Boolean>() }
    val stagedTracks = remember { mutableStateMapOf<Long, Long>() }
    val saved = remember { mutableStateMapOf<Long, Long>() }
    val used = remember { mutableStateMapOf<Long, Long>() }
    val previews = remember { mutableStateMapOf<Long, Readout>() }
    val matcher = remember(album.shelf) { LibraryMatcher(album.shelf) }
    var matches by remember { mutableStateOf<Map<Long, LibraryMatch>>(emptyMap()) }
    var review by remember { mutableStateOf<Review?>(null) }
    var replacing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var focusAt by remember(controls) { mutableStateOf<Offset?>(null) }
    var focused by remember(controls) { mutableStateOf(false) }
    var focusId by remember { mutableIntStateOf(0) }
    var pinchingZoom by remember { mutableStateOf(false) }
    var zoomHudTick by remember { mutableIntStateOf(0) }
    var zoomHudActive by remember { mutableStateOf(false) }
    LaunchedEffect(focusId) { delay(1600); focusAt = null }
    LaunchedEffect(pinchingZoom, zoomHudTick) {
        if (pinchingZoom) {
            zoomHudActive = true
        } else if (zoomHudTick > 0) {
            zoomHudActive = true
            delay(1200)
            zoomHudActive = false
        }
    }
    LaunchedEffect(statusToast?.id) {
        if (statusToast != null) {
            delay(1800)
            statusToast = null
        }
    }

    // Root-coordinate anchors for drag-and-drop & flying card choreography
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var viewfinderBounds by remember { mutableStateOf<Rect?>(null) }
    var trayRowBounds by remember { mutableStateOf<Rect?>(null) }
    val cardBounds = remember { mutableStateMapOf<Long, Rect>() }
    var albumBounds by remember { mutableStateOf<Rect?>(null) }
    var trashBounds by remember { mutableStateOf<Rect?>(null) }
    var importButtonBounds by remember { mutableStateOf<Rect?>(null) }

    // Active drag state
    var draggingCard by remember { mutableStateOf<StagedCard?>(null) }
    var dragPointer by remember { mutableStateOf(Offset.Zero) }
    var dragGrabOffset by remember { mutableStateOf(Offset.Zero) }
    var dragTiltTarget by remember { mutableFloatStateOf(0f) }
    var lastHoveredZone by remember { mutableStateOf(DropZone.NONE) }
    var lastHoveredMerge by remember { mutableStateOf<Long?>(null) }

    // Smoothly level out drag tilt when finger pauses
    LaunchedEffect(dragPointer, draggingCard != null) {
        if (draggingCard != null && abs(dragTiltTarget) > 0.2f) {
            delay(85)
            dragTiltTarget = 0f
        }
    }

    val request = album.retake
    val original = cards.firstOrNull { it.id == request?.cardId }
    val previous = if (request?.back == true) original?.back else original?.front
    val existingPairing = if (request == null) cards.firstOrNull { it.id == album.pairing } else null
    val armedTrayCard = if (request == null && existingPairing == null) tray.firstOrNull { it.flipped } else null

    val ids = targets.map { it.id }
    val latest by rememberUpdatedState(targets)
    val latestPairing by rememberUpdatedState(existingPairing)
    val latestArmed by rememberUpdatedState(armedTrayCard)

    fun showToast(text: String, accent: Color = mint) {
        statusToast = StatusToast(nextEffectId++, text, accent)
    }

    fun hideCardTemporarily(cardId: Long) {
        hiddenCardIds[cardId] = (hiddenCardIds[cardId] ?: 0) + 1
    }

    fun revealCard(cardId: Long) {
        val count = (hiddenCardIds[cardId] ?: 0) - 1
        if (count <= 0) hiddenCardIds.remove(cardId) else hiddenCardIds[cardId] = count
    }

    fun quadRectInRoot(quad: Quad): Rect? {
        val vf = viewfinderBounds ?: return null
        return Rect(
            left = vf.left + quad.left * vf.width,
            top = vf.top + quad.top * vf.height,
            right = vf.left + quad.right * vf.width,
            bottom = vf.top + quad.bottom * vf.height
        )
    }

    fun expectedTraySlotRect(aspect: Float): Rect? {
        val rootRect = rootCoords?.boundsInRoot() ?: return null
        val cardH = with(density) { 76.dp.toPx() }
        val cardW = with(density) { (76f * aspect).coerceIn(54f, 112f).dp.toPx() }
        val row = trayRowBounds
        val cx = if (row != null) {
            val rightmost = cardBounds.values.maxByOrNull { it.right }
            if (rightmost != null) (rightmost.right + cardW / 2f + with(density) { 10.dp.toPx() }).coerceAtMost(row.right - cardW / 2f)
            else row.center.x
        } else {
            rootRect.center.x
        }
        val cy = row?.center?.y ?: (rootRect.bottom - with(density) { 132.dp.toPx() })
        return Rect(cx - cardW / 2f, cy - cardH / 2f, cx + cardW / 2f, cy + cardH / 2f)
    }

    fun launchMotion(motion: CardMotion) {
        if (motion is CardMotion.Fly && motion.targetCardId != null) {
            hideCardTemporarily(motion.targetCardId)
        }
        motions += motion
    }

    fun activeMatch(id: Long): LibraryMatch? =
        if (id in saved || id in used || id in stagedTracks) null else matches[id]

    LaunchedEffect(cards, request) {
        if (request != null) {
            matches = emptyMap()
            return@LaunchedEffect
        }
        snapshotFlow { previews.toMap() to (saved.keys.toSet() + used.keys.toSet() + stagedTracks.keys.toSet()) }
            .collectLatest { (snapshot, excluded) ->
                val confirmed = mutableMapOf<Long, LibraryMatch>()
                for ((id, probe) in snapshot) {
                    if (id in excluded) continue
                    matcher.find(probe.signature, cards) { probe.text }?.let { confirmed[id] = it }
                }
                matches = confirmed
            }
    }
    LaunchedEffect(ids) {
        val activeIds = ids.toSet()
        previews.keys.retainAll(activeIds)
        saved.keys.retainAll(activeIds)
        used.keys.retainAll(activeIds)
        stagedTracks.keys.retainAll(activeIds)
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(230)
            val target = latest.firstOrNull { it.id !in previews && it.hits >= 4 } ?: continue
            val preview = withContext(Dispatchers.Default) { take(target, 660) } ?: continue
            val text = try {
                runCatching { album.reader.preview(preview) }.getOrDefault("")
            } finally {
                if (ownsBitmaps) preview.recycle()
            }
            if (latest.any { it.id == target.id && it.signature.sameTrack(target.signature) }) {
                previews[target.id] = Readout(target.signature, text)
            }
        }
    }
    LaunchedEffect(tray.size) {
        if (tray.isNotEmpty()) {
            delay(30)
            trayListState.animateScrollToItem(tray.lastIndex)
        }
    }

    fun releaseShot(shot: Shot) {
        if (ownsBitmaps && shot.image !== shot.preview && !shot.image.isRecycled) {
            shot.image.recycle()
        }
        if (ownsBitmaps && shot.source != null && shot.source !== shot.image && shot.source !== shot.preview && !shot.source.isRecycled) {
            shot.source.recycle()
        }
    }

    fun flipTrayCard(cardId: Long) {
        val idx = tray.indexOfFirst { it.id == cardId }
        if (idx < 0) return
        val nextFlipped = !tray[idx].flipped
        for (i in tray.indices) {
            val item = tray[i]
            val targetState = if (i == idx) nextFlipped else false
            if (item.flipped != targetState) tray[i] = item.copy(flipped = targetState)
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    fun discardTrayCard(item: StagedCard, fromRect: Rect? = null) {
        val start = fromRect ?: cardBounds[item.id]
        val trash = trashBounds
        if (start != null && trash != null) {
            launchMotion(
                CardMotion.Fly(
                    id = nextEffectId++,
                    preview = item.preview,
                    start = start,
                    end = trash,
                    durationMs = 230,
                    startScale = if (fromRect != null) 1.12f else 1f,
                    endScale = 0.14f,
                    endRotation = -22f,
                    fadeOutEnd = true,
                    borderColor = danger,
                    triggersTrashPulse = true
                )
            )
        }
        tray.removeAll { it.id == item.id }
        cardBounds.remove(item.id)
        if (stagedTracks[item.trackId] == item.id) stagedTracks.remove(item.trackId)
        undoStack.removeAll { it is TrayUndo.Staged && it.stagedId == item.id }
        for (i in undoStack.indices.reversed()) {
            val u = undoStack[i]
            if (u is TrayUndo.StagedBatch && item.id in u.stagedIds) {
                val left = u.stagedIds - item.id
                if (left.isEmpty()) undoStack.removeAt(i) else undoStack[i] = TrayUndo.StagedBatch(left)
            }
        }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        showToast("Discarded", danger)
        album.run {
            album.shelf.discardStaged(item.file)
            val src = item.sourceFile
            if (src != null && src != item.file && tray.none { it.sourceFile == src }) {
                album.shelf.discardStaged(src)
            }
        }
    }

    fun sendToAlbum(item: StagedCard, fromRect: Rect? = null) {
        if (busyCommit) return
        busyCommit = true
        val start = fromRect ?: cardBounds[item.id]
        val end = albumBounds
        if (start != null && end != null) {
            launchMotion(
                CardMotion.Fly(
                    id = nextEffectId++,
                    preview = item.preview,
                    start = start,
                    end = end,
                    arcLiftPx = with(density) { 28.dp.toPx() },
                    durationMs = 280,
                    startScale = if (fromRect != null) 1.12f else 1f,
                    endScale = 0.85f,
                    borderColor = mint,
                    triggersAlbumPulse = true
                )
            )
        } else {
            albumPulseCount++
        }
        tray.removeAll { it.id == item.id }
        cardBounds.remove(item.id)
        if (stagedTracks[item.trackId] == item.id) stagedTracks.remove(item.trackId)
        album.run {
            try {
                val (albumId, _) = album.shelf.commitStaged(item.toSide())
                if (album.scanning) album.added += albumId
                saved[item.trackId] = albumId
                undoStack += TrayUndo.SentToAlbum(albumId, item.copy(flipped = false))
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showToast("Saved to album")
            } catch (e: Exception) {
                tray += item
                stagedTracks[item.trackId] = item.id
                throw e
            } finally {
                busyCommit = false
            }
        }
    }

    fun mergeTrayCards(frontItem: StagedCard, backItem: StagedCard, carriedRect: Rect? = null) {
        if (busyCommit || frontItem.id == backItem.id) return
        busyCommit = true
        val mergeSpot = cardBounds[frontItem.id]
        val backStart = carriedRect ?: cardBounds[backItem.id] ?: mergeSpot
        val albumTarget = albumBounds
        if (mergeSpot != null && backStart != null && albumTarget != null) {
            launchMotion(
                CardMotion.PairAndFly(
                    id = nextEffectId++,
                    frontPreview = frontItem.preview,
                    backPreview = backItem.preview,
                    backStart = backStart,
                    mergeSpot = mergeSpot,
                    albumTarget = albumTarget,
                    leg1Ms = 150,
                    holdMs = 140,
                    leg2Ms = 340
                )
            )
        } else {
            albumPulseCount++
        }
        tray.removeAll { it.id == frontItem.id || it.id == backItem.id }
        cardBounds.remove(frontItem.id)
        cardBounds.remove(backItem.id)
        if (stagedTracks[frontItem.trackId] == frontItem.id) stagedTracks.remove(frontItem.trackId)
        if (stagedTracks[backItem.trackId] == backItem.id) stagedTracks.remove(backItem.trackId)
        album.run {
            try {
                val (albumId, _) = album.shelf.commitStaged(frontItem.toSide(), backItem.toSide())
                if (album.scanning) album.added += albumId
                saved[frontItem.trackId] = albumId
                used[backItem.trackId] = albumId
                undoStack += TrayUndo.Merged(albumId, frontItem.copy(flipped = false), backItem.copy(flipped = false))
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showToast("Paired & saved to album")
            } catch (e: Exception) {
                tray += frontItem
                tray += backItem
                stagedTracks[frontItem.trackId] = frontItem.id
                stagedTracks[backItem.trackId] = backItem.id
                throw e
            } finally {
                busyCommit = false
            }
        }
    }

    fun commitAllAndLeave(exitAfter: Boolean) {
        if (busyCommit || acquiring) return
        val remaining = tray.toList()
        if (remaining.isEmpty()) {
            if (exitAfter) leave()
            return
        }
        busyCommit = true
        if (!exitAfter) {
            val end = albumBounds
            if (end != null) {
                val visible = remaining.takeLast(6)
                visible.forEachIndexed { idx, item ->
                    val start = cardBounds[item.id] ?: expectedTraySlotRect(item.aspect)
                    if (start != null) {
                        launchMotion(
                            CardMotion.Fly(
                                id = nextEffectId++,
                                preview = item.preview,
                                start = start,
                                end = end,
                                arcLiftPx = with(density) { 42.dp.toPx() },
                                durationMs = 290,
                                delayMs = idx * 45,
                                endScale = 0.85f,
                                borderColor = mint,
                                triggersAlbumPulse = idx == visible.lastIndex
                            )
                        )
                    }
                }
            } else {
                albumPulseCount++
            }
        }
        tray.clear()
        cardBounds.clear()
        stagedTracks.clear()
        album.run {
            try {
                val committed = mutableListOf<Pair<Long, StagedCard>>()
                for (item in remaining) {
                    val (albumId, _) = album.shelf.commitStaged(item.toSide())
                    if (album.scanning) album.added += albumId
                    saved[item.trackId] = albumId
                    committed += albumId to item.copy(flipped = false)
                }
                if (!exitAfter && committed.isNotEmpty()) undoStack += TrayUndo.SentBatch(committed)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (exitAfter) leave()
                else showToast("Saved ${remaining.size} postcards to album")
            } finally {
                busyCommit = false
            }
        }
    }

    fun launchReturnFromAlbum(restored: StagedCard, delayMs: Int = 0) {
        val start = albumBounds ?: return
        val end = expectedTraySlotRect(restored.aspect) ?: return
        launchMotion(
            CardMotion.Fly(
                id = nextEffectId++,
                preview = restored.preview,
                start = start,
                end = end,
                arcLiftPx = with(density) { 38.dp.toPx() },
                durationMs = 290,
                delayMs = delayMs,
                startScale = 0.72f,
                endScale = 1f,
                borderColor = gold,
                targetCardId = restored.id
            )
        )
    }

    fun undoLast() {
        if (busyCommit || acquiring || replacing) return
        val last = undoStack.lastOrNull() ?: return
        busyCommit = true
        album.run {
            try {
                when (last) {
                    is TrayUndo.Staged -> {
                        val item = tray.firstOrNull { it.id == last.stagedId }
                        if (item != null) {
                            cardBounds[item.id]?.let { slot ->
                                launchMotion(
                                    CardMotion.Fly(
                                        id = nextEffectId++,
                                        preview = item.preview,
                                        start = slot,
                                        end = slot.translate(0f, with(density) { 26.dp.toPx() }),
                                        durationMs = 190,
                                        endScale = 0.45f,
                                        fadeOutEnd = true,
                                        borderColor = gold
                                    )
                                )
                            }
                            tray.remove(item)
                            cardBounds.remove(item.id)
                            if (stagedTracks[item.trackId] == item.id) stagedTracks.remove(item.trackId)
                            album.shelf.discardStaged(item.file)
                            val src = item.sourceFile
                            if (src != null && src != item.file && tray.none { it.sourceFile == src }) {
                                album.shelf.discardStaged(src)
                            }
                        }
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Removed last card", gold)
                    }
                    is TrayUndo.StagedBatch -> {
                        val targetsToRemove = tray.filter { it.id in last.stagedIds }
                        targetsToRemove.forEachIndexed { idx, item ->
                            cardBounds[item.id]?.let { slot ->
                                launchMotion(
                                    CardMotion.Fly(
                                        id = nextEffectId++,
                                        preview = item.preview,
                                        start = slot,
                                        end = slot.translate(0f, with(density) { 26.dp.toPx() }),
                                        durationMs = 190,
                                        delayMs = idx * 25,
                                        endScale = 0.45f,
                                        fadeOutEnd = true,
                                        borderColor = gold
                                    )
                                )
                            }
                            tray.remove(item)
                            cardBounds.remove(item.id)
                            if (stagedTracks[item.trackId] == item.id) stagedTracks.remove(item.trackId)
                            album.shelf.discardStaged(item.file)
                            val src = item.sourceFile
                            if (src != null && src != item.file && tray.none { it.sourceFile == src }) {
                                album.shelf.discardStaged(src)
                            }
                        }
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Removed ${targetsToRemove.size} imported cards", gold)
                    }
                    is TrayUndo.AutoPaired -> {
                        val existing = cards.firstOrNull { it.id == last.albumCardId }
                        if (existing != null) {
                            val (frontFile, backFile) = album.shelf.uncommitToStage(existing)
                            backFile?.let { album.shelf.discardStaged(it.file) }
                            album.thumbnails.remove(album.shelf.file(existing.front, true))
                            album.added -= existing.id
                            if (saved[last.front.trackId] == existing.id) saved.remove(last.front.trackId)
                            if (used[last.backTrackId] == existing.id) used.remove(last.backTrackId)
                            for (i in tray.indices) if (tray[i].flipped) tray[i] = tray[i].copy(flipped = false)
                            val restored = last.front.copy(file = frontFile.file, aspect = frontFile.aspect, flipped = true)
                            tray += restored
                            stagedTracks[restored.trackId] = restored.id
                            launchReturnFromAlbum(restored)
                        }
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Undid back · tap new back", gold)
                    }
                    is TrayUndo.Merged -> {
                        val existing = cards.firstOrNull { it.id == last.albumCardId }
                        if (existing != null) {
                            val (frontFile, backFile) = album.shelf.uncommitToStage(existing)
                            album.thumbnails.remove(album.shelf.file(existing.front, true))
                            album.added -= existing.id
                            if (saved[last.front.trackId] == existing.id) saved.remove(last.front.trackId)
                            if (used[last.back.trackId] == existing.id) used.remove(last.back.trackId)
                            val restoredFront = last.front.copy(file = frontFile.file, aspect = frontFile.aspect, flipped = false)
                            tray += restoredFront
                            stagedTracks[restoredFront.trackId] = restoredFront.id
                            launchReturnFromAlbum(restoredFront, delayMs = 0)
                            if (backFile != null) {
                                val restoredBack = last.back.copy(file = backFile.file, aspect = backFile.aspect, flipped = false)
                                tray += restoredBack
                                stagedTracks[restoredBack.trackId] = restoredBack.id
                                launchReturnFromAlbum(restoredBack, delayMs = 55)
                            }
                        }
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Undid merge", gold)
                    }
                    is TrayUndo.SentToAlbum -> {
                        val existing = cards.firstOrNull { it.id == last.albumCardId }
                        if (existing != null) {
                            val (frontFile, _) = album.shelf.uncommitToStage(existing)
                            album.thumbnails.remove(album.shelf.file(existing.front, true))
                            album.added -= existing.id
                            if (saved[last.card.trackId] == existing.id) saved.remove(last.card.trackId)
                            val restored = last.card.copy(file = frontFile.file, aspect = frontFile.aspect, flipped = false)
                            tray += restored
                            stagedTracks[restored.trackId] = restored.id
                            launchReturnFromAlbum(restored)
                        }
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Returned card to tray", gold)
                    }
                    is TrayUndo.SentBatch -> {
                        last.items.forEachIndexed { idx, (albumCardId, card) ->
                            val existing = cards.firstOrNull { it.id == albumCardId } ?: return@forEachIndexed
                            val (frontFile, _) = album.shelf.uncommitToStage(existing)
                            album.thumbnails.remove(album.shelf.file(existing.front, true))
                            album.added -= existing.id
                            if (saved[card.trackId] == existing.id) saved.remove(card.trackId)
                            val restored = card.copy(file = frontFile.file, aspect = frontFile.aspect, flipped = false)
                            tray += restored
                            stagedTracks[restored.trackId] = restored.id
                            if (idx < 5) launchReturnFromAlbum(restored, delayMs = idx * 45)
                        }
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Returned ${last.items.size} cards to tray", gold)
                    }
                    is TrayUndo.PairedExisting -> {
                        album.shelf.undoBack(last.albumCardId, last.backFile)
                        used.remove(last.trackId)
                        undoStack.removeAt(undoStack.lastIndex)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showToast("Undid pairing", gold)
                    }
                }
            } finally {
                busyCommit = false
            }
        }
    }

    fun stageNewFront(shot: Shot) {
        val id = shot.target.id
        busy[id] = true
        val startRect = quadRectInRoot(shot.target.quad)
        album.run {
            try {
                val (stagedFile, sourceStaged) = coroutineScope {
                    val imgJob = async { album.shelf.stage(shot.image) }
                    val srcJob = if (shot.source != null && shot.source !== shot.image && !shot.source.isRecycled) {
                        async { runCatching { album.shelf.stage(shot.source).file }.getOrNull() }
                    } else null
                    imgJob.await() to srcJob?.await()
                }
                val item = StagedCard(
                    id = nextTrayId++,
                    trackId = id,
                    file = stagedFile.file,
                    aspect = stagedFile.aspect,
                    signature = shot.target.signature,
                    preview = shot.preview,
                    flipped = false,
                    sourceFile = sourceStaged,
                    cropQuad = if (sourceStaged != null) shot.cropQuad else fullFrameQuad,
                    autoQuad = if (sourceStaged != null) shot.cropQuad else null,
                    filter = shot.filter,
                    optics = if (sourceStaged != null) shot.optics else null
                )
                val endRect = expectedTraySlotRect(item.aspect)
                tray += item
                stagedTracks[id] = item.id
                undoStack += TrayUndo.Staged(item.id)
                if (startRect != null && endRect != null) {
                    launchMotion(
                        CardMotion.Fly(
                            id = nextEffectId++,
                            preview = item.preview,
                            start = startRect,
                            end = endRect,
                            arcLiftPx = with(density) { 26.dp.toPx() },
                            durationMs = 340,
                            borderColor = mint,
                            targetCardId = item.id
                        )
                    )
                }
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            } finally {
                releaseShot(shot)
                busy.remove(id)
            }
        }
    }

    fun attachBackToTrayCard(armed: StagedCard, shot: Shot) {
        val id = shot.target.id
        busy[id] = true
        busyCommit = true
        val backStart = quadRectInRoot(shot.target.quad)
        val mergeSpot = cardBounds[armed.id] ?: expectedTraySlotRect(armed.aspect)
        val albumTarget = albumBounds
        if (backStart != null && mergeSpot != null && albumTarget != null) {
            launchMotion(
                CardMotion.PairAndFly(
                    id = nextEffectId++,
                    frontPreview = armed.preview,
                    backPreview = shot.preview,
                    backStart = backStart,
                    mergeSpot = mergeSpot,
                    albumTarget = albumTarget,
                    leg1Ms = 240,
                    holdMs = 150,
                    leg2Ms = 340
                )
            )
        } else {
            albumPulseCount++
        }
        tray.removeAll { it.id == armed.id }
        cardBounds.remove(armed.id)
        if (stagedTracks[armed.trackId] == armed.id) stagedTracks.remove(armed.trackId)
        album.run {
            try {
                val backFile = album.shelf.stage(shot.image)
                val backSide = StagedSide(backFile.file, backFile.aspect, shot.target.signature, shot.preview)
                val (albumId, _) = album.shelf.commitStaged(armed.toSide(), backSide)
                if (album.scanning) album.added += albumId
                saved[armed.trackId] = albumId
                used[id] = albumId
                undoStack += TrayUndo.AutoPaired(albumId, armed.copy(flipped = true), id)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showToast("Both sides saved to album")
            } catch (e: Exception) {
                tray += armed
                stagedTracks[armed.trackId] = armed.id
                throw e
            } finally {
                releaseShot(shot)
                busy.remove(id)
                busyCommit = false
            }
        }
    }

    fun commitToExistingBack(shot: Shot, card: Card) {
        val id = shot.target.id
        busy[id] = true
        val start = quadRectInRoot(shot.target.quad)
        val end = albumBounds
        if (start != null && end != null) {
            launchMotion(
                CardMotion.Fly(
                    id = nextEffectId++,
                    preview = shot.preview,
                    start = start,
                    end = end,
                    arcLiftPx = with(density) { 28.dp.toPx() },
                    durationMs = 320,
                    borderColor = mint,
                    triggersAlbumPulse = true
                )
            )
        }
        album.run {
            try {
                val (cardId, file) = album.shelf.save(shot.image, shot.target.signature, card.id)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                used[id] = cardId
                undoStack += TrayUndo.PairedExisting(cardId, file, id)
                if (album.pairing == card.id) album.finishPair(true)
            } finally {
                releaseShot(shot)
                busy.remove(id)
            }
        }
    }

    fun attachImportedBackToArmed(armed: StagedCard, backCard: ImportedCard, allSources: List<ImportedSource>) {
        if (busyCommit) return
        busyCommit = true
        val keepFiles = setOf(backCard.staged.file)
        val mergeSpot = cardBounds[armed.id] ?: expectedTraySlotRect(armed.aspect)
        val albumTarget = albumBounds
        val backStart = importButtonBounds ?: rootCoords?.boundsInRoot()?.let {
            val w = with(density) { 84.dp.toPx() }
            val h = with(density) { 60.dp.toPx() }
            Rect(it.center.x - w / 2f, it.center.y - h / 2f, it.center.x + w / 2f, it.center.y + h / 2f)
        }
        if (backStart != null && mergeSpot != null && albumTarget != null) {
            launchMotion(
                CardMotion.PairAndFly(
                    id = nextEffectId++,
                    frontPreview = armed.preview,
                    backPreview = backCard.preview,
                    backStart = backStart,
                    mergeSpot = mergeSpot,
                    albumTarget = albumTarget,
                    leg1Ms = 240,
                    holdMs = 150,
                    leg2Ms = 340
                )
            )
        } else {
            albumPulseCount++
        }
        tray.removeAll { it.id == armed.id }
        cardBounds.remove(armed.id)
        if (stagedTracks[armed.trackId] == armed.id) stagedTracks.remove(armed.trackId)
        album.run {
            try {
                cleanupUnusedImportFiles(allSources, album.shelf, keepFiles)
                val (albumId, _) = album.shelf.commitStaged(armed.toSide(), backCard.toSide())
                if (album.scanning) album.added += albumId
                saved[armed.trackId] = albumId
                undoStack += TrayUndo.AutoPaired(albumId, armed.copy(flipped = true), -backCard.id)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showToast("Both sides saved to album")
            } catch (e: Exception) {
                tray += armed
                stagedTracks[armed.trackId] = armed.id
                throw e
            } finally {
                busyCommit = false
            }
        }
    }

    suspend fun findDuplicateForFile(signature: Signature, imageFile: File): LibraryMatch? {
        val currentCards = album.shelf.cards.value.ifEmpty { cards }
        if (currentCards.isEmpty()) return null
        return matcher.find(signature, currentCards) {
            val probe = withContext(Dispatchers.IO) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(imageFile.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                val longest = maxOf(bounds.outWidth, bounds.outHeight)
                var sample = 1
                while (longest / (sample * 2) >= 720) sample *= 2
                BitmapFactory.decodeFile(imageFile.path, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@find ""
            try {
                runCatching { album.reader.preview(probe) }.getOrDefault("")
            } finally {
                probe.recycle()
            }
        }
    }

    // Route imported photos straight into the shared Scanner staging tray (zero intermediate dialog!)
    fun stageImportedDirectly(prepared: List<ImportedSource>) {
        val chosenPairs = prepared.flatMap { source ->
            source.activeCards.map { card -> card to !source.hasCrop }
        }
        if (chosenPairs.isEmpty()) return
        val keepFiles = (chosenPairs.map { it.first.staged.file } + chosenPairs.mapNotNull { it.first.sourceFile }).toSet()
        val originStart = importButtonBounds ?: rootCoords?.boundsInRoot()?.let {
            val w = with(density) { 80.dp.toPx() }
            val h = with(density) { 58.dp.toPx() }
            Rect(it.center.x - w / 2f, it.center.y - h / 2f, it.center.x + w / 2f, it.center.y + h / 2f)
        }
        val addedIds = mutableListOf<Long>()
        var uncroppedCount = 0
        chosenPairs.forEachIndexed { idx, (card, uncropped) ->
            if (uncropped) uncroppedCount++
            val trayId = nextTrayId++
            val hasDistinctAuto = card.cropQuad != fullFrameQuad
            val item = StagedCard(
                id = trayId,
                trackId = -trayId,
                file = card.staged.file,
                aspect = card.staged.aspect,
                signature = card.signature,
                preview = card.preview,
                flipped = false,
                sourceFile = card.sourceFile,
                cropQuad = card.cropQuad,
                autoQuad = if (hasDistinctAuto) card.cropQuad else null,
                rotationSteps = card.rotationSteps,
                needsCropHint = uncropped,
                filter = card.filter
            )
            val endRect = expectedTraySlotRect(item.aspect)
            tray += item
            addedIds += item.id
            if (originStart != null && endRect != null && idx < 6) {
                launchMotion(
                    CardMotion.Fly(
                        id = nextEffectId++,
                        preview = item.preview,
                        start = originStart,
                        end = endRect,
                        arcLiftPx = with(density) { 36.dp.toPx() },
                        durationMs = 310,
                        delayMs = idx * 45,
                        startScale = 0.72f,
                        endScale = 1f,
                        borderColor = if (uncropped) gold else mint,
                        targetCardId = item.id
                    )
                )
            }
        }
        if (addedIds.size == 1) undoStack += TrayUndo.Staged(addedIds.single())
        else if (addedIds.size > 1) undoStack += TrayUndo.StagedBatch(addedIds)

        album.run { cleanupUnusedImportFiles(prepared, album.shelf, keepFiles) }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        when {
            uncroppedCount == 0 -> showToast(
                if (addedIds.size == 1) "Imported to tray" else "Imported ${addedIds.size} cards to tray"
            )
            addedIds.size == 1 -> showToast("No border found · tap card to adjust crop", gold)
            else -> showToast("Imported ${addedIds.size} · tap Crop to adjust", gold)
        }
    }

    fun handlePickedUris(uris: List<Uri>) {
        if (uris.isEmpty() || importing) return
        val req = request
        val orig = original
        val pairTarget = existingPairing
        val armed = armedTrayCard
        val normalMode = req == null && pairTarget == null && armed == null
        importing = true
        scope.launch {
            try {
                val prepared = prepareImportedUris(
                    context = context,
                    uris = uris,
                    shelf = album.shelf,
                    allowMultiple = normalMode,
                    filter = album.scanFilter
                )
                if (prepared.isEmpty()) {
                    showToast("Couldn't read selected photo", danger)
                    return@launch
                }
                when {
                    req != null && orig != null -> {
                        val src = prepared.first()
                        val detectedQuad = src.cropped.firstOrNull()?.cropQuad
                        directCropTask = DirectCropTask.RetakeCard(
                            sourceFile = src.rawSourceFile,
                            initialQuad = detectedQuad ?: fullFrameQuad,
                            autoQuad = detectedQuad,
                            cleanupSources = prepared,
                            request = req,
                            original = orig
                        )
                    }
                    pairTarget != null -> {
                        val src = prepared.first()
                        val detectedQuad = src.cropped.firstOrNull()?.cropQuad
                        directCropTask = DirectCropTask.PairExisting(
                            sourceFile = src.rawSourceFile,
                            initialQuad = detectedQuad ?: fullFrameQuad,
                            autoQuad = detectedQuad,
                            cleanupSources = prepared,
                            card = pairTarget
                        )
                    }
                    armed != null -> {
                        val src = prepared.first()
                        val stillArmed = tray.firstOrNull { it.id == armed.id }
                        if (stillArmed == null) {
                            stageImportedDirectly(prepared)
                        } else if (src.hasCrop) {
                            val chosen = src.activeCards.first()
                            val dupMatch = findDuplicateForFile(chosen.signature, chosen.staged.file)
                            if (dupMatch != null) {
                                val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(chosen.staged.file.path) }
                                album.run { cleanupUnusedImportFiles(prepared, album.shelf) }
                                if (bmp == null) {
                                    showToast("Couldn't read selected photo", danger)
                                } else {
                                    val dummyTarget = Target(-chosen.id, Detection(chosen.cropQuad, chosen.signature), 5)
                                    val shot = Shot(dummyTarget, bmp, chosen.preview, filter = chosen.filter)
                                    review = Review(shot, dupMatch.card, ReviewKind.DuplicateForTrayBack(stillArmed, dupMatch.isBack))
                                }
                            } else {
                                attachImportedBackToArmed(stillArmed, chosen, prepared)
                            }
                        } else {
                            // Auto-crop missed while attaching imported back: open 4-corner Crop Editor directly!
                            directCropTask = DirectCropTask.AttachBack(
                                sourceFile = src.rawSourceFile,
                                initialQuad = fullFrameQuad,
                                autoQuad = null,
                                cleanupSources = prepared,
                                armed = stillArmed
                            )
                        }
                    }
                    else -> stageImportedDirectly(prepared)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showToast("Couldn't import photo", danger)
            } finally {
                importing = false
            }
        }
    }

    val singlePhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) handlePickedUris(listOf(uri))
    }
    val multiPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) handlePickedUris(uris)
    }

    fun launchImportPicker() {
        if (importing || acquiring || busyCommit || replacing || review != null || draggingCard != null || croppingCard != null || directCropTask != null) return
        val singleOnly = request != null || existingPairing != null || armedTrayCard != null
        val pickerRequest = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        if (singleOnly) singlePhotoPicker.launch(pickerRequest)
        else multiPhotoPicker.launch(pickerRequest)
    }

    fun openCropEditor(item: StagedCard) {
        if (busyCommit || acquiring || importing || replacing || draggingCard != null || croppingCard != null || directCropTask != null) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        croppingCard = item
    }

    fun applyCropToTrayCard(target: StagedCard, spec: PhotoEditSpec) {
        if (applyingCrop) return
        val hasSource = target.sourceFile?.exists() == true
        val source = if (hasSource) requireNotNull(target.sourceFile) else target.file
        if (!source.exists()) {
            croppingCard = null
            showToast("Source image unavailable", danger)
            return
        }
        applyingCrop = true
        album.run {
            try {
                val result = applyPerspectiveCrop(
                    sourceFile = source,
                    quad = spec.quad,
                    rotationSteps = spec.rotationSteps,
                    shelf = album.shelf,
                    forcedRatio = spec.forcedRatio,
                    filter = spec.filter,
                    optics = if (hasSource) target.optics else null,
                    preserveForcedOrientation = spec.preserveForcedOrientation
                )
                val idx = tray.indexOfFirst { it.id == target.id }
                if (idx >= 0) {
                    val previousFile = tray[idx].file
                    val keepSource = tray[idx].sourceFile?.takeIf(File::exists) ?: source
                    tray[idx] = tray[idx].copy(
                        file = result.staged.file,
                        aspect = result.staged.aspect,
                        signature = result.signature,
                        preview = result.preview,
                        sourceFile = keepSource,
                        cropQuad = result.quad,
                        rotationSteps = result.rotationSteps,
                        needsCropHint = false,
                        filter = result.filter
                    )
                    if (previousFile != keepSource && previousFile != result.staged.file) {
                        album.shelf.discardStaged(previousFile)
                    }
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showToast("Updated crop")
                } else {
                    album.shelf.discardStaged(result.staged.file)
                }
                croppingCard = null
            } finally {
                applyingCrop = false
            }
        }
    }

    fun applyDirectCropTask(task: DirectCropTask, spec: PhotoEditSpec) {
        if (applyingCrop) return
        val sourceFile = task.sourceFile
        if (!sourceFile.exists()) {
            directCropTask = null
            cleanupDirectCropTask(task)
            showToast("Source image unavailable", danger)
            return
        }
        applyingCrop = true
        album.run {
            try {
                val result = applyPerspectiveCrop(
                    sourceFile = sourceFile,
                    quad = spec.quad,
                    rotationSteps = spec.rotationSteps,
                    shelf = album.shelf,
                    forcedRatio = spec.forcedRatio,
                    filter = spec.filter,
                    optics = task.optics,
                    preserveForcedOrientation = spec.preserveForcedOrientation
                )
                val latestCards = album.shelf.cards.value.ifEmpty { cards }
                when (task) {
                    is DirectCropTask.RetakeCard -> {
                        val currentCard = latestCards.firstOrNull { it.id == task.request.cardId }
                        val currentSide = if (task.request.back) currentCard?.back else currentCard?.front
                        if (album.retake != task.request || currentCard == null || currentSide?.file != task.request.file) {
                            album.shelf.discardStaged(result.staged.file)
                            directCropTask = null
                            cleanupDirectCropTask(task)
                            album.finishRetake(false)
                            album.message("Card changed. Please try again.")
                            return@run
                        }
                        val oldThumb = if (!task.request.back) album.shelf.file(currentCard.front, true) else null
                        val hadCorrection = currentSide.correction != null
                        album.shelf.retakeStaged(
                            task.request,
                            StagedSide(result.staged.file, result.staged.aspect, result.signature, result.preview)
                        )
                        oldThumb?.let { album.thumbnails.remove(it) }
                        directCropTask = null
                        cleanupDirectCropTask(task)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (hadCorrection) album.message("Updated ${task.request.label} · text edits kept")
                        if (album.retake == task.request) album.finishRetake(true)
                    }
                    is DirectCropTask.PairExisting -> {
                        val currentCard = latestCards.firstOrNull { it.id == task.card.id }
                        if (currentCard == null || currentCard.back != null) {
                            album.shelf.discardStaged(result.staged.file)
                            directCropTask = null
                            cleanupDirectCropTask(task)
                            if (album.pairing == task.card.id) album.finishPair(false)
                            album.message("Card changed. Please try again.")
                            return@run
                        }
                        val dupMatch = findDuplicateForFile(result.signature, result.staged.file)
                        directCropTask = null
                        if (dupMatch != null) {
                            val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(result.staged.file.path) }
                            album.shelf.discardStaged(result.staged.file)
                            cleanupDirectCropTask(task)
                            if (bmp == null) {
                                showToast("Couldn't read cropped photo", danger)
                                return@run
                            }
                            val dummyTarget = Target(task.trackId ?: -(nextEffectId++), Detection(result.quad, result.signature), 5)
                            val shot = Shot(dummyTarget, bmp, result.preview, filter = result.filter)
                            review = Review(shot, dupMatch.card, ReviewKind.DuplicateForExistingBack(currentCard, dupMatch.isBack))
                        } else {
                            val (cardId, fileName) = album.shelf.saveBackStaged(
                                currentCard.id,
                                StagedSide(result.staged.file, result.staged.aspect, result.signature, result.preview)
                            )
                            cleanupDirectCropTask(task)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val tId = task.trackId ?: -(nextEffectId++)
                            used[tId] = cardId
                            undoStack += TrayUndo.PairedExisting(cardId, fileName, tId)
                            if (album.pairing == currentCard.id) album.finishPair(true)
                        }
                    }
                    is DirectCropTask.AttachBack -> {
                        val stillArmed = tray.firstOrNull { it.id == task.armed.id }
                        if (stillArmed == null) {
                            album.shelf.discardStaged(result.staged.file)
                            directCropTask = null
                            cleanupDirectCropTask(task)
                            return@run
                        }
                        val dupMatch = findDuplicateForFile(result.signature, result.staged.file)
                        directCropTask = null
                        if (dupMatch != null) {
                            val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(result.staged.file.path) }
                            album.shelf.discardStaged(result.staged.file)
                            cleanupDirectCropTask(task)
                            if (bmp == null) {
                                showToast("Couldn't read cropped photo", danger)
                                return@run
                            }
                            val dummyTarget = Target(-(nextEffectId++), Detection(result.quad, result.signature), 5)
                            val shot = Shot(dummyTarget, bmp, result.preview, filter = result.filter)
                            review = Review(shot, dupMatch.card, ReviewKind.DuplicateForTrayBack(stillArmed, dupMatch.isBack))
                        } else {
                            val card = ImportedCard(
                                id = nextEffectId++,
                                staged = result.staged,
                                preview = result.preview,
                                signature = result.signature,
                                sourceFile = sourceFile,
                                cropQuad = result.quad,
                                rotationSteps = result.rotationSteps,
                                filter = result.filter
                            )
                            attachImportedBackToArmed(stillArmed, card, task.cleanupSources)
                            for (temp in task.tempFiles) {
                                if (temp != card.staged.file) runCatching { album.shelf.discardStaged(temp) }
                            }
                        }
                    }
                }
            } finally {
                applyingCrop = false
            }
        }
    }

    fun tap(target: Target) {
        if (review != null || replacing || choosing || acquiring || busyCommit || importing || croppingCard != null || directCropTask != null || draggingCard != null || busy[target.id] == true) return
        val selectedExisting = existingPairing
        val armed = armedTrayCard
        if (selectedExisting != null) {
            if (used.containsKey(target.id) || busy.isNotEmpty()) return
            if (saved.containsKey(target.id)) {
                showToast("Flip the postcard to its back", gold)
                return
            }
        } else if (armed != null) {
            if (used.containsKey(target.id) || busy.isNotEmpty()) return
            if (armed.trackId == target.id) {
                showToast("Flip the postcard to its back", gold)
                return
            }
        } else {
            saved[target.id]?.let { album.open(it); return }
            stagedTracks[target.id]?.let { stagedId ->
                flipTrayCard(stagedId)
                return
            }
        }
        // Immediate tactile + visual shutter flash on the tapped quad
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        quadFlashes += QuadFlash(nextEffectId++, target.quad, mint)
        val candidate = if (request != null) null else activeMatch(target.id)
        if (selectedExisting != null || request != null || candidate != null) choosing = true
        var submitted = false
        busy[target.id] = true
        acquiring = true
        scope.launch {
            try {
                val captured = captureCard(target)
                if (captured == null) {
                    album.message("Couldn't confirm the card. Tap again.")
                    return@launch
                }
                val rawCrop = captured.crop
                val sourceBmp = captured.source
                if (latestPairing?.id != selectedExisting?.id || latestArmed?.id != armed?.id) {
                    if (ownsBitmaps && !rawCrop.isRecycled) rawCrop.recycle()
                    if (ownsBitmaps && sourceBmp !== rawCrop && !sourceBmp.isRecycled) sourceBmp.recycle()
                    return@launch
                }
                // Adding a back or updating an image from Detail/Edit enters the crop & filter edit page first.
                if (request != null || selectedExisting != null) {
                    if (request != null) {
                        if (album.retake != request) {
                            if (ownsBitmaps && !rawCrop.isRecycled) rawCrop.recycle()
                            if (ownsBitmaps && sourceBmp !== rawCrop && !sourceBmp.isRecycled) sourceBmp.recycle()
                            return@launch
                        }
                        if (original == null || previous?.file != request.file) {
                            if (ownsBitmaps && !rawCrop.isRecycled) rawCrop.recycle()
                            if (ownsBitmaps && sourceBmp !== rawCrop && !sourceBmp.isRecycled) sourceBmp.recycle()
                            album.finishRetake(false)
                            album.message("Card changed. Please try again.")
                            return@launch
                        }
                    }
                    val hasDistinctSource = sourceBmp !== rawCrop && !sourceBmp.isRecycled
                    val stageBitmap = if (hasDistinctSource) sourceBmp else rawCrop
                    val stagedSource = try {
                        album.shelf.stage(stageBitmap)
                    } finally {
                        if (ownsBitmaps && !rawCrop.isRecycled) rawCrop.recycle()
                        if (ownsBitmaps && sourceBmp !== rawCrop && !sourceBmp.isRecycled) sourceBmp.recycle()
                    }
                    val initQuad = if (hasDistinctSource) captured.quad else fullFrameQuad
                    val autoQuad = if (hasDistinctSource) captured.quad else null
                    directCropTask = if (request != null) {
                        DirectCropTask.RetakeCard(
                            sourceFile = stagedSource.file,
                            initialQuad = initQuad,
                            autoQuad = autoQuad,
                            optics = captured.optics,
                            tempFiles = listOf(stagedSource.file),
                            request = request,
                            original = requireNotNull(original)
                        )
                    } else {
                        DirectCropTask.PairExisting(
                            sourceFile = stagedSource.file,
                            initialQuad = initQuad,
                            autoQuad = autoQuad,
                            optics = captured.optics,
                            tempFiles = listOf(stagedSource.file),
                            card = requireNotNull(selectedExisting),
                            trackId = target.id
                        )
                    }
                    return@launch
                }
                val match = if (cards.isEmpty()) null else {
                    val probe = withContext(Dispatchers.Default) { scalePreview(rawCrop, 720) }
                    try {
                        val signature = withContext(Dispatchers.Default) { Vision.savedSignature(probe) }
                        matcher.find(signature, cards) {
                            runCatching { album.reader.preview(probe) }.getOrDefault("")
                        }
                    } finally { if (probe !== rawCrop) probe.recycle() }
                }
                val activeFilter = album.scanFilter
                val bitmap = withContext(Dispatchers.Default) {
                    val filtered = PhotoFilters.apply(rawCrop, activeFilter)
                    if (ownsBitmaps && filtered !== rawCrop && rawCrop !== sourceBmp && !rawCrop.isRecycled) {
                        rawCrop.recycle()
                    }
                    filtered
                }
                val displayPreview = withContext(Dispatchers.Default) { scalePreview(bitmap, 480) }
                val shot = Shot(target, bitmap, displayPreview, sourceBmp, captured.quad, activeFilter, captured.optics)
                when {
                    armed != null && match != null -> review = Review(shot, match.card, ReviewKind.DuplicateForTrayBack(armed, match.isBack))
                    armed != null -> { submitted = true; attachBackToTrayCard(armed, shot) }
                    match != null -> review = Review(shot, match.card, ReviewKind.Duplicate(match.isBack))
                    else -> { submitted = true; stageNewFront(shot) }
                }
            } finally {
                acquiring = false
                choosing = false
                if (!submitted) busy.remove(target.id)
            }
        }
    }

    // Auto-save staged cards when pressing Back out of normal scanning so nothing is lost.
    BackHandler(enabled = request == null && existingPairing == null && tray.isNotEmpty()) {
        commitAllAndLeave(exitAfter = true)
    }

    // Live drop target while dragging a card from the staging tray.
    val activeDrag = draggingCard
    val hoveredMergeId = if (activeDrag == null) null else {
        cardBounds.entries.firstOrNull { (id, rect) -> id != activeDrag.id && rect.inflate(10f).contains(dragPointer) }?.key
    }
    val hoveredZone = when {
        activeDrag == null -> DropZone.NONE
        albumBounds?.inflate(38f)?.contains(dragPointer) == true -> DropZone.ALBUM
        trashBounds?.inflate(38f)?.contains(dragPointer) == true -> DropZone.TRASH
        hoveredMergeId != null -> DropZone.MERGE
        else -> DropZone.NONE
    }

    // Crisp haptic tick whenever dragging enters a drop target or switches merge card.
    LaunchedEffect(hoveredZone, hoveredMergeId) {
        val entered = (hoveredZone != DropZone.NONE && hoveredZone != lastHoveredZone) ||
            (hoveredMergeId != null && hoveredMergeId != lastHoveredMerge)
        if (entered) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        lastHoveredZone = hoveredZone
        lastHoveredMerge = hoveredMergeId
    }

    // Animated pickup lift & organic tilt for the dragged floating card
    val dragPickup by animateFloatAsState(
        targetValue = if (activeDrag != null) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f),
        label = "dragPickup"
    )
    val dragLiftScale = lerpF(1f, 1.13f, dragPickup)
    val dragLiftY = (-22f * dragPickup).dp
    val dragTilt by animateFloatAsState(
        targetValue = if (activeDrag != null) dragTiltTarget else 0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 340f),
        label = "dragTilt"
    )

    // Album arrival bounce + mint halo ripple
    val albumBounce = remember { Animatable(1f) }
    val albumRipple = remember { Animatable(0f) }
    LaunchedEffect(albumPulseCount) {
        if (albumPulseCount == 0) return@LaunchedEffect
        launch {
            albumBounce.snapTo(1f)
            albumBounce.animateTo(1.24f, tween(110, easing = FastOutSlowInEasing))
            albumBounce.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 420f))
        }
        launch {
            albumRipple.snapTo(0.01f)
            albumRipple.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
            albumRipple.snapTo(0f)
        }
    }

    // Trash swallow bounce
    val trashBounce = remember { Animatable(1f) }
    LaunchedEffect(trashPulseCount) {
        if (trashPulseCount == 0) return@LaunchedEffect
        trashBounce.snapTo(1f)
        trashBounce.animateTo(1.22f, tween(95, easing = FastOutSlowInEasing))
        trashBounce.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 420f))
    }

    fun currentGhostRect(drag: StagedCard): Rect {
        val ghostH = with(density) { 80.dp.toPx() }
        val ghostW = with(density) { (80f * drag.aspect).coerceIn(58f, 118f).dp.toPx() }
        val liftPx = with(density) { dragLiftY.toPx() }
        val grabWeight = (1f - dragPickup).coerceIn(0f, 1f)
        val cx = dragPointer.x + dragGrabOffset.x * grabWeight
        val cy = dragPointer.y + dragGrabOffset.y * grabWeight + liftPx
        return Rect(cx - ghostW / 2f, cy - ghostH / 2f, cx + ghostW / 2f, cy + ghostH / 2f)
    }

    val press by rememberUpdatedState<(Target) -> Unit> { item -> tap(item) }
    val toast = statusToast
    val hint = when {
        error -> "Camera unavailable"
        importing -> "Importing photos…"
        replacing -> "Replacing…"
        acquiring -> "Hold steady"
        activeDrag != null -> when (hoveredZone) {
            DropZone.ALBUM -> "Release to save to album"
            DropZone.TRASH -> "Release to discard"
            DropZone.MERGE -> "Release to pair as back"
            DropZone.NONE -> "Drag to card to pair · album to save"
        }
        toast != null -> toast.text
        targets.isEmpty() && controls?.nearLimit == true -> "Move a little farther back"
        request != null -> if (targets.isEmpty()) "Show the ${request.label}" else "Tap the new ${request.label}"
        existingPairing != null -> if (targets.isEmpty()) "Show the back" else "Tap the matching back"
        armedTrayCard != null -> if (targets.isEmpty()) "Show the back" else "Tap the back to attach"
        targets.isEmpty() -> "Point at a postcard"
        targets.any { !saved.containsKey(it.id) && !stagedTracks.containsKey(it.id) && activeMatch(it.id) == null } -> "Tap a card to add it"
        targets.any { !saved.containsKey(it.id) && !stagedTracks.containsKey(it.id) } -> "Tap to compare"
        else -> "Ready for more"
    }
    val hintColor = when {
        hoveredZone == DropZone.TRASH -> danger
        hoveredZone == DropZone.ALBUM || hoveredZone == DropZone.MERGE -> mint
        activeDrag == null && toast != null -> toast.accent
        armedTrayCard != null -> mint
        else -> Color.White
    }

    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { rootCoords = it }) {
        val fit = fitCamera(IntSize(constraints.maxWidth, constraints.maxHeight), controls?.buffer ?: IntSize.Zero)
        val width = with(density) { fit.width.toDp() }
        val height = with(density) { fit.height.toDp() }
        val left = (maxWidth - width) / 2
        val topMargin = (maxHeight - height) / 2
        val bottomInset = with(density) { WindowInsets.safeDrawing.getBottom(this).toDp() }
        val stroke = with(density) { 2.dp.toPx() }
        fun color(t: Target) = when {
            used.containsKey(t.id) -> Color.LightGray
            saved.containsKey(t.id) || stagedTracks.containsKey(t.id) -> sky
            activeMatch(t.id) != null -> gold
            else -> mint
        }

        // 1. Viewfinder overlay (quads, corner dots, shutter flash, tap-to-capture, tap-empty-to-focus)
        Box(
            Modifier
                .offset(left, topMargin)
                .size(width, height)
                .onGloballyPositioned { viewfinderBounds = it.boundsInRoot() }
        ) {
            Canvas(Modifier.fillMaxSize().pointerInput(controls) {
                fun hit(pos: Offset): Target? {
                    val point = PointF(pos.x / size.width, pos.y / size.height)
                    return latest.firstOrNull { it.quad.contains(point) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val initial = hit(down.position)
                    var ignore = false
                    var tap = true
                    var didZoom = false
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        val touch = event.changes.first()
                        if (pressedCount > 1) {
                            ignore = true
                            tap = false
                            if (controls != null && controls.canZoom) {
                                val zoomDelta = event.calculateZoom()
                                if (abs(zoomDelta - 1f) > 0.002f) {
                                    didZoom = true
                                    pinchingZoom = true
                                    controls.setZoom(controls.zoomRatio * zoomDelta)
                                    zoomHudTick++
                                }
                            }
                        } else if (touch.isConsumed) {
                            ignore = true
                        }
                        val delta = touch.position - down.position
                        if (ignore || delta.getDistance() > viewConfiguration.touchSlop) tap = false
                        if (!touch.pressed && tap) {
                            val current = hit(touch.position)
                            if (initial != null && initial.id == current?.id) press(current)
                            else if (initial == null && current == null && controls != null) {
                                val id = ++focusId
                                focused = false
                                focusAt = if (controls.focus(touch.position) { ok ->
                                    if (id == focusId) focused = ok
                                }) touch.position else null
                            }
                        }
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (didZoom) {
                        pinchingZoom = false
                        if (controls != null && abs(controls.zoomRatio - 1f) < 0.045f) {
                            controls.setZoom(1f)
                        }
                        zoomHudTick++
                    }
                }
            }) {
                for (target in targets) {
                    val points = target.quad.points.map { Offset(it.x * size.width, it.y * size.height) }
                    val path = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        points.drop(1).forEach { lineTo(it.x, it.y) }
                        close()
                    }
                    drawPath(path, Color.Black.copy(alpha = .35f), style = Stroke(stroke * 2))
                    drawPath(path, color(target), style = Stroke(stroke))
                    for (point in points) {
                        drawCircle(Color.White, stroke * 2.6f, point)
                        drawCircle(color(target), stroke * 1.9f, point)
                    }
                }
                focusAt?.let { at ->
                    drawCircle(if (focused) mint else Color.White, 28.dp.toPx(), at, style = Stroke(stroke))
                    drawCircle(if (focused) mint else Color.White, stroke, at)
                }
            }
            for (flash in quadFlashes) key(flash.id) {
                QuadFlashEffect(flash = flash, onDone = { id -> quadFlashes.removeAll { it.id == id } })
            }
            for (target in targets) key(target.id) {
                val q = target.quad
                val existing = cards.firstOrNull { it.id == saved[target.id] }
                val inTray = stagedTracks.containsKey(target.id)
                val match = activeMatch(target.id)
                val paired = used.containsKey(target.id)
                val readout = previews[target.id]?.label.orEmpty()
                val meta = when {
                    paired -> "Paired"
                    existing != null -> if (existing.back != null) "Both sides" else "Added"
                    inTray -> "In tray"
                    match != null -> (if (match.isBack) "Library back · " else "Library · ") + match.card.label
                    else -> ""
                }
                val label = listOf(readout, meta).filter(String::isNotEmpty).distinct().joinToString("\n")
                val span = ((q.right - q.left) * width.value).coerceIn(94f, min(218f, width.value)).dp
                val x = (width * q.cx - span / 2).coerceIn(0.dp, width - span)
                val top = height * q.top
                val bottom = height * q.bottom
                val labelHeight = if (label.contains('\n')) 46.dp else 28.dp
                val desc = when {
                    request != null -> "Retake ${request.label}"
                    existingPairing != null || armedTrayCard != null -> "Choose back"
                    existing != null -> "View saved postcard"
                    inTray -> "Flip staged postcard"
                    match != null -> "Compare postcard"
                    else -> "Add postcard"
                }
                Box(Modifier.offset(width * q.left, top).size(width * (q.right - q.left), bottom - top)
                    .semantics {
                        contentDescription = "$desc. $label"
                        onClick { tap(target); true }
                    })
                if (label.isNotEmpty()) {
                    val y = (top - labelHeight - 7.dp).coerceAtLeast(3.dp)
                    if ((existingPairing == null && request == null) || y > 60.dp) Box(Modifier.offset(x, y).width(span), contentAlignment = Alignment.Center) {
                        Text(label, Modifier.clip(RoundedCornerShape(10.dp)).background(ink)
                            .padding(horizontal = 9.dp, vertical = 5.dp), color = color(target),
                            fontSize = 12.sp, lineHeight = 16.sp, maxLines = if (meta.isEmpty()) 1 else 2,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // 2. Top banner (Retake / Detail scan-back) + transient plain-white zoom readout while pinching
        val reference = previous ?: existingPairing?.front
        val currentZoom = controls?.zoomRatio ?: 1f
        val showZoomHud = controls?.canZoom == true && (pinchingZoom || zoomHudActive)
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(top = 10.dp, start = 16.dp, end = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (reference != null) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(ink)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Photo(
                        album.shelf.file(reference, request?.back != true),
                        "Selected ${request?.label ?: "front"}",
                        Modifier.size(50.dp, 34.dp).clip(RoundedCornerShape(6.dp)),
                        maxSide = if (request?.back == true) 480 else 0
                    )
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(
                            if (request != null) "Retake ${request.label}" else "Scan back",
                            color = mint,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                        val title = if (request != null) original?.label.orEmpty() else existingPairing?.label.orEmpty()
                        Text(title, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            AnimatedVisibility(
                visible = showZoomHud,
                enter = fadeIn(tween(120)),
                exit = fadeOut(tween(260))
            ) {
                val zoomLabel = String.format(Locale.US, "%.1f×", currentZoom)
                Text(
                    zoomLabel,
                    Modifier.semantics { contentDescription = "Camera zoom $zoomLabel" },
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(
                        fontFeatureSettings = "tnum",
                        shadow = Shadow(
                            color = Color.Black.copy(alpha = 0.55f),
                            offset = Offset(0f, 1.5f),
                            blurRadius = 4f
                        )
                    )
                )
            }
        }

        // 3. Bottom Staging Tray with smooth enter/exit, LazyRow animateItem placement, 3D lift-flip & drag
        AnimatedVisibility(
            visible = request == null && existingPairing == null && tray.isNotEmpty(),
            enter = slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(200)),
            exit = slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { it / 2 } + fadeOut(tween(160)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = bottomInset + 72.dp)
        ) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                AnimatedVisibility(
                    visible = tray.size >= 2 && activeDrag == null && armedTrayCard == null,
                    enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.85f),
                    exit = fadeOut(tween(120)) + scaleOut(tween(140), targetScale = 0.85f)
                ) {
                    Text(
                        "Save all",
                        Modifier
                            .clip(CircleShape)
                            .background(mint.copy(alpha = 0.2f))
                            .border(1.dp, mint.copy(alpha = 0.7f), CircleShape)
                            .clickable(enabled = !busyCommit && !acquiring) { commitAllAndLeave(exitAfter = false) }
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        color = mint,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                LazyRow(
                    state = trayListState,
                    userScrollEnabled = activeDrag == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { trayRowBounds = it.boundsInRoot() },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    itemsIndexed(tray, key = { _, item -> item.id }) { index, item ->
                        DisposableEffect(item.id) {
                            onDispose { cardBounds.remove(item.id) }
                        }
                        val latestItem by rememberUpdatedState(item)
                        var itemCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        val isDragged = activeDrag?.id == item.id
                        val isHiddenForFlight = (hiddenCardIds[item.id] ?: 0) > 0
                        val isMergeTarget = hoveredMergeId == item.id

                        // Single Animatable drives both live finger swipe-to-flip AND programmatic spring flip seamlessly
                        val flipAnim = remember { Animatable(if (item.flipped) 180f else 0f) }
                        var swipingFlip by remember { mutableStateOf(false) }
                        LaunchedEffect(item.flipped) {
                            if (!swipingFlip) {
                                flipAnim.animateTo(
                                    targetValue = if (item.flipped) 180f else 0f,
                                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 340f)
                                )
                            }
                        }
                        val showBackFace by remember { derivedStateOf { flipAnim.value >= 90f } }
                        val slotScale by animateFloatAsState(
                            targetValue = when {
                                isMergeTarget -> 1.10f
                                isDragged -> 0.92f
                                isHiddenForFlight -> 0.94f
                                else -> 1f
                            },
                            animationSpec = spring(dampingRatio = 0.58f, stiffness = 420f),
                            label = "slotScale"
                        )
                        val draggedAlpha by animateFloatAsState(
                            targetValue = if (isDragged) 0.22f else 1f,
                            animationSpec = tween(150),
                            label = "draggedAlpha"
                        )
                        val slotAlpha = if (isHiddenForFlight) 0f else draggedAlpha
                        val hoverLift by animateDpAsState(
                            targetValue = if (isMergeTarget) (-5).dp else 0.dp,
                            animationSpec = spring(dampingRatio = 0.65f, stiffness = 420f),
                            label = "hoverLift"
                        )
                        val borderColor by animateColorAsState(
                            targetValue = when {
                                isMergeTarget || item.flipped -> mint
                                else -> Color.White.copy(alpha = 0.85f)
                            },
                            animationSpec = tween(160),
                            label = "cardBorder"
                        )

                        // Soft breathing halo ONLY while flipped (read strictly in drawBehind -> zero recompositions!)
                        val pulseState = if (item.flipped) {
                            val infinite = rememberInfiniteTransition(label = "armedPulse")
                            infinite.animateFloat(
                                initialValue = 0.22f,
                                targetValue = 0.62f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(900, easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse
                                ),
                                label = "armedPulseAlpha"
                            )
                        } else null

                        val cardHeight = 76.dp
                        val cardWidth = (76f * item.aspect).coerceIn(54f, 112f).dp
                        val desc = if (item.flipped) "Staged card ${index + 1} back ready" else "Staged card ${index + 1}"
                        val shape = RoundedCornerShape(10.dp)

                        fun finishLongPressDrag(cancelled: Boolean) {
                            val carried = draggingCard
                            val pointer = dragPointer
                            val dropRect = carried?.let(::currentGhostRect)
                            draggingCard = null
                            dragTiltTarget = 0f
                            if (carried == null) return
                            if (!cancelled) {
                                val mergeId = cardBounds.entries.firstOrNull { (id, rect) ->
                                    id != carried.id && rect.inflate(10f).contains(pointer)
                                }?.key
                                when {
                                    albumBounds?.inflate(38f)?.contains(pointer) == true -> {
                                        sendToAlbum(carried, dropRect)
                                        return
                                    }
                                    trashBounds?.inflate(38f)?.contains(pointer) == true -> {
                                        discardTrayCard(carried, dropRect)
                                        return
                                    }
                                    mergeId != null -> {
                                        val targetCard = tray.firstOrNull { it.id == mergeId }
                                        if (targetCard != null) {
                                            mergeTrayCards(targetCard, carried, dropRect)
                                            return
                                        }
                                    }
                                }
                            }
                            // Smooth spring snap-back into original slot
                            val slot = cardBounds[carried.id]
                            if (slot != null && dropRect != null) {
                                launchMotion(
                                    CardMotion.Fly(
                                        id = nextEffectId++,
                                        preview = carried.preview,
                                        start = dropRect,
                                        end = slot,
                                        durationMs = 250,
                                        startScale = 1.12f,
                                        endScale = 1f,
                                        useSpring = true,
                                        targetCardId = carried.id
                                    )
                                )
                            }
                        }

                        Box(
                            Modifier
                                .animateItem(
                                    fadeInSpec = tween(200),
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    ),
                                    fadeOutSpec = tween(140)
                                )
                                .size(cardWidth, cardHeight)
                                .onGloballyPositioned { coords ->
                                    itemCoords = coords
                                    cardBounds[item.id] = coords.boundsInRoot()
                                }
                                .drawBehind {
                                    // Dashed ghost placeholder outline while dragging this card
                                    if (isDragged) {
                                        drawRoundRect(
                                            color = Color.White.copy(alpha = 0.45f),
                                            cornerRadius = CornerRadius(10.dp.toPx()),
                                            style = Stroke(
                                                width = 1.5.dp.toPx(),
                                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                                            )
                                        )
                                    }
                                    // Breathing mint halo behind the flipped card waiting for a back
                                    val haloAlpha = pulseState?.value ?: 0f
                                    if (haloAlpha > 0f && !isDragged && !isHiddenForFlight) {
                                        val pad = 4.dp.toPx()
                                        drawRoundRect(
                                            color = mint.copy(alpha = haloAlpha),
                                            topLeft = Offset(-pad, -pad),
                                            size = Size(size.width + pad * 2, size.height + pad * 2),
                                            cornerRadius = CornerRadius(13.dp.toPx()),
                                            style = Stroke(width = 3.dp.toPx())
                                        )
                                    }
                                }
                                .graphicsLayer {
                                    // Physical lift & gentle zoom during 3D flip mid-air
                                    val rot = flipAnim.value.coerceIn(0f, 180f)
                                    val flipWave = sin((rot * PI / 180.0)).toFloat()
                                    val combinedScale = slotScale * (1f + flipWave * 0.10f)
                                    scaleX = combinedScale
                                    scaleY = combinedScale
                                    translationY = -flipWave * 11.dp.toPx() + hoverLift.toPx()
                                    alpha = slotAlpha
                                }
                                .semantics {
                                    contentDescription = desc
                                    onClick(label = "Adjust crop") {
                                        openCropEditor(latestItem)
                                        true
                                    }
                                }
                                .pointerInput(item.id) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        if (busyCommit || acquiring || importing || croppingCard != null) return@awaitEachGesture
                                        val startPos = down.position
                                        val slop = viewConfiguration.touchSlop
                                        val holdMs = viewConfiguration.longPressTimeoutMillis
                                        var gestureMode = 0 // 1=swipeFlip, 2=longPressDrag
                                        var lastPos = startPos

                                        val initial = withTimeoutOrNull(holdMs) {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                    ?: return@withTimeoutOrNull "cancel"
                                                if (!change.pressed) {
                                                    change.consume()
                                                    return@withTimeoutOrNull "tap"
                                                }
                                                val delta = change.position - startPos
                                                if (delta.getDistance() > slop) {
                                                    val canScrollH = trayListState.canScrollForward || trayListState.canScrollBackward
                                                    val horizontalScrollIntent = abs(delta.x) > abs(delta.y) * 1.25f && canScrollH
                                                    if (horizontalScrollIntent) {
                                                        return@withTimeoutOrNull "scroll"
                                                    }
                                                    change.consume()
                                                    lastPos = change.position
                                                    return@withTimeoutOrNull "flip"
                                                }
                                            }
                                        }

                                        when (initial) {
                                            "tap" -> {
                                                openCropEditor(latestItem)
                                                return@awaitEachGesture
                                            }
                                            "scroll", "cancel" -> return@awaitEachGesture
                                            "flip" -> gestureMode = 1
                                            null -> {
                                                // Held still past long-press timeout -> start tactile drag mode!
                                                if (busyCommit || acquiring || importing || croppingCard != null) return@awaitEachGesture
                                                val rootPos = itemCoords?.localToRoot(startPos) ?: return@awaitEachGesture
                                                val bounds = cardBounds[latestItem.id]
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                dragGrabOffset = if (bounds != null) bounds.center - rootPos else Offset.Zero
                                                dragTiltTarget = 0f
                                                draggingCard = latestItem
                                                dragPointer = rootPos
                                                gestureMode = 2
                                            }
                                        }

                                        if (gestureMode == 1) {
                                            swipingFlip = true
                                            val startBase = if (latestItem.flipped) 180f else 0f
                                            val fullSpan = (size.width.coerceAtLeast(1) * 0.85f).coerceAtLeast(64f)
                                            fun updateFlipFrom(pos: Offset) {
                                                val dist = (pos - startPos).getDistance()
                                                val deg = (dist / fullSpan * 180f).coerceIn(0f, 180f)
                                                val nextAngle = if (startBase == 0f) deg else (180f - deg)
                                                scope.launch { flipAnim.snapTo(nextAngle) }
                                            }
                                            updateFlipFrom(lastPos)
                                            try {
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    if (!change.pressed) {
                                                        change.consume()
                                                        break
                                                    }
                                                    change.consume()
                                                    updateFlipFrom(change.position)
                                                }
                                            } finally {
                                                val movedDeg = abs(flipAnim.value - startBase)
                                                swipingFlip = false
                                                if (movedDeg >= 34f) {
                                                    flipTrayCard(latestItem.id)
                                                } else {
                                                    scope.launch {
                                                        flipAnim.animateTo(
                                                            startBase,
                                                            spring(dampingRatio = 0.72f, stiffness = 360f)
                                                        )
                                                    }
                                                }
                                            }
                                        } else if (gestureMode == 2) {
                                            var cancelled = false
                                            try {
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val change = event.changes.firstOrNull { it.id == down.id }
                                                    if (change == null) {
                                                        cancelled = true
                                                        break
                                                    }
                                                    if (!change.pressed) {
                                                        change.consume()
                                                        break
                                                    }
                                                    val step = change.position - lastPos
                                                    lastPos = change.position
                                                    change.consume()
                                                    dragPointer = itemCoords?.localToRoot(change.position) ?: (dragPointer + step)
                                                    dragTiltTarget = (step.x * 0.48f).coerceIn(-10f, 10f)
                                                }
                                            } finally {
                                                finishLongPressDrag(cancelled)
                                            }
                                        }
                                    }
                                }
                        ) {
                            // 3D flippable card body
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        rotationY = flipAnim.value
                                        cameraDistance = 12f * density.density
                                    }
                                    .clip(shape)
                                    .border(
                                        width = when {
                                            isMergeTarget -> 2.5.dp
                                            item.flipped -> 2.dp
                                            else -> 1.5.dp
                                        },
                                        color = borderColor,
                                        shape = shape
                                    )
                            ) {
                                if (!showBackFace) {
                                    Box(Modifier.fillMaxSize()) {
                                        Image(
                                            bitmap = item.preview.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        if (item.needsCropHint) {
                                            Text(
                                                "Crop",
                                                Modifier
                                                    .align(Alignment.BottomStart)
                                                    .padding(4.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xcc15201f))
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                                color = gold,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                } else {
                                    Box(Modifier.fillMaxSize().graphicsLayer { rotationY = 180f }) {
                                        Image(
                                            bitmap = item.preview.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize().alpha(0.26f)
                                        )
                                        Column(
                                            Modifier.fillMaxSize().background(Color(0xbd0d2621)),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            CompositionLocalProvider(LocalContentColor provides mint) {
                                                FlipCardIcon(Modifier.size(18.dp))
                                            }
                                            Spacer(Modifier.height(3.dp))
                                            Text("Back", color = mint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                            // Animated "Pair" badge overlay when hovering another card over this one
                            androidx.compose.animation.AnimatedVisibility(
                                visible = isMergeTarget,
                                enter = fadeIn(tween(120)) + scaleIn(tween(140), initialScale = 0.85f),
                                exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.85f),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .clip(shape)
                                        .background(Color(0xb300382f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Pair", color = mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Bottom control bar: Flash ↔ Trash (animated) | Hint (crossfade) | Undo (scale+fade) | Album (bounce + ripple)
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .detailContentTransition(
                    enter = fadeIn(tween(240, delayMillis = 80)) +
                        slideInVertically(tween(280, easing = FastOutSlowInEasing)) { it / 2 },
                    exit = fadeOut(tween(150))
                )
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .height(54.dp)
                    .onGloballyPositioned { trashBounds = it.boundsInRoot() },
                contentAlignment = Alignment.CenterStart
            ) {
                val showTrash = activeDrag != null || motions.any { it is CardMotion.Fly && it.triggersTrashPulse }
                AnimatedContent(
                    targetState = showTrash,
                    transitionSpec = {
                        (scaleIn(spring(dampingRatio = 0.65f, stiffness = 420f), initialScale = 0.65f) + fadeIn(tween(150)))
                            .togetherWith(scaleOut(tween(130), targetScale = 0.65f) + fadeOut(tween(120)))
                    },
                    label = "flashTrashSwap"
                ) { trashVisible ->
                    if (trashVisible) {
                        val hot = hoveredZone == DropZone.TRASH
                        val trashScale by animateFloatAsState(
                            if (hot) 1.22f else 1f,
                            spring(dampingRatio = 0.62f, stiffness = 420f),
                            label = "trashScale"
                        )
                        val trashBg by animateColorAsState(if (hot) danger else ink, tween(130), label = "trashBg")
                        val trashTint by animateColorAsState(if (hot) Color.Black else danger, tween(130), label = "trashTint")
                        Box(
                            Modifier
                                .size(48.dp)
                                .graphicsLayer {
                                    val s = trashScale * trashBounce.value
                                    scaleX = s
                                    scaleY = s
                                }
                                .clip(CircleShape)
                                .background(trashBg)
                                .border(1.5.dp, danger, CircleShape)
                                .semantics { contentDescription = "Discard staged card" },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Delete, null, tint = trashTint, modifier = Modifier.size(22.dp))
                        }
                    } else {
                        val singleImport = request != null || existingPairing != null || armedTrayCard != null
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hasFlash) {
                                IconButton(
                                    onClick = toggleFlash,
                                    modifier = Modifier.size(44.dp).semantics {
                                        contentDescription = if (torch) "Turn flash off" else "Turn flash on"
                                    },
                                    colors = IconButtonDefaults.iconButtonColors(
                                        containerColor = if (torch) gold else ink,
                                        contentColor = if (torch) Color.Black else Color.White
                                    )
                                ) { FlashIcon(torch) }
                            }
                            IconButton(
                                onClick = ::launchImportPicker,
                                enabled = !importing && !acquiring && !busyCommit && !replacing,
                                modifier = Modifier
                                    .size(44.dp)
                                    .onGloballyPositioned { importButtonBounds = it.boundsInRoot() }
                                    .semantics {
                                        contentDescription = if (singleImport) "Import photo" else "Import photos"
                                    },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = ink,
                                    contentColor = if (armedTrayCard != null) mint else Color.White
                                )
                            ) {
                                if (importing) {
                                    CircularProgressIndicator(
                                        Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = mint
                                    )
                                } else {
                                    ImportPhotoIcon(Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }

            Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = hint to hintColor,
                    transitionSpec = {
                        (fadeIn(tween(150)) + slideInVertically(tween(150)) { it / 3 })
                            .togetherWith(fadeOut(tween(100)))
                    },
                    label = "scannerHint"
                ) { (text, tintColor) ->
                    Text(
                        text,
                        color = tintColor,
                        fontSize = 13.sp,
                        fontWeight = if (tintColor != Color.White) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            AnimatedVisibility(
                visible = undoStack.isNotEmpty() && activeDrag == null && request == null,
                enter = scaleIn(spring(dampingRatio = 0.65f, stiffness = 420f), initialScale = 0.7f) + fadeIn(tween(160)),
                exit = scaleOut(tween(130), targetScale = 0.7f) + fadeOut(tween(120))
            ) {
                IconButton(
                    onClick = ::undoLast,
                    enabled = !busyCommit && !acquiring,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .size(46.dp)
                        .semantics { contentDescription = "Undo" },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = ink,
                        contentColor = gold
                    )
                ) { UndoIcon(Modifier.size(20.dp)) }
            }

            if (existingPairing != null || request != null) {
                TextButton(
                    onClick = leave,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    colors = ButtonDefaults.textButtonColors(containerColor = ink, contentColor = Color.White)
                ) { Text("Cancel") }
            } else {
                val hotAlbum = hoveredZone == DropZone.ALBUM
                val albumHoverScale by animateFloatAsState(
                    if (hotAlbum) 1.24f else 1f,
                    spring(dampingRatio = 0.6f, stiffness = 420f),
                    label = "albumHoverScale"
                )
                val albumBorderColor by animateColorAsState(
                    when {
                        hotAlbum -> mint
                        activeDrag != null -> mint.copy(alpha = 0.78f)
                        else -> Color.White
                    },
                    tween(140),
                    label = "albumBorder"
                )
                Box(
                    Modifier
                        .size(54.dp)
                        .onGloballyPositioned { albumBounds = it.boundsInRoot() }
                        .drawBehind {
                            val r = albumRipple.value
                            if (r > 0f) {
                                val radius = (size.minDimension / 2f) * (0.85f + r * 0.75f)
                                drawCircle(
                                    color = mint.copy(alpha = (1f - r) * 0.85f),
                                    radius = radius,
                                    style = Stroke(width = (3.dp.toPx() * (1f - r * 0.6f)).coerceAtLeast(1f))
                                )
                            }
                        }
                        .graphicsLayer {
                            val s = albumHoverScale * albumBounce.value
                            scaleX = s
                            scaleY = s
                        }
                        .semantics { contentDescription = "Library" }
                        .clickable(enabled = activeDrag == null && !busyCommit && !acquiring) {
                            commitAllAndLeave(exitAfter = true)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val recent = cards.firstOrNull()
                    val borderWidth = if (hotAlbum) 2.5.dp else 2.dp
                    if (recent != null) {
                        val thumb = rememberPhoto(album.shelf.file(recent.front, true), album.thumbnails)
                        val thumbMod = Modifier
                            .size(46.dp, 33.dp)
                            .border(borderWidth, albumBorderColor, RoundedCornerShape(6.dp))
                            .clip(RoundedCornerShape(6.dp))
                        if (thumb != null) {
                            Image(thumb, null, thumbMod, contentScale = ContentScale.Crop)
                        } else {
                            Box(thumbMod.background(ink))
                        }
                    } else {
                        Box(
                            Modifier
                                .size(44.dp, 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (hotAlbum) mint.copy(alpha = 0.25f) else ink)
                                .border(borderWidth, albumBorderColor, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Home, null, Modifier.size(24.dp), tint = if (hotAlbum) mint else Color.White)
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = album.added.isNotEmpty(),
                        enter = scaleIn(spring(dampingRatio = 0.55f, stiffness = 450f)) + fadeIn(tween(120)),
                        exit = scaleOut(tween(120)) + fadeOut(tween(120)),
                        modifier = Modifier.align(Alignment.TopEnd)
                    ) {
                        Badge(containerColor = mint, contentColor = Color.Black) {
                            AnimatedContent(
                                targetState = album.added.size,
                                transitionSpec = {
                                    (scaleIn(spring(dampingRatio = 0.6f, stiffness = 450f), initialScale = 0.6f) + fadeIn(tween(120)))
                                        .togetherWith(scaleOut(tween(90), targetScale = 0.6f) + fadeOut(tween(90)))
                                },
                                label = "albumCount"
                            ) { count ->
                                Text(count.toString())
                            }
                        }
                    }
                }
            }
        }

        // 5. Choreographed card flights (capture -> tray, back -> flip-card -> album, merge -> album, trash, snap-back, undo)
        val rootOrigin = rootCoords?.positionInRoot() ?: Offset.Zero
        for (motion in motions) key(motion.id) {
            when (motion) {
                is CardMotion.Fly -> FlyCardOverlay(
                    motion = motion,
                    rootOrigin = rootOrigin,
                    liveEnd = { motion.targetCardId?.let { cardBounds[it] } ?: motion.end },
                    onDone = {
                        motion.targetCardId?.let(::revealCard)
                        if (motion.triggersAlbumPulse) albumPulseCount++
                        if (motion.triggersTrashPulse) trashPulseCount++
                        motions.removeAll { it.id == motion.id }
                    }
                )
                is CardMotion.PairAndFly -> PairAndFlyOverlay(
                    motion = motion,
                    rootOrigin = rootOrigin,
                    onArriveAlbum = { albumPulseCount++ },
                    onDone = { motions.removeAll { it.id == motion.id } }
                )
            }
        }

        // 6. Floating tactile ghost while long-press dragging a tray card
        if (activeDrag != null) {
            val ghostRect = currentGhostRect(activeDrag)
            val localLeft = ghostRect.left - rootOrigin.x
            val localTop = ghostRect.top - rootOrigin.y
            val ghostW = with(density) { ghostRect.width.toDp() }
            val ghostH = with(density) { ghostRect.height.toDp() }
            val ghostBorder by animateColorAsState(
                when (hoveredZone) {
                    DropZone.TRASH -> danger
                    DropZone.ALBUM, DropZone.MERGE -> mint
                    DropZone.NONE -> Color.White
                },
                tween(120),
                label = "ghostBorder"
            )
            Image(
                bitmap = activeDrag.preview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .offset { IntOffset(localLeft.roundToInt(), localTop.roundToInt()) }
                    .size(ghostW, ghostH)
                    .graphicsLayer {
                        scaleX = dragLiftScale
                        scaleY = dragLiftScale
                        rotationZ = dragTilt
                        shadowElevation = 18.dp.toPx()
                        shape = RoundedCornerShape(10.dp)
                        clip = true
                    }
                    .border(2.dp, ghostBorder, RoundedCornerShape(10.dp))
                    .alpha(0.96f)
            )
        }

        // 7. Full-screen interactive 4-corner perspective crop editor (staged tray cards, Detail add-back & retake)
        val cropEditorOpen = croppingCard != null || directCropTask != null
        AnimatedVisibility(
            visible = cropEditorOpen,
            enter = fadeIn(tween(180)) + scaleIn(tween(200, easing = FastOutSlowInEasing), initialScale = 0.96f),
            exit = fadeOut(tween(150)) + scaleOut(tween(160), targetScale = 0.96f)
        ) {
            val showDirect = directCropTask != null || (croppingCard == null && lastCropWasDirect)
            if (showDirect) {
                (directCropTask ?: lastDirectCropTask)?.let { task ->
                    CropEditorOverlay(
                        sourceFile = task.sourceFile,
                        initialQuad = task.initialQuad,
                        autoQuad = task.autoQuad,
                        initialRotationSteps = 0,
                        initialFilter = album.scanFilter,
                        initialOptics = task.optics,
                        applyLabel = task.applyLabel,
                        busy = applyingCrop,
                        onDismiss = {
                            if (!applyingCrop) {
                                directCropTask = null
                                cleanupDirectCropTask(task)
                            }
                        },
                        onApply = { spec ->
                            applyDirectCropTask(task, spec)
                        }
                    )
                }
            } else {
                (croppingCard ?: lastCroppingCard)?.let { editing ->
                    val hasSource = editing.sourceFile?.exists() == true
                    val editorSource = if (hasSource) requireNotNull(editing.sourceFile) else editing.file
                    CropEditorOverlay(
                        sourceFile = editorSource,
                        initialQuad = if (hasSource) editing.cropQuad else fullFrameQuad,
                        autoQuad = if (hasSource) editing.autoQuad else null,
                        initialRotationSteps = if (hasSource) editing.rotationSteps else 0,
                        initialFilter = if (hasSource) editing.filter else PhotoFilter.ORIGINAL,
                        initialOptics = if (hasSource) editing.optics else null,
                        alreadyCropped = !hasSource,
                        busy = applyingCrop,
                        onDismiss = { if (!applyingCrop) croppingCard = null },
                        onApply = { spec ->
                            applyCropToTrayCard(editing, spec)
                        }
                    )
                }
            }
        }
    }

    review?.let { choice ->
        ReviewSheet(
            review = choice,
            album = album,
            replacing = replacing,
            dismiss = {
                if (!replacing) {
                    releaseShot(choice.shot)
                    review = null
                }
            },
            openSaved = { isBack ->
                if (!replacing) {
                    releaseShot(choice.shot)
                    review = null
                    if (choice.kind is ReviewKind.DuplicateForExistingBack) {
                        album.finishPair(false)
                    }
                    album.open(choice.card.id, back = isBack)
                }
            },
            scanSavedBack = {
                if (!replacing) {
                    releaseShot(choice.shot)
                    review = null
                    album.pairing = choice.card.id
                }
            },
            replaceSaved = {
                val dup = choice.kind as? ReviewKind.Duplicate ?: return@ReviewSheet
                val targetSide = if (dup.matchedBack) choice.card.back ?: return@ReviewSheet else choice.card.front
                if (!replacing && !busyCommit) {
                    replacing = true
                    val replacement = Retake(choice.card.id, dup.matchedBack, targetSide.file)
                    val oldThumb = if (!dup.matchedBack) album.shelf.file(choice.card.front, true) else null
                    val trackId = choice.shot.target.id
                    val startRect = quadRectInRoot(choice.shot.target.quad)
                    val endRect = albumBounds
                    val previewBmp = choice.shot.preview
                    album.run {
                        try {
                            album.shelf.retake(replacement, choice.shot.image, choice.shot.target.signature)
                            oldThumb?.let { album.thumbnails.remove(it) }
                            saved[trackId] = choice.card.id
                            if (startRect != null && endRect != null) {
                                launchMotion(
                                    CardMotion.Fly(
                                        id = nextEffectId++,
                                        preview = previewBmp,
                                        start = startRect,
                                        end = endRect,
                                        arcLiftPx = with(density) { 28.dp.toPx() },
                                        durationMs = 300,
                                        borderColor = mint,
                                        triggersAlbumPulse = true
                                    )
                                )
                            } else {
                                albumPulseCount++
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            showToast(if (dup.matchedBack) "Replaced saved back" else "Replaced saved photo")
                        } finally {
                            releaseShot(choice.shot)
                            review = null
                            replacing = false
                        }
                    }
                }
            },
            confirm = {
                review = null
                when (val kind = choice.kind) {
                    is ReviewKind.Duplicate -> stageNewFront(choice.shot)
                    is ReviewKind.DuplicateForTrayBack -> {
                        val stillArmed = tray.firstOrNull { it.id == kind.armed.id }
                        if (stillArmed != null) attachBackToTrayCard(stillArmed, choice.shot)
                        else releaseShot(choice.shot)
                    }
                    is ReviewKind.DuplicateForExistingBack -> {
                        commitToExistingBack(choice.shot, kind.pairTarget)
                    }
                }
            }
        )
    }
}

@Composable
private fun QuadFlashEffect(flash: QuadFlash, onDone: (Long) -> Unit) {
    val progress = remember(flash.id) { Animatable(0f) }
    LaunchedEffect(flash.id) {
        progress.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
        onDone(flash.id)
    }
    Canvas(Modifier.fillMaxSize()) {
        val p = progress.value
        val points = flash.quad.points.map { Offset(it.x * size.width, it.y * size.height) }
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, Color.White.copy(alpha = (1f - p) * 0.34f))
        drawPath(
            path,
            flash.color.copy(alpha = (1f - p) * 0.95f),
            style = Stroke(width = (3.dp.toPx() + p * 7.dp.toPx()))
        )
    }
}

@Composable
private fun FlyCardOverlay(
    motion: CardMotion.Fly,
    rootOrigin: Offset,
    liveEnd: () -> Rect,
    onDone: () -> Unit
) {
    val density = LocalDensity.current
    val progress = remember(motion.id) { Animatable(0f) }
    var visible by remember(motion.id) { mutableStateOf(motion.delayMs == 0) }
    LaunchedEffect(motion.id) {
        if (motion.delayMs > 0) {
            delay(motion.delayMs.toLong())
            visible = true
        }
        if (motion.useSpring) {
            progress.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 420f))
        } else {
            progress.animateTo(1f, tween(motion.durationMs, easing = FastOutSlowInEasing))
        }
        onDone()
    }
    if (!visible) return
    val p = progress.value
    val clamped = p.coerceIn(0f, 1f)
    val end = liveEnd()
    val cx = lerpF(motion.start.center.x, end.center.x, p)
    val cy = lerpF(motion.start.center.y, end.center.y, p) - sin(clamped * PI).toFloat() * motion.arcLiftPx
    val wPx = lerpF(motion.start.width, end.width, clamped).coerceAtLeast(1f)
    val hPx = lerpF(motion.start.height, end.height, clamped).coerceAtLeast(1f)
    val scale = lerpF(motion.startScale, motion.endScale, clamped)
    val rot = lerpF(motion.startRotation, motion.endRotation, clamped)
    val alpha = if (motion.fadeOutEnd) (1f - clamped).coerceIn(0f, 1f) else 1f
    val shape = RoundedCornerShape(10.dp)

    Image(
        bitmap = motion.preview.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .offset {
                IntOffset(
                    (cx - wPx / 2f - rootOrigin.x).roundToInt(),
                    (cy - hPx / 2f - rootOrigin.y).roundToInt()
                )
            }
            .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = rot
                this.alpha = alpha
                shadowElevation = 12.dp.toPx() * (1f - clamped * 0.4f)
                this.shape = shape
                clip = true
            }
            .border(1.8.dp, motion.borderColor, shape)
    )
}

@Composable
private fun PairAndFlyOverlay(
    motion: CardMotion.PairAndFly,
    rootOrigin: Offset,
    onArriveAlbum: () -> Unit,
    onDone: () -> Unit
) {
    val density = LocalDensity.current
    var phase by remember(motion.id) { mutableIntStateOf(0) }
    val p = remember(motion.id) { Animatable(0f) }

    LaunchedEffect(motion.id) {
        // Phase 0: Back flies onto Front slot
        phase = 0
        p.snapTo(0f)
        p.animateTo(1f, tween(motion.leg1Ms, easing = FastOutSlowInEasing))
        // Phase 1: Sandwich snap + mint pair burst ring
        phase = 1
        p.snapTo(0f)
        p.animateTo(1f, tween(motion.holdMs, easing = LinearEasing))
        // Phase 2: Completed stacked card arcs into Album thumbnail
        phase = 2
        p.snapTo(0f)
        p.animateTo(1f, tween(motion.leg2Ms, easing = FastOutSlowInEasing))
        onArriveAlbum()
        onDone()
    }

    val shape = RoundedCornerShape(10.dp)
    val t = p.value.coerceIn(0f, 1f)

    when (phase) {
        0 -> {
            // Keep the base front card anchored at mergeSpot while back lands on it
            val baseW = with(density) { motion.mergeSpot.width.toDp() }
            val baseH = with(density) { motion.mergeSpot.height.toDp() }
            Image(
                bitmap = motion.frontPreview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (motion.mergeSpot.left - rootOrigin.x).roundToInt(),
                            (motion.mergeSpot.top - rootOrigin.y).roundToInt()
                        )
                    }
                    .size(baseW, baseH)
                    .clip(shape)
                    .border(2.dp, mint, shape)
            )
            val cx = lerpF(motion.backStart.center.x, motion.mergeSpot.center.x, t)
            val cy = lerpF(motion.backStart.center.y, motion.mergeSpot.center.y, t) -
                sin(t * PI).toFloat() * with(density) { 26.dp.toPx() }
            val wPx = lerpF(motion.backStart.width, motion.mergeSpot.width, t).coerceAtLeast(1f)
            val hPx = lerpF(motion.backStart.height, motion.mergeSpot.height, t).coerceAtLeast(1f)
            Image(
                bitmap = motion.backPreview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (cx - wPx / 2f - rootOrigin.x).roundToInt(),
                            (cy - hPx / 2f - rootOrigin.y).roundToInt()
                        )
                    }
                    .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
                    .graphicsLayer {
                        rotationZ = lerpF(-6f, 0f, t)
                        shadowElevation = 14.dp.toPx()
                        this.shape = shape
                        clip = true
                    }
                    .border(2.dp, mint, shape)
            )
        }
        1 -> {
            val popScale = 1f + sin(t * PI).toFloat() * 0.14f
            val baseW = with(density) { motion.mergeSpot.width.toDp() }
            val baseH = with(density) { motion.mergeSpot.height.toDp() }
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            (motion.mergeSpot.left - rootOrigin.x).roundToInt(),
                            (motion.mergeSpot.top - rootOrigin.y).roundToInt()
                        )
                    }
                    .size(baseW, baseH)
                    .drawBehind {
                        val grow = t * 14.dp.toPx()
                        drawRoundRect(
                            color = mint.copy(alpha = (1f - t) * 0.9f),
                            topLeft = Offset(-grow, -grow),
                            size = Size(size.width + grow * 2, size.height + grow * 2),
                            cornerRadius = CornerRadius(12.dp.toPx() + grow * 0.3f),
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                    }
                    .graphicsLayer {
                        scaleX = popScale
                        scaleY = popScale
                    }
            ) {
                // Slight stacked back sheet peeking behind the front
                Box(
                    Modifier
                        .fillMaxSize()
                        .offset(3.dp, (-3).dp)
                        .clip(shape)
                        .background(mint.copy(alpha = 0.7f))
                )
                Image(
                    bitmap = motion.frontPreview.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .border(2.dp, mint, shape)
                )
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(mint),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Check, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                }
            }
        }
        else -> {
            val arcLift = with(density) { 54.dp.toPx() }
            val cx = lerpF(motion.mergeSpot.center.x, motion.albumTarget.center.x, t)
            val cy = lerpF(motion.mergeSpot.center.y, motion.albumTarget.center.y, t) - sin(t * PI).toFloat() * arcLift
            val wPx = lerpF(motion.mergeSpot.width, motion.albumTarget.width, t).coerceAtLeast(1f)
            val hPx = lerpF(motion.mergeSpot.height, motion.albumTarget.height, t).coerceAtLeast(1f)
            val rot = sin(t * PI).toFloat() * 7f
            val flyScale = lerpF(1.04f, 0.85f, t)
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            (cx - wPx / 2f - rootOrigin.x).roundToInt(),
                            (cy - hPx / 2f - rootOrigin.y).roundToInt()
                        )
                    }
                    .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
                    .graphicsLayer {
                        scaleX = flyScale
                        scaleY = flyScale
                        rotationZ = rot
                    }
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .offset(2.5.dp, (-2.5).dp)
                        .clip(shape)
                        .background(mint.copy(alpha = 0.75f))
                )
                Image(
                    bitmap = motion.frontPreview.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            shadowElevation = 14.dp.toPx() * (1f - t * 0.5f)
                            this.shape = shape
                            clip = true
                        }
                        .border(2.dp, mint, shape)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewSheet(
    review: Review,
    album: Album,
    replacing: Boolean,
    dismiss: () -> Unit,
    openSaved: (Boolean) -> Unit,
    scanSavedBack: () -> Unit,
    replaceSaved: () -> Unit,
    confirm: () -> Unit
) {
    val matchedBack = when (val kind = review.kind) {
        is ReviewKind.Duplicate -> kind.matchedBack
        is ReviewKind.DuplicateForTrayBack -> kind.matchedBack
        is ReviewKind.DuplicateForExistingBack -> kind.matchedBack
    }
    val current = if (matchedBack) review.card.back ?: review.card.front else review.card.front
    val title = when (val kind = review.kind) {
        is ReviewKind.Duplicate -> if (kind.matchedBack) "Matching back" else "Matching design"
        is ReviewKind.DuplicateForTrayBack -> if (kind.matchedBack) "Matching saved back" else "Matching saved front"
        is ReviewKind.DuplicateForExistingBack -> when {
            review.card.id == kind.pairTarget.id && !kind.matchedBack -> "Matches this card's front"
            kind.matchedBack -> "Matching saved back"
            else -> "Matching saved front"
        }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true, confirmValueChange = { !replacing || it != SheetValue.Hidden })) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(if (matchedBack) "Library · Back" else "Library")
                    Photo(
                        album.shelf.file(current, !matchedBack),
                        review.card.label,
                        Modifier.fillMaxWidth().height(116.dp),
                        maxSide = if (matchedBack) 480 else 0
                    )
                    Text(review.card.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(Modifier.weight(1f)) {
                    Text(if (review.kind is ReviewKind.Duplicate) "In view" else "New back")
                    Image(review.shot.preview.asImageBitmap(), null, Modifier.fillMaxWidth().height(116.dp))
                }
            }
            when (val kind = review.kind) {
                is ReviewKind.Duplicate -> {
                    Button({ openSaved(kind.matchedBack) }, Modifier.fillMaxWidth(), enabled = !replacing) {
                        Text("View saved card")
                    }
                    FilledTonalButton(replaceSaved, Modifier.fillMaxWidth(), enabled = !replacing) {
                        Text(
                            if (replacing) "Replacing…"
                            else if (kind.matchedBack) "Replace saved back"
                            else "Replace saved photo"
                        )
                    }
                    if (!kind.matchedBack && review.card.back == null) {
                        OutlinedButton(scanSavedBack, Modifier.fillMaxWidth(), enabled = !replacing) {
                            Text("Scan back for saved card")
                        }
                    }
                    TextButton(confirm, Modifier.fillMaxWidth(), enabled = !replacing) {
                        Text("Save as a separate card")
                    }
                }
                is ReviewKind.DuplicateForTrayBack -> {
                    Button(confirm, Modifier.fillMaxWidth()) { Text("Use as back anyway") }
                    OutlinedButton({ openSaved(kind.matchedBack) }, Modifier.fillMaxWidth()) {
                        Text("View saved card")
                    }
                    TextButton(dismiss, Modifier.fillMaxWidth()) { Text("Choose another back") }
                }
                is ReviewKind.DuplicateForExistingBack -> {
                    Button(confirm, Modifier.fillMaxWidth()) { Text("Save as back anyway") }
                    if (review.card.id != kind.pairTarget.id) {
                        OutlinedButton({ openSaved(kind.matchedBack) }, Modifier.fillMaxWidth()) {
                            Text("View saved card")
                        }
                    }
                    TextButton(dismiss, Modifier.fillMaxWidth()) { Text("Choose another back") }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
