package app.postsnap

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.core.view.WindowCompat
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.*
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val album: Album = viewModel()
            val systemDark = isSystemInDarkTheme()
            val dark = when (album.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            val view = LocalView.current
            val lightSystemBars = !dark && album.editingPhoto == null
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = lightSystemBars
                controller.isAppearanceLightNavigationBars = lightSystemBars
            }
            val colors = if (dark) darkColorScheme(
                primary = Color(0xff7edaca), onPrimary = Color(0xff00382f),
                primaryContainer = Color(0xff115046), onPrimaryContainer = Color(0xffb0eee1),
                surface = Color(0xff111916),
                surfaceContainerLow = Color(0xff18221e),
                surfaceContainer = Color(0xff212e2a),
                surfaceContainerHigh = Color(0xff293833),
                onSurface = Color(0xffecf4ef), onSurfaceVariant = Color(0xffbfcac5)
            ) else lightColorScheme(
                primary = Color(0xff006c60), onPrimary = Color.White,
                primaryContainer = Color(0xffb0eee1), onPrimaryContainer = Color(0xff00382f),
                surface = Color(0xfff5faf7),
                surfaceContainerLow = Color(0xffeef6f1),
                surfaceContainer = Color(0xffe6efea),
                surfaceContainerHigh = Color(0xffdce8e1),
                onSurface = Color(0xff172420), onSurfaceVariant = Color(0xff45554f)
            )
            CompositionLocalProvider(LocalDarkTheme provides dark) {
                MaterialTheme(colorScheme = colors) { PostSnap(album) }
            }
        }
    }
}

data class RotationSpin(
    val cardId: Long,
    val back: Boolean,
    val newFile: String,
    val nonce: Long,
    val inDetail: Boolean,
    val uptimeMs: Long = SystemClock.uptimeMillis()
)

@OptIn(ExperimentalCoroutinesApi::class)
private val thumbnailDecodeDispatcher = Dispatchers.IO.limitedParallelism(4)

private val tileShape10 = RoundedCornerShape(10.dp)
private val tileShape14 = RoundedCornerShape(14.dp)
private val tileShape18 = RoundedCornerShape(18.dp)
private val gridFadeSpec = spring<Float>(stiffness = Spring.StiffnessMediumLow)
private val gridPlacementSpec = spring(
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntOffset.VisibilityThreshold
)

private object TileDateCache {
    private var locale: Locale = Locale.getDefault()
    private var tzId: String = TimeZone.getDefault().id
    private var fmt: DateFormat = DateFormat.getDateInstance()
    private val cache = HashMap<Long, String>(128)

    @Synchronized
    fun format(millis: Long): String {
        val curLocale = Locale.getDefault()
        val curTz = TimeZone.getDefault().id
        if (curLocale != locale || curTz != tzId) {
            locale = curLocale
            tzId = curTz
            fmt = DateFormat.getDateInstance()
            cache.clear()
        }
        // 15-minute buckets are exact across all world timezones (including +5:30 / +5:45 offsets).
        val bucket = millis / 900_000L
        cache[bucket]?.let { return it }
        if (cache.size > 512) cache.clear()
        return fmt.format(Date(millis)).also { cache[bucket] = it }
    }
}

class ThumbnailCache(maxBytes: Int) {
    private data class Entry(val bitmap: Bitmap, val image: ImageBitmap)
    private val lru = object : LruCache<File, Entry>(maxBytes) {
        override fun sizeOf(key: File, value: Entry) = value.bitmap.byteCount
    }
    fun get(file: File): ImageBitmap? = lru.get(file)?.image
    fun put(file: File, bitmap: Bitmap): ImageBitmap {
        val image = bitmap.asImageBitmap()
        lru.put(file, Entry(bitmap, image))
        return image
    }
    fun remove(file: File) {
        lru.remove(file)
    }
}

class Album(application: Application, val shelf: Shelf) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, (application as PostSnapApp).shelf)
    private val app = application as PostSnapApp
    val reader = app.reader
    internal val matcher = LibraryMatcher(shelf)
    var scanning by mutableStateOf(false)
    var selected by mutableStateOf<Long?>(null)
    var showSettings by mutableStateOf(false)
    var pairing by mutableStateOf<Long?>(null)
    var retake by mutableStateOf<Retake?>(null)
        private set
    fun startRetake(card: Card, back: Boolean) {
        val side = if (back) card.back ?: return else card.front
        retake = Retake(card.id,back,side.file)
    }
    fun finishRetake(replaced: Boolean) {
        val request = retake ?: return
        if (replaced && selected == request.cardId) showBack = request.back
        retake = null
    }
    var editingPhoto by mutableStateOf<Retake?>(null)
        private set
    fun startPhotoEdit(card: Card, back: Boolean) {
        val side = if (back) card.back ?: return else card.front
        editingPhoto = Retake(card.id, back, side.file)
    }
    fun finishPhotoEdit(saved: Boolean) {
        val request = editingPhoto ?: return
        if (saved && selected == request.cardId) showBack = request.back
        editingPhoto = null
    }
    var fromDetail by mutableStateOf(false)
    var showBack by mutableStateOf(false)
    var added by mutableStateOf(emptySet<Long>())
    val thumbnails = ThumbnailCache(
        (Runtime.getRuntime().maxMemory() / 6L)
            .coerceIn(32L * 1024 * 1024, 96L * 1024 * 1024)
            .toInt()
    )
    val preferences = app.getSharedPreferences("layout", 0)
    var columns by mutableIntStateOf(
        preferences.getInt("columns", if (preferences.getBoolean("list", false)) 1 else 2).coerceIn(1, 4)
    )
        private set
    fun updateColumns(count: Int) {
        val clamped = count.coerceIn(1, 4)
        if (clamped == columns) return
        columns = clamped
        preferences.edit().putInt("columns", clamped).apply()
    }
    var themeMode by mutableStateOf(ThemeMode.fromKey(preferences.getString("theme", null)))
        private set
    fun updateTheme(mode: ThemeMode) {
        if (mode == themeMode) return
        themeMode = mode
        preferences.edit().putString("theme", mode.key).apply()
    }
    var scanFilter by mutableStateOf(PhotoFilter.fromKey(preferences.getString("filter", null)))
        private set
    fun updateScanFilter(filter: PhotoFilter) {
        if (filter == scanFilter) return
        scanFilter = filter
        preferences.edit().putString("filter", filter.key).apply()
    }
    val notices = SnackbarHostState()

    fun message(message: String) {
        viewModelScope.launch {
            notices.currentSnackbarData?.dismiss()
            notices.showSnackbar(message)
        }
    }
    fun run(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("Couldn't save. Please try again.") }
    }
    fun <T> launchAsync(block: suspend CoroutineScope.() -> T): Deferred<T> =
        viewModelScope.async(block = block)
    fun open(id: Long, back: Boolean = false) {
        selected = id
        showBack = back
        if (shelf.cards.value.any { it.id == id && it.isNew }) {
            viewModelScope.launch {
                // Defer clearing the "new" badge until after the Card -> Detail hero animation settles.
                delay(380)
                runCatching { shelf.clearNewMark(id) }
            }
        }
    }
    fun delete(card: Card, removed: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                shelf.deleteCard(card)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message("Couldn't delete this postcard. Please try again.")
                return@launch
            }
            thumbnails.remove(shelf.file(card.front,true))
            card.back?.let { thumbnails.remove(shelf.file(it,true)) }
            if (selected == card.id) selected = null
            added -= card.id
            removed()
        }
    }
    fun deleteMany(targets: List<Card>, removed: (Int) -> Unit = {}) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val deleted = try {
                shelf.deleteCards(targets)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message("Couldn't delete selected postcards. Please try again.")
                return@launch
            }
            for (card in deleted) {
                thumbnails.remove(shelf.file(card.front, true))
                card.back?.let { thumbnails.remove(shelf.file(it, true)) }
                if (selected == card.id) selected = null
                added -= card.id
            }
            removed(deleted.size)
        }
    }
    var lastRotation by mutableStateOf<RotationSpin?>(null)
        private set
    private var rotationNonce = 0L

    fun clearRotationSpin() {
        lastRotation = null
    }

    suspend fun rotate(card: Card, back: Boolean, quarterTurnsCw: Int = 1) {
        val side = if (back) card.back ?: return else card.front
        val nextFile = shelf.rotateSide(card, back, quarterTurnsCw) ?: return
        if (!back) thumbnails.remove(shelf.file(side, true))
        lastRotation = RotationSpin(
            cardId = card.id,
            back = back,
            newFile = nextFile,
            nonce = ++rotationNonce,
            inDetail = selected == card.id
        )
    }
    fun closeScanner() {
        scanning = false
        added = emptySet()
        pairing = null
        fromDetail = false
    }
    fun finishPair(saved: Boolean) {
        pairing = null
        if (fromDetail) {
            fromDetail = false
            showBack = true
        }
    }
}

private sealed interface Screen {
    data object Library : Screen
    data class Detail(val cardId: Long) : Screen
    data object Scanner : Screen
    data object Settings : Screen
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PostSnap(album: Album = viewModel()) {
    val cards by album.shelf.cards.collectAsStateWithLifecycle()
    val failure by album.shelf.error.collectAsStateWithLifecycle()
    val detail = cards.firstOrNull { it.id == album.selected }
    val holder = rememberSaveableStateHolder()
    LaunchedEffect(failure) {
        failure?.let {
            album.message(it)
            album.shelf.clearError()
        }
    }
    val camera = album.retake != null || album.fromDetail || (album.scanning && detail == null)
    val screen: Screen = when {
        camera -> Screen.Scanner
        detail != null -> Screen.Detail(detail.id)
        album.showSettings -> Screen.Settings
        else -> Screen.Library
    }
    LaunchedEffect(screen) { album.clearRotationSpin() }
    val haptic = LocalHapticFeedback.current
    var lastDetail by remember { mutableStateOf<Card?>(null) }
    if (detail != null) lastDetail = detail
    var lastEditingPhoto by remember { mutableStateOf<Retake?>(null) }
    if (album.editingPhoto != null) lastEditingPhoto = album.editingPhoto
    var savingPhotoEdit by remember { mutableStateOf(false) }
    val surfaceColor = MaterialTheme.colorScheme.surface
    val background by animateColorAsState(
        if (screen is Screen.Scanner) Color.Black else surfaceColor,
        animationSpec = tween(240),
        label = "screenBackground"
    )
    Surface(Modifier.fillMaxSize(), color = background) {
        Box(Modifier.fillMaxSize()) {
            SharedTransitionLayout {
                val zCounter = remember { floatArrayOf(0f) }
                val activeRouteZ = remember(screen) {
                    zCounter[0] += 2f
                    zCounter[0]
                }
                val screenTransition = updateTransition(targetState = screen, label = "routeTransition")
                val current = screenTransition.currentState
                val target = screenTransition.targetState
                val transitionKind = when {
                    current is Screen.Library && target is Screen.Detail -> RouteTransitionKind.CARD_TO_DETAIL
                    current is Screen.Detail && target is Screen.Library -> RouteTransitionKind.DETAIL_TO_LIBRARY
                    current is Screen.Library && target is Screen.Scanner -> RouteTransitionKind.OPEN_SCANNER
                    current is Screen.Scanner && target is Screen.Library -> RouteTransitionKind.OPEN_ALBUM
                    current == target -> RouteTransitionKind.NONE
                    else -> RouteTransitionKind.OTHER
                }
                screenTransition.AnimatedContent(
                    transitionSpec = {
                        val easing = FastOutSlowInEasing
                        when {
                            // Card -> Detail: shared hero postcard expands cleanly while Detail fades in on top
                            initialState is Screen.Library && targetState is Screen.Detail -> {
                                fadeIn(tween(220, easing = easing))
                                    .togetherWith(fadeOut(tween(160)))
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Detail -> Library: Library enters on top so scrolling/tapping works immediately at t=0ms
                            // without exiting Detail intercepting gestures while the shared hero spring settles.
                            initialState is Screen.Detail && targetState is Screen.Library -> {
                                fadeIn(tween(200, easing = easing))
                                    .togetherWith(fadeOut(tween(150)))
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Library -> Scanner ("Open Scan"): Scan FAB expands smoothly into full-screen Scanner
                            initialState is Screen.Library && targetState is Screen.Scanner -> {
                                fadeIn(tween(220, easing = easing))
                                    .togetherWith(fadeOut(tween(180)))
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Scanner -> Library ("Open Album"): Album glides smoothly up while Scanner recedes gently
                            initialState is Screen.Scanner && targetState is Screen.Library -> {
                                (fadeIn(tween(220, easing = easing)) +
                                    slideInVertically(tween(260, easing = easing)) { it / 12 })
                                    .togetherWith(
                                        fadeOut(tween(200)) +
                                            scaleOut(tween(240, easing = easing), targetScale = 0.95f)
                                    )
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Detail -> Scanner (Retake / Scan back)
                            targetState is Screen.Scanner -> {
                                (fadeIn(tween(220, easing = easing)) +
                                    scaleIn(tween(260, easing = easing), initialScale = 0.94f))
                                    .togetherWith(fadeOut(tween(180)))
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Scanner -> Detail (Open saved card / finish retake)
                            initialState is Screen.Scanner -> {
                                (fadeIn(tween(220, easing = easing)) +
                                    slideInVertically(tween(250, easing = easing)) { it / 14 })
                                    .togetherWith(
                                        fadeOut(tween(180)) +
                                            scaleOut(tween(220, easing = easing), targetScale = 0.95f)
                                    )
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Library -> Settings: clean horizontal slide-in
                            initialState is Screen.Library && targetState is Screen.Settings -> {
                                (slideInHorizontally(tween(240, easing = easing)) { it / 5 } + fadeIn(tween(200)))
                                    .togetherWith(fadeOut(tween(170)))
                                    .apply { targetContentZIndex = activeRouteZ }
                            }
                            // Settings -> Library: clean horizontal slide-out back to Library
                            initialState is Screen.Settings && targetState is Screen.Library -> {
                                fadeIn(tween(200))
                                    .togetherWith(
                                        slideOutHorizontally(tween(200, easing = easing)) { it / 5 } + fadeOut(tween(160))
                                    )
                                    .apply { targetContentZIndex = activeRouteZ - 3f }
                            }
                            else -> (fadeIn(tween(200)) togetherWith fadeOut(tween(160)))
                                .apply { targetContentZIndex = activeRouteZ }
                        }
                    }
                ) { route ->
                    CompositionLocalProvider(
                        LocalSharedTransitionScope provides this@SharedTransitionLayout,
                        LocalAnimatedVisibilityScope provides this,
                        LocalRouteTransitionKind provides transitionKind
                    ) {
                        when (route) {
                            is Screen.Scanner -> {
                                Box(
                                    Modifier
                                        .sharedScannerLaunch(
                                            enabled = transitionKind == RouteTransitionKind.OPEN_SCANNER,
                                            cornerRadius = 20.dp
                                        )
                                        .fillMaxSize()
                                ) {
                                    Scanner(album, cards)
                                }
                            }
                            is Screen.Detail -> {
                                val shown = cards.firstOrNull { it.id == route.cardId }
                                    ?: lastDetail?.takeIf { it.id == route.cardId }
                                if (shown != null) {
                                    BackHandler(enabled = screen == route && album.editingPhoto == null) { album.selected = null }
                                    Box(Modifier.fillMaxSize().background(surfaceColor).safeDrawingPadding()) {
                                        key(shown.id) { Detail(album, shown, cards) }
                                    }
                                }
                            }
                            is Screen.Settings -> {
                                BackHandler(enabled = screen == route && album.editingPhoto == null) { album.showSettings = false }
                                Box(Modifier.fillMaxSize().background(surfaceColor).safeDrawingPadding()) {
                                    SettingsScreen(album, cards) { album.showSettings = false }
                                }
                            }
                            is Screen.Library -> {
                                Box(Modifier.fillMaxSize().background(surfaceColor).safeDrawingPadding()) {
                                    holder.SaveableStateProvider("library") { Library(album, cards) }
                                }
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = album.editingPhoto != null,
                enter = fadeIn(tween(180)) + scaleIn(tween(200, easing = FastOutSlowInEasing), initialScale = 0.96f),
                exit = fadeOut(tween(150)) + scaleOut(tween(160), targetScale = 0.96f)
            ) {
                (album.editingPhoto ?: lastEditingPhoto)?.let { req ->
                    val sourceFile = remember(req.file) { album.shelf.file(Side(req.file)) }
                    CropEditorOverlay(
                        sourceFile = sourceFile,
                        initialQuad = fullFrameQuad,
                        autoQuad = null,
                        initialRotationSteps = 0,
                        initialFilter = PhotoFilter.ORIGINAL,
                        alreadyCropped = true,
                        applyLabel = "Save",
                        busy = savingPhotoEdit,
                        onDismiss = {
                            if (!savingPhotoEdit) album.finishPhotoEdit(false)
                        },
                        onApply = { spec ->
                            if (savingPhotoEdit) return@CropEditorOverlay
                            val untouched = (spec.rotationSteps % 4 == 0) &&
                                spec.forcedRatio == null &&
                                spec.filter == PhotoFilter.ORIGINAL &&
                                isFullFrameQuad(spec.quad)
                            if (untouched) {
                                album.finishPhotoEdit(false)
                                return@CropEditorOverlay
                            }
                            if (!sourceFile.exists()) {
                                album.finishPhotoEdit(false)
                                album.message("Photo unavailable. Please try again.")
                                return@CropEditorOverlay
                            }
                            savingPhotoEdit = true
                            album.run {
                                try {
                                    val result = applyPerspectiveCrop(
                                        sourceFile = sourceFile,
                                        quad = spec.quad,
                                        rotationSteps = spec.rotationSteps,
                                        shelf = album.shelf,
                                        forcedRatio = spec.forcedRatio,
                                        filter = spec.filter,
                                        preserveForcedOrientation = spec.preserveForcedOrientation
                                    )
                                    val latestCards = album.shelf.cards.value.ifEmpty { cards }
                                    val currentCard = latestCards.firstOrNull { it.id == req.cardId }
                                    val currentSide = if (req.back) currentCard?.back else currentCard?.front
                                    if (album.editingPhoto != req || currentCard == null || currentSide?.file != req.file) {
                                        album.shelf.discardStaged(result.staged.file)
                                        if (!result.preview.isRecycled) result.preview.recycle()
                                        album.finishPhotoEdit(false)
                                        album.message("Card changed. Please try again.")
                                        return@run
                                    }
                                    val oldThumb = if (!req.back) album.shelf.file(currentCard.front, true) else null
                                    val needsOcr = (spec.rotationSteps % 4 != 0) ||
                                        !isFullFrameQuad(spec.quad) ||
                                        currentSide.state != "ready"
                                    try {
                                        album.shelf.retakeStaged(
                                            req,
                                            StagedSide(result.staged.file, result.staged.aspect, result.signature, result.preview),
                                            rerunOcr = needsOcr
                                        )
                                    } catch (t: Throwable) {
                                        album.shelf.discardStaged(result.staged.file)
                                        throw t
                                    } finally {
                                        if (!result.preview.isRecycled) result.preview.recycle()
                                    }
                                    oldThumb?.let { album.thumbnails.remove(it) }
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    album.finishPhotoEdit(true)
                                    album.message("Updated ${req.label}")
                                } finally {
                                    savingPhotoEdit = false
                                }
                            }
                        }
                    )
                }
            }
            SnackbarHost(album.notices, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 86.dp))
        }
    }
}

private fun decodeSampledBitmap(path: String, maxSide: Int, preferRgb565: Boolean = false): Bitmap? {
    val opts = BitmapFactory.Options().apply {
        if (preferRgb565) inPreferredConfig = Bitmap.Config.RGB_565
    }
    if (maxSide <= 0) return BitmapFactory.decodeFile(path, opts)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / (sample * 2) >= maxSide) sample *= 2
    opts.inSampleSize = sample
    return BitmapFactory.decodeFile(path, opts)
}

@Composable
internal fun rememberPhoto(
    file: File,
    cache: ThumbnailCache? = null,
    maxSide: Int = 0
): ImageBitmap? = key(file, maxSide) {
    val cached = remember(file, cache) { cache?.get(file) }
    val bitmap by produceState(cached, file, maxSide) {
        if (cached == null) value = withContext(if (cache != null) thumbnailDecodeDispatcher else Dispatchers.IO) {
            cache?.get(file)?.let { return@withContext it }
            val loaded = decodeSampledBitmap(file.path, maxSide, preferRgb565 = cache != null && maxSide == 0)
            if (loaded != null && maxSide == 0 && cache != null) cache.put(file, loaded)
            else loaded?.asImageBitmap()
        }
    }
    bitmap
}

@Composable
internal fun rememberRetainedPhoto(
    key: Any,
    file: File,
    cache: ThumbnailCache? = null,
    maxSide: Int = 0
): Pair<File, ImageBitmap>? {
    val loaded = rememberPhoto(file, cache, maxSide)
    var retained by remember(key) { mutableStateOf<Pair<File, ImageBitmap>?>(null) }
    val current = if (loaded != null) file to loaded else retained
    SideEffect {
        if (loaded != null && retained?.first != file) retained = file to loaded
    }
    return current
}

@Composable
internal fun rememberRotationSpinAngle(
    cardId: Long,
    isBack: Boolean,
    shownFileName: String?,
    lastRotation: RotationSpin?,
    inDetail: Boolean
): Float {
    var appliedNonce by remember(cardId, isBack) {
        mutableLongStateOf(
            if (lastRotation != null && lastRotation.cardId == cardId && lastRotation.back == isBack &&
                lastRotation.inDetail == inDetail && lastRotation.newFile == shownFileName
            ) lastRotation.nonce else 0L
        )
    }
    val anim = remember(cardId, isBack) { Animatable(0f) }
    val pending = lastRotation?.takeIf {
        it.cardId == cardId &&
            it.back == isBack &&
            it.inDetail == inDetail &&
            it.newFile == shownFileName &&
            it.nonce != appliedNonce &&
            (SystemClock.uptimeMillis() - it.uptimeMs) < 2500L
    }
    // Key strictly on immutable inputs so updating appliedNonce never cancels the spring back to 0°.
    LaunchedEffect(cardId, isBack, shownFileName, lastRotation?.nonce) {
        val spin = pending ?: return@LaunchedEffect
        appliedNonce = spin.nonce
        anim.snapTo(anim.value - 90f)
        anim.animateTo(0f, spring(dampingRatio = 0.76f, stiffness = 320f))
    }
    return anim.value + if (pending != null) -90f else 0f
}

@Composable
fun Photo(
    file: File,
    description: String?,
    modifier: Modifier,
    cache: ThumbnailCache? = null,
    maxSide: Int = 0,
    contentScale: ContentScale = ContentScale.Fit
) {
    val image = rememberPhoto(file, cache, maxSide)
    if (image != null) Image(image, description, modifier,
        contentScale = contentScale)
    else Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer))
}

@Composable
internal fun Library(album: Album, cards: List<Card>) {
    val haptic = LocalHapticFeedback.current
    var query by rememberSaveable { mutableStateOf("") }
    var selectedTypeKey by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(listOf<String>()) }
    var encodedCardFilters by rememberSaveable { mutableStateOf(listOf<String>()) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var exportTargets by remember { mutableStateOf<List<Card>?>(null) }
    var editTargetCardId by remember { mutableStateOf<Long?>(null) }
    var editTitleCardId by remember { mutableStateOf<Long?>(null) }
    var confirmBatchDelete by remember { mutableStateOf(false) }

    val editTargetCard = remember(cards, editTargetCardId) {
        editTargetCardId?.let { id -> cards.firstOrNull { it.id == id } }
    }
    val editTitleCard = remember(cards, editTitleCardId) {
        editTitleCardId?.let { id -> cards.firstOrNull { it.id == id } }
    }

    val cardFilters = remember(encodedCardFilters) {
        encodedCardFilters.mapNotNull(CardFilter::decode).distinctBy { it.key }
    }
    fun updateCardFilters(next: List<CardFilter>) {
        encodedCardFilters = next.distinctBy { it.key }.map { it.encode() }
    }
    fun addCardFilter(filter: CardFilter) {
        val clean = filter.cleanValue
        if (clean.isEmpty()) return
        val normalized = filter.copy(value = clean)
        if (cardFilters.none { it.key == normalized.key }) {
            updateCardFilters(cardFilters + normalized)
        }
    }
    fun removeCardFilter(filter: CardFilter) {
        updateCardFilters(cardFilters.filterNot { it.key == filter.key })
    }
    fun toggleCardFilter(filter: CardFilter) {
        if (cardFilters.any { it.key == filter.key }) removeCardFilter(filter)
        else addCardFilter(filter)
    }

    val selectedType = remember(selectedTypeKey) {
        selectedTypeKey.takeIf(String::isNotBlank)?.let(CardType::fromKey)
    }
    val presentTypes = remember(cards) {
        CardType.entries.filter { t -> cards.any { it.cardType == t } }
    }
    LaunchedEffect(presentTypes) {
        if (selectedType != null && selectedType !in presentTypes) selectedTypeKey = ""
    }
    val tags = remember(cards) { cards.flatMap { it.tags }.distinct().sortedBy(::tagKey) }
    LaunchedEffect(tags) { filters = filters.filter { it in tags } }
    val results = remember(cards, selectedType, filters, cardFilters, query) {
        if (selectedType == null && filters.isEmpty() && cardFilters.isEmpty() && query.isBlank()) cards
        else cards.filter { it.matches(query, filters, cardFilters, selectedType) }
    }
    val selectedSet = remember(selectedIds) { selectedIds.toSet() }
    val selectedCards = remember(cards, selectedSet, selectionMode) {
        if (!selectionMode || selectedSet.isEmpty()) emptyList()
        else cards.filter { it.id in selectedSet }
    }
    val allResultsSelected = selectionMode && results.isNotEmpty() && results.all { it.id in selectedSet }

    LaunchedEffect(cards) {
        val valid = cards.mapTo(HashSet()) { it.id }
        val pruned = selectedIds.filter { it in valid }
        if (pruned.size != selectedIds.size) selectedIds = pruned
        if (cards.isEmpty() && selectionMode) {
            selectionMode = false
            selectedIds = emptyList()
        }
    }

    fun exitSelection() {
        selectionMode = false
        selectedIds = emptyList()
    }

    fun enterSelectionWith(cardId: Long) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selectionMode = true
        if (cardId !in selectedIds) selectedIds = selectedIds + cardId
    }

    fun toggleSelection(cardId: Long) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        selectedIds = if (cardId in selectedIds) selectedIds - cardId else selectedIds + cardId
    }

    BackHandler(enabled = selectionMode) { exitSelection() }

    val ready by album.shelf.ready.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val grid = rememberLazyStaggeredGridState()
    val scope = rememberCoroutineScope()
    val newCount = remember(cards) { cards.count { it.isNew } }

    var titleHeightPx by rememberSaveable { mutableIntStateOf(with(density) { 54.dp.roundToPx() }) }
    var headerHeightPx by rememberSaveable {
        mutableIntStateOf(with(density) { (if (tags.isNotEmpty() || cardFilters.isNotEmpty()) 164.dp else 128.dp).roundToPx() })
    }
    var headerOffsetPx by rememberSaveable { mutableFloatStateOf(0f) }
    var snapJob by remember { mutableStateOf<Job?>(null) }

    fun animateHeaderTo(target: Float) {
        snapJob?.cancel()
        if (abs(headerOffsetPx - target) < 0.5f) {
            headerOffsetPx = target
            return
        }
        snapJob = scope.launch {
            animate(
                initialValue = headerOffsetPx,
                targetValue = target,
                animationSpec = tween(180, easing = FastOutSlowInEasing)
            ) { value, _ ->
                headerOffsetPx = value
            }
        }
    }

    fun resetScroll() {
        animateHeaderTo(0f)
        scope.launch { grid.scrollToItem(0) }
    }

    val latestSelectionMode by rememberUpdatedState(selectionMode)
    val latestTitleHeight by rememberUpdatedState(titleHeightPx)
    val headerScrollConnection = remember(grid, scope) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (latestSelectionMode) return Offset.Zero
                val maxCollapse = latestTitleHeight.toFloat()
                if (maxCollapse <= 0f) return Offset.Zero
                val dy = when {
                    consumed.y != 0f -> consumed.y
                    available.y > 0f && headerOffsetPx < 0f -> available.y
                    else -> 0f
                }
                if (dy == 0f) return Offset.Zero
                snapJob?.cancel()
                var next = (headerOffsetPx + dy).coerceIn(-maxCollapse, 0f)
                if (grid.firstVisibleItemIndex == 0) {
                    next = maxOf(next, -grid.firstVisibleItemScrollOffset.toFloat())
                }
                headerOffsetPx = next
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (latestSelectionMode) return Velocity.Zero
                val maxCollapse = latestTitleHeight.toFloat()
                if (maxCollapse <= 0f) return Velocity.Zero
                val current = headerOffsetPx
                if (current <= -maxCollapse + 0.5f || current >= -0.5f) return Velocity.Zero
                val nearTop = grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset < maxCollapse
                val target = if (nearTop || -current < maxCollapse * 0.5f) 0f else -maxCollapse
                animateHeaderTo(target)
                return Velocity.Zero
            }
        }
    }

    val canScrollBackward by remember(grid) { derivedStateOf { grid.canScrollBackward } }

    LaunchedEffect(selectionMode, results.isEmpty(), canScrollBackward) {
        if (selectionMode || results.isEmpty() || !canScrollBackward) {
            animateHeaderTo(0f)
        }
    }

    // Pinch-to-zoom smoothly changes gallery column density (1 ↔ 2 ↔ 3 ↔ 4) without interfering with scrolling.
    val columns = album.columns
    val latestColumns by rememberUpdatedState(columns)
    var pinchScale by remember { mutableFloatStateOf(1f) }
    var pinchingGrid by remember { mutableStateOf(false) }
    val animatedGridScaleState = animateFloatAsState(
        targetValue = if (pinchingGrid) (1f + (pinchScale - 1f) * 0.28f).coerceIn(0.90f, 1.10f) else 1f,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 460f),
        label = "galleryPinchScale"
    )

    val horizontalPad = when (columns) {
        4 -> 8.dp
        3 -> 12.dp
        else -> 14.dp
    }
    val columnGap = when (columns) {
        4 -> 5.dp
        3 -> 8.dp
        2 -> 12.dp
        else -> 0.dp
    }
    val rowGap = when (columns) {
        4 -> 6.dp
        3 -> 10.dp
        2 -> 14.dp
        else -> 16.dp
    }
    val headerTopPad = with(density) { headerHeightPx.toDp() }
    val dividerAlphaState = animateFloatAsState(
        targetValue = if (canScrollBackward) 0.45f else 0f,
        animationSpec = tween(160),
        label = "libraryHeaderDivider"
    )
    val onTileToggleSelect = remember<(Long) -> Unit> { { id -> toggleSelection(id) } }
    val onTileEnterSelect = remember<(Long) -> Unit> { { id -> enterSelectionWith(id) } }
    val onTileEdit = remember<(Long) -> Unit> { { id -> editTargetCardId = id } }
    val onTileExport = remember<(Card) -> Unit> { { card -> exportTargets = listOf(card) } }

    // Only play staggered-grid item placement animations when the column count or result IDs actually
    // change (pinch-zoom, filter, search, add/delete) — never during plain scrolling when
    // LazyVerticalStaggeredGrid internally rebalances column gaps.
    val listSignature = remember(results) { results.map { it.id } }
    var allowGridPlacementAnim by remember { mutableStateOf(false) }
    var gridAnimNonce by remember { mutableIntStateOf(0) }
    var lastAnimColumns by remember { mutableIntStateOf(columns) }
    var lastAnimSignature by remember { mutableStateOf(listSignature) }
    if (columns != lastAnimColumns || listSignature != lastAnimSignature) {
        lastAnimColumns = columns
        lastAnimSignature = listSignature
        allowGridPlacementAnim = true
        gridAnimNonce++
    }
    LaunchedEffect(gridAnimNonce) {
        if (gridAnimNonce > 0) {
            delay(420)
            allowGridPlacementAnim = false
        }
    }

    Box(Modifier.fillMaxSize().nestedScroll(headerScrollConnection)) {
        if (!ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = headerTopPad))
        } else if (results.isEmpty()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(top = headerTopPad, bottom = 82.dp, start = 18.dp, end = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (cards.isEmpty()) {
                    Image(painterResource(R.drawable.ic_postcard), null, Modifier.size(78.dp))
                    Spacer(Modifier.height(20.dp))
                    Text("Your first postcard", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Tap Scan, then tap a card in the frame.",
                        Modifier.padding(top = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text("No postcards found", style = MaterialTheme.typography.titleLarge)
                    TextButton({
                        query = ""
                        filters = emptyList()
                        encodedCardFilters = emptyList()
                    }) { Text("Clear filters") }
                }
            }
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            var activePinch = false
                            var accum = 1f
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    if (!activePinch) {
                                        activePinch = true
                                        pinchingGrid = true
                                        accum = 1f
                                        pinchScale = 1f
                                    }
                                    val zoom = event.calculateZoom()
                                    if (abs(zoom - 1f) > 0.002f) {
                                        accum = (accum * zoom).coerceIn(0.55f, 1.85f)
                                        pinchScale = accum
                                        val cur = latestColumns
                                        if (accum >= 1.24f && cur > 1) {
                                            album.updateColumns(cur - 1)
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            accum = 1f
                                            pinchScale = 1f
                                        } else if (accum <= 0.80f && cur < 4) {
                                            album.updateColumns(cur + 1)
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            accum = 1f
                                            pinchScale = 1f
                                        }
                                    }
                                    event.changes.forEach { it.consume() }
                                } else if (activePinch) {
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                            if (activePinch) {
                                pinchingGrid = false
                                pinchScale = 1f
                            }
                        }
                    }
            ) {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Fixed(columns),
                    state = grid,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val s = animatedGridScaleState.value
                            scaleX = s
                            scaleY = s
                        },
                    contentPadding = PaddingValues(
                        top = headerTopPad + 4.dp,
                        start = horizontalPad,
                        end = horizontalPad,
                        bottom = 108.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(columnGap),
                    verticalItemSpacing = rowGap
                ) {
                    items(results, key = { it.id }) { card ->
                        Tile(
                            album = album,
                            card = card,
                            query = query,
                            columns = columns,
                            selectionMode = selectionMode,
                            selected = selectionMode && card.id in selectedSet,
                            onToggleSelect = onTileToggleSelect,
                            onEnterSelect = onTileEnterSelect,
                            onEdit = onTileEdit,
                            onExport = onTileExport,
                            modifier = Modifier.animateItem(
                                fadeInSpec = if (allowGridPlacementAnim) gridFadeSpec else null,
                                placementSpec = if (allowGridPlacementAnim) gridPlacementSpec else null,
                                fadeOutSpec = gridFadeSpec
                            )
                        )
                    }
                }
            }
        }

        // Scroll-linked collapsible header: Title bar glides smoothly out while Search & Tags dock cleanly at top.
        Box(
            Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .zIndex(2f)
                .libraryHeaderOverlay()
                .clipToBounds()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val offsetY = headerOffsetPx.roundToInt()
                    val visibleHeight = (placeable.height + offsetY).coerceAtLeast(0)
                    layout(placeable.width, visibleHeight) {
                        placeable.place(0, offsetY)
                    }
                }
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(surfaceColor)
                    .onSizeChanged { if (it.height > 0) headerHeightPx = it.height }
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { if (it.height > 0) titleHeightPx = it.height }
                        .graphicsLayer {
                            val h = titleHeightPx
                            val collapseFraction = if (h > 0) (-headerOffsetPx / h.toFloat()).coerceIn(0f, 1f) else 0f
                            alpha = (1f - collapseFraction * 1.25f).coerceIn(0f, 1f)
                        }
                ) {
                    AnimatedContent(
                        targetState = selectionMode,
                        transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(130)) },
                        label = "libraryHeader"
                    ) { selecting ->
                        if (selecting) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 6.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(::exitSelection) {
                                    Icon(Icons.Default.Close, "Cancel selection")
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "${selectedSet.size} selected",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.weight(1f))
                                if (results.isNotEmpty()) {
                                    TextButton(
                                        onClick = {
                                            val resultIds = results.map { it.id }
                                            selectedIds = if (allResultsSelected) {
                                                val drop = resultIds.toSet()
                                                selectedIds.filterNot { it in drop }
                                            } else {
                                                (selectedIds + resultIds).distinct()
                                            }
                                        }
                                    ) {
                                        Text(if (allResultsSelected) "Clear" else "Select all")
                                    }
                                }
                            }
                        } else {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    selectedType?.pluralLabel ?: "Postcards",
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.width(10.dp))
                                Badge(containerColor = MaterialTheme.colorScheme.primaryContainer) {
                                    Text(results.size.toString(), Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                                }
                                Spacer(Modifier.weight(1f))
                                Box {
                                    IconButton(onClick = { menu = true }) {
                                        Icon(Icons.Default.MoreVert, "Library options")
                                    }
                                    DropdownMenu(menu, { menu = false }) {
                                        if (cards.isNotEmpty()) {
                                            DropdownMenuItem(
                                                text = { Text("Select postcards") },
                                                leadingIcon = { Icon(Icons.Default.Check, null) },
                                                onClick = {
                                                    menu = false
                                                    selectionMode = true
                                                }
                                            )
                                        }
                                        if (newCount > 0) {
                                            DropdownMenuItem(
                                                text = { Text("Clear new marks ($newCount)") },
                                                leadingIcon = { ClearMarksIcon(Modifier.size(20.dp)) },
                                                onClick = {
                                                    menu = false
                                                    album.run {
                                                        album.shelf.clearNewMarks()
                                                        album.message("Cleared new marks")
                                                    }
                                                }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Settings") },
                                            leadingIcon = { Icon(Icons.Default.Settings, null, Modifier.size(20.dp)) },
                                            onClick = {
                                                menu = false
                                                album.showSettings = true
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextField(
                        query,
                        { query = it; resetScroll() },
                        Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(32.dp),
                        placeholder = { Text("Search postcards") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton({ query = ""; resetScroll() }) {
                                Icon(Icons.Default.Close, "Clear search")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        )
                    )
                    val hasFieldFilters = cardFilters.isNotEmpty()
                    Box(contentAlignment = Alignment.Center) {
                        FilledTonalIconButton(
                            onClick = {
                                focus.clearFocus()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showFilterSheet = true
                            },
                            modifier = Modifier.size(52.dp).semantics { contentDescription = "Filter postcards" },
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (hasFieldFilters) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = if (hasFieldFilters) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        ) {
                            FilterListIcon(Modifier.size(21.dp))
                        }
                        if (hasFieldFilters) {
                            Badge(
                                modifier = Modifier.align(Alignment.TopEnd).offset(x = (-1).dp, y = 1.dp),
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ) {
                                Text(cardFilters.size.toString(), fontSize = 10.sp)
                            }
                        }
                    }
                }
                if (presentTypes.size > 1 || selectedType != null || tags.isNotEmpty() || cardFilters.isNotEmpty()) {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
                        item(key = "__all__") {
                            TagBadge("All", selectedType == null && filters.isEmpty() && cardFilters.isEmpty()) {
                                selectedTypeKey = ""
                                filters = emptyList()
                                encodedCardFilters = emptyList()
                                resetScroll()
                            }
                        }
                        if (presentTypes.size > 1 || selectedType != null) {
                            items(presentTypes, key = { "type:${it.key}" }) { type ->
                                TagBadge(type.label, selectedType == type) {
                                    selectedTypeKey = if (selectedType == type) "" else type.key
                                    resetScroll()
                                }
                            }
                        }
                        items(cardFilters, key = { "filter:${it.key}" }) { filter ->
                            RemovableFilterBadge(
                                text = filter.chipLabel,
                                modifier = Modifier.animateItem(),
                                onRemove = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    removeCardFilter(filter)
                                    resetScroll()
                                }
                            )
                        }
                        items(tags, key = { "tag:$it" }) { tag ->
                            TagBadge(if (tag == "All") "#All" else tag, tag in filters) {
                                filters = if (tag in filters) filters - tag else filters + tag
                                resetScroll()
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.height(10.dp))
                }
                HorizontalDivider(
                    modifier = Modifier.graphicsLayer { alpha = dividerAlphaState.value },
                    color = MaterialTheme.colorScheme.outlineVariant
                )
            }
        }

        // Bottom Scan FAB (normal) ↔ Floating Batch Action Bar (selection mode)
        AnimatedVisibility(
            visible = !selectionMode,
            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.88f),
            exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.88f),
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)
        ) {
            ExtendedFloatingActionButton(
                onClick = {
                    focus.clearFocus()
                    query = ""; selectedTypeKey = ""; filters = emptyList(); encodedCardFilters = emptyList()
                    resetScroll()
                    album.scanning = true
                },
                modifier = Modifier.sharedScannerLaunch(cornerRadius = 18.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = { ScanIcon() },
                text = { Text("Scan") }
            )
        }

        AnimatedVisibility(
            visible = selectionMode,
            enter = slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 6.dp
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val hasSelection = selectedCards.isNotEmpty()
                    FilledTonalButton(
                        onClick = { exportTargets = selectedCards },
                        enabled = hasSelection,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (hasSelection) "Share (${selectedCards.size})" else "Share")
                    }
                    FilledTonalButton(
                        onClick = { confirmBatchDelete = true },
                        enabled = hasSelection,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Default.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (hasSelection) "Delete (${selectedCards.size})" else "Delete")
                    }
                }
            }
        }
    }

    if (showFilterSheet) {
        LibraryFilterSheet(
            cards = cards,
            query = query,
            tagFilters = filters,
            activeFilters = cardFilters,
            onToggleFilter = { filter ->
                toggleCardFilter(filter)
                resetScroll()
            },
            onAddFilter = { filter ->
                addCardFilter(filter)
                resetScroll()
            },
            onRemoveFilter = { filter ->
                removeCardFilter(filter)
                resetScroll()
            },
            onClearAll = {
                encodedCardFilters = emptyList()
                resetScroll()
            },
            onDismiss = { showFilterSheet = false }
        )
    }

    editTargetCard?.let { target ->
        PostcardEditSheet(
            card = target,
            album = album,
            onEditPhoto = { isBack -> album.startPhotoEdit(target, isBack) },
            onEditTitle = { editTitleCardId = target.id },
            onScanBack = {
                album.pairing = target.id
                album.fromDetail = true
            },
            onRetake = { isBack -> album.startRetake(target, isBack) },
            onDelete = { album.delete(target) },
            onDismiss = { editTargetCardId = null }
        )
    }

    editTitleCard?.let { target ->
        var titleDraft by remember(target.id) { mutableStateOf(target.title) }
        val fallback = target.name.trim().ifBlank { target.company.trim() }
        AlertDialog(
            onDismissRequest = { editTitleCardId = null },
            title = { Text("Edit title") },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it.take(80) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Title (optional)") },
                    placeholder = {
                        Text(
                            if (fallback.isNotEmpty()) "Leave blank to use \"$fallback\""
                            else "Leave blank for no title",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    trailingIcon = {
                        if (titleDraft.isNotEmpty()) {
                            IconButton({ titleDraft = "" }) { Icon(Icons.Default.Close, "Clear title") }
                        }
                    }
                )
            },
            dismissButton = {
                TextButton({ editTitleCardId = null }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton({
                    val clean = titleDraft
                    editTitleCardId = null
                    album.run { album.shelf.edit(target.id, title = clean) }
                }) { Text("Save") }
            }
        )
    }

    exportTargets?.let { targets ->
        ExportSheet(
            cards = targets,
            album = album,
            onDismiss = { exportTargets = null },
            onDone = { msg ->
                exportTargets = null
                if (selectionMode) exitSelection()
                album.message(msg)
            }
        )
    }

    if (confirmBatchDelete && selectedCards.isNotEmpty()) {
        val count = selectedCards.size
        AlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            title = { Text(if (count == 1) "Delete postcard?" else "Delete $count postcards?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        selectedCards.take(3).forEach { card ->
                            Photo(
                                album.shelf.file(card.front, true),
                                card.label,
                                Modifier
                                    .size(64.dp, 46.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                album.thumbnails
                            )
                        }
                        if (count > 3) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.size(46.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        "+${count - 3}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        if (count == 1) "This permanently deletes the whole postcard, including both sides, text and contact details saved with it."
                        else "This permanently deletes $count postcards, including all sides, text and contact details saved with them."
                    )
                }
            },
            dismissButton = {
                TextButton({ confirmBatchDelete = false }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton({
                    val batch = selectedCards.toList()
                    confirmBatchDelete = false
                    album.deleteMany(batch) { deletedCount ->
                        exitSelection()
                        album.message(
                            if (deletedCount == 1) "Deleted 1 postcard"
                            else "Deleted $deletedCount postcards"
                        )
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        )
    }
}

@Composable
private fun TagBadge(text: String, selected: Boolean, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.heightIn(min = 48.dp).clickable(onClick = click).padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(16.dp))
            .background(if (selected) colors.primaryContainer else colors.surfaceContainer)
            .heightIn(min = 24.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected) Icon(Icons.Default.Check, "Selected", Modifier.size(15.dp).padding(end = 2.dp))
            Text(text, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun RemovableFilterBadge(
    text: String,
    modifier: Modifier = Modifier,
    onRemove: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onRemove)
            .padding(horizontal = 3.dp)
            .semantics { contentDescription = "Remove filter $text" },
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(colors.primaryContainer)
                .border(1.dp, colors.primary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                .heightIn(min = 26.dp)
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp)
            )
            Icon(
                Icons.Default.Close,
                contentDescription = "Remove filter",
                modifier = Modifier.size(14.dp),
                tint = colors.onPrimaryContainer
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LibraryFilterSheet(
    cards: List<Card>,
    query: String,
    tagFilters: List<String>,
    activeFilters: List<CardFilter>,
    onToggleFilter: (CardFilter) -> Unit,
    onAddFilter: (CardFilter) -> Unit,
    onRemoveFilter: (CardFilter) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var selectedField by remember { mutableStateOf(FilterField.COMPANY) }
    var draft by remember(selectedField) { mutableStateOf("") }
    val activeKeys = remember(activeFilters) { activeFilters.mapTo(HashSet()) { it.key } }
    val allOptions = remember(cards, selectedField) { filterOptionsFor(cards, selectedField) }
    val filteredOptions = remember(allOptions, draft) {
        if (draft.isBlank()) allOptions
        else allOptions.filter { substringMatches(it.value, draft) }
    }
    val pendingDraftFilter = remember(selectedField, draft) {
        draft.trim().takeIf(String::isNotEmpty)?.let { CardFilter(selectedField, it) }
    }
    val pendingMatchCount = remember(cards, pendingDraftFilter) {
        if (pendingDraftFilter == null) 0 else cards.count { pendingDraftFilter.matches(it) }
    }
    val effectiveFilters = remember(activeFilters, pendingDraftFilter) {
        if (pendingDraftFilter == null || pendingDraftFilter.key in activeKeys) activeFilters
        else activeFilters + pendingDraftFilter
    }
    val previewMatchCount = remember(cards, query, tagFilters, effectiveFilters) {
        cards.count { it.matches(query, tagFilters, effectiveFilters) }
    }

    fun submitDraft() {
        val pending = pendingDraftFilter ?: return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onAddFilter(pending)
        draft = ""
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (activeFilters.isEmpty()) "Filter postcards" else "Filter postcards (${activeFilters.size})",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium
                )
                if (activeFilters.isNotEmpty()) {
                    TextButton(onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClearAll()
                    }) {
                        Text("Clear all")
                    }
                }
                IconButton(onDismiss) {
                    Icon(Icons.Default.Close, "Close filters")
                }
            }

            if (activeFilters.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (filter in activeFilters) {
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onRemoveFilter(filter)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                        ) {
                            Row(
                                Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    filter.chipLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 220.dp)
                                )
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Remove ${filter.chipLabel}",
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }

            // Field selector strip (Company / Department / Job title / Name / Contact / Address)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(FilterField.entries, key = { it.name }) { field ->
                    val selected = selectedField == field
                    val activeInField = activeFilters.count { it.field == field }
                    val label = if (activeInField > 0) "${field.label} ($activeInField)" else field.label
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            selectedField = field
                        },
                        label = { Text(label) }
                    )
                }
            }

            // Quick search / custom value add bar
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            selectedField.placeholder,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    maxLines = 1,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitDraft() }),
                    trailingIcon = {
                        if (draft.isNotEmpty()) {
                            IconButton({ draft = "" }) {
                                Icon(Icons.Default.Close, "Clear filter input")
                            }
                        }
                    }
                )
                Button(
                    onClick = ::submitDraft,
                    enabled = draft.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text("Add")
                }
            }

            // Pickable substring action + existing values for the chosen field
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (pendingDraftFilter != null && pendingDraftFilter.key !in activeKeys) {
                    Surface(
                        onClick = ::submitDraft,
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                "Contains \"${pendingDraftFilter.cleanValue}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Text(
                                "· $pendingMatchCount",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f)
                            )
                        }
                    }
                }
                if (filteredOptions.isEmpty()) {
                    if (pendingDraftFilter == null) {
                        Text(
                            "No saved ${selectedField.label.lowercase()} values yet — type any keyword above to match.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (option in filteredOptions) {
                            val candidate = CardFilter(selectedField, option.value)
                            val isSelected = candidate.key in activeKeys
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleFilter(candidate)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        option.value,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 220.dp)
                                    )
                                    if (option.count > 1) {
                                        Text(
                                            option.count.toString(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    if (pendingDraftFilter != null && pendingDraftFilter.key !in activeKeys) {
                        onAddFilter(pendingDraftFilter)
                    }
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp),
                contentPadding = PaddingValues(vertical = 13.dp)
            ) {
                val countLabel = if (previewMatchCount == 1) "1 postcard" else "$previewMatchCount postcards"
                Text(
                    if (pendingDraftFilter != null && pendingDraftFilter.key !in activeKeys) "Apply & show $countLabel"
                    else "Show $countLabel",
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    album: Album,
    card: Card,
    query: String,
    columns: Int,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: (Long) -> Unit,
    onEnterSelect: (Long) -> Unit,
    onEdit: (Long) -> Unit,
    onExport: (Card) -> Unit,
    modifier: Modifier = Modifier
) {
    val backHit = remember(query, card) {
        if (query.isBlank()) return@remember false
        val needle = normalize(query)
        card.back != null && needle in normalize(card.back.text) &&
            needle !in normalize(card.front.text + card.label)
    }
    val subtitle = remember(card.created) { TileDateCache.format(card.created) }
    val thumbnail = remember(card.front.file) { album.shelf.file(card.front, true) }
    val thumbLoaded = rememberRetainedPhoto(card.id, thumbnail, album.thumbnails)
    val thumbSpin = if (album.lastRotation?.cardId == card.id) {
        rememberRotationSpinAngle(
            cardId = card.id,
            isBack = false,
            shownFileName = thumbLoaded?.first?.name?.removePrefix("small-"),
            lastRotation = album.lastRotation,
            inDetail = false
        )
    } else 0f
    val aspectState = animateFloatAsState(
        targetValue = card.front.aspect.coerceAtLeast(0.1f),
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
        label = "tileAspect"
    )
    var options by remember { mutableStateOf(false) }

    val cardCorner = when (columns) {
        4 -> 10.dp
        3 -> 14.dp
        else -> 18.dp
    }
    val cardShape = when (columns) {
        4 -> tileShape10
        3 -> tileShape14
        else -> tileShape18
    }
    val maxTileHeight = when (columns) {
        1 -> 380.dp
        2 -> 320.dp
        3 -> 220.dp
        else -> 160.dp
    }
    val tileScaleState = animateFloatAsState(
        targetValue = if (selectionMode && selected) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 480f),
        label = "tileSelectScale"
    )
    val selectedBorder = if (selectionMode && selected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else null

    Surface(
        modifier = modifier
            .graphicsLayer {
                val s = tileScaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(cardShape)
            .combinedClickable(
                onClick = {
                    if (selectionMode) onToggleSelect(card.id)
                    else album.open(card.id, backHit)
                },
                onLongClickLabel = if (selectionMode) "Toggle selection" else "Select postcards",
                onLongClick = {
                    if (selectionMode) onToggleSelect(card.id)
                    else onEnterSelect(card.id)
                }
            ),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = selectedBorder
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().heightIn(max = maxTileHeight)) {
                // Measure the caption first; single-pass layout reads aspectState without subcomposition.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .layout { measurable, constraints ->
                            val w = constraints.maxWidth
                            val aspect = aspectState.value
                            val targetH = if (w > 0 && w != Constraints.Infinity) {
                                (w / aspect).roundToInt().coerceIn(1, constraints.maxHeight)
                            } else {
                                constraints.maxHeight
                            }
                            val placeable = measurable.measure(Constraints.fixed(w, targetH))
                            layout(placeable.width, placeable.height) {
                                placeable.place(0, 0)
                            }
                        }
                ) {
                    val frame = Modifier
                        .sharedCardHero(card.id, cornerRadius = cardCorner)
                        .fillMaxSize()
                        .clip(cardShape)
                    val img = thumbLoaded?.second
                    if (img != null) {
                        Image(
                            img,
                            card.label,
                            if (thumbSpin != 0f) {
                                frame.graphicsLayer {
                                    rotationZ = thumbSpin
                                    val frac = (abs(thumbSpin) % 90f) / 90f
                                    val s = 1f - 0.08f * kotlin.math.sin(frac * kotlin.math.PI).toFloat()
                                    scaleX = s
                                    scaleY = s
                                }
                            } else frame,
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Box(frame.background(MaterialTheme.colorScheme.surfaceContainer))
                    }
                }
                val heading = card.displayTitle
                when {
                    columns <= 2 -> {
                        Column(Modifier.fillMaxWidth().padding(start = 9.dp, end = 4.dp, top = 6.dp, bottom = 7.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                if (heading.isNotEmpty()) {
                                    Text(
                                        heading,
                                        Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = FontWeight.Medium
                                    )
                                } else {
                                    Text(
                                        subtitle,
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!selectionMode) {
                                    Box(
                                        Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .semantics { contentDescription = "Card options for ${card.label}" }
                                            .clickable { options = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            null,
                                            Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            if (heading.isNotEmpty()) {
                                Text(
                                    subtitle,
                                    Modifier.padding(end = 5.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (card.tags.isNotEmpty()) Text(
                                card.tags.first() + if (card.tags.size > 1) "  +" + (card.tags.size - 1) else "",
                                Modifier.padding(top = 4.dp, end = 5.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    columns == 3 -> {
                        if (heading.isNotEmpty()) {
                            Text(
                                heading,
                                Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 5.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Newly added postcard indicator dot in the top-left corner (clearable in 1 tap from top-right menu)
            AnimatedVisibility(
                visible = card.isNew && !selectionMode,
                enter = fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.7f),
                exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.7f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(if (columns >= 3) 6.dp else 9.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.92f)),
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .size(if (columns >= 3) 9.dp else 10.dp)
                        .semantics { contentDescription = "New postcard" }
                ) {}
            }

            // Gallery-style selection check indicator in the top-right corner during multi-select
            AnimatedVisibility(
                visible = selectionMode,
                enter = fadeIn(tween(140)) + scaleIn(tween(150), initialScale = 0.7f),
                exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.7f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(if (columns >= 3) 5.dp else 8.dp)
            ) {
                val badgeSize = if (columns >= 3) 20.dp else 24.dp
                Box(
                    Modifier
                        .size(badgeSize)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else Color(0x66000000)
                        )
                        .border(
                            1.5.dp,
                            if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.9f),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(
                            Icons.Default.Check,
                            "Selected",
                            Modifier.size(if (columns >= 3) 13.dp else 15.dp),
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
    if (options && !selectionMode) {
        val context = LocalContext.current
        val contactActions = remember(card.methods) {
            card.methods.filter { it.type != ContactType.ADDRESS && !it.isFax }
        }
        val sheetSubtitle = buildList {
            if (card.title.isNotBlank() && card.name.isNotBlank()) add(card.name)
            else if (card.title.isBlank() && card.name.isNotBlank() && card.company.isNotBlank()) add(card.company)
            add(if (card.back != null) "Both sides" else "Front only")
        }.joinToString(" · ")
        CardOptionsSheet(
            close = { options = false },
            onDelete = { album.delete(card) },
            preview = { mod -> Photo(thumbnail, card.label, mod, album.thumbnails, contentScale = ContentScale.Crop) },
            title = card.label,
            subtitle = sheetSubtitle
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CardQuickTile(
                    label = if (card.back != null) "Front" else "Open",
                    icon = { FlipCardIcon(Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f)
                ) { options = false; album.open(card.id) }
                if (card.back != null) {
                    CardQuickTile(
                        label = "Back",
                        icon = { FlipCardIcon(Modifier.size(19.dp)) },
                        modifier = Modifier.weight(1f)
                    ) { options = false; album.open(card.id, true) }
                }
                CardQuickTile(
                    label = "Edit",
                    icon = { Icon(Icons.Default.Edit, null, Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f)
                ) { options = false; onEdit(card.id) }
                CardQuickTile(
                    label = "Share",
                    icon = { Icon(Icons.Default.Share, null, Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f)
                ) { options = false; onExport(card) }
            }
            if (contactActions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        if (card.name.isNotBlank()) "Contact ${card.name}" else "Quick contact",
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    CardActionGroup {
                        contactActions.forEachIndexed { index, method ->
                            if (index > 0) {
                                HorizontalDivider(
                                    Modifier.padding(start = 56.dp, end = 14.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                )
                            }
                            ContactQuickActionRow(
                                method = method,
                                onCopy = {
                                    options = false
                                    copyToClipboard(context, method.value, method.platform)
                                    album.message("Copied ${method.platform}")
                                }
                            ) {
                                options = false
                                openContactMethod(context, method, album::message)
                            }
                        }
                    }
                }
            }
        }
    }
}
