package app.postsnap

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val coreContactSlots = listOf(ContactType.PHONE, ContactType.EMAIL, ContactType.WEBSITE)

private data class PickRequest(
    val target: PickTarget,
    val initialValue: String = "",
    val editingIndex: Int? = null,
    val multiSelect: Boolean = false,
    val platformLabel: String = "",
    val onPickedOverride: ((String) -> Unit)? = null
)

private data class SocialEditorRequest(
    val initialPlatform: String = "WhatsApp",
    val initialValue: String = "",
    val editingIndex: Int? = null
)

private data class CardFieldEditorRequest(
    val existing: CardField? = null,
    val initialKey: String = "",
    val initialLabel: String = "",
    val initialValue: String = "",
    val isPrimaryIdentity: Boolean = false
)

private fun identityKeyFor(target: PickTarget): String? = when (target) {
    PickTarget.NAME -> "name"
    PickTarget.ROLE -> "role"
    PickTarget.DEPARTMENT -> "department"
    PickTarget.COMPANY -> "company"
    else -> null
}

private const val ADD_EXTRA_FIELD_SENTINEL = "__ADD_EXTRA__"

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Detail(album: Album, card: Card, cards: List<Card>) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val topBarHeight = 56.dp
    // Only render the title heading when the user explicitly filled a title.
    val explicitTitle = card.title.trim()
    val titleSlotHeight = if (explicitTitle.isNotEmpty()) 52.dp else 12.dp
    val topBarPx = with(density) { topBarHeight.toPx() }
    val titleSlotPx = with(density) { titleSlotHeight.toPx() }
    val heroAtRest by remember { derivedStateOf { scrollState.value == 0 } }
    var editor by rememberSaveable { mutableStateOf("") }
    var editingTargetName by rememberSaveable { mutableStateOf("") }
    var editingMethodIndex by rememberSaveable { mutableIntStateOf(-1) }
    var editingFieldKey by rememberSaveable { mutableStateOf("") }
    var inlineDraft by rememberSaveable { mutableStateOf("") }
    var savingInline by remember { mutableStateOf(false) }
    var pickRequest by remember { mutableStateOf<PickRequest?>(null) }
    var socialRequest by remember { mutableStateOf<SocialEditorRequest?>(null) }
    var fieldRequest by remember { mutableStateOf<CardFieldEditorRequest?>(null) }
    var activeBarcode by remember { mutableStateOf<CardBarcode?>(null) }
    var cardTypeMenu by remember { mutableStateOf(false) }
    var addFieldSheet by remember { mutableStateOf(false) }
    var selectToFill by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var editingCard by remember { mutableStateOf(false) }

    val back = album.showBack
    val side = if (back) card.back else card.front
    var textExpanded by rememberSaveable(card.id, back) { mutableStateOf(false) }
    val frontThumb = remember(card.front.file) {
        album.thumbnails.get(album.shelf.file(card.front, true))
    }
    val frontLoaded = rememberRetainedPhoto(card.id to false, album.shelf.file(card.front), maxSide = 2048)
    val backLoaded = card.back?.let { rememberRetainedPhoto(card.id to true, album.shelf.file(it), maxSide = 2048) }
    val frontImage = frontLoaded?.second ?: frontThumb
    val backImage = backLoaded?.second
    val frontSpin = rememberRotationSpinAngle(
        cardId = card.id,
        isBack = false,
        shownFileName = frontLoaded?.first?.name,
        lastRotation = album.lastRotation,
        inDetail = true
    )
    val backSpin = rememberRotationSpinAngle(
        cardId = card.id,
        isBack = true,
        shownFileName = backLoaded?.first?.name,
        lastRotation = album.lastRotation,
        inDetail = true
    )
    val frontText = card.front.text
    val backText = card.back?.text.orEmpty()
    val hasCardText = frontText.isNotBlank() || backText.isNotBlank()

    val editingTarget = PickTarget.entries.firstOrNull { it.name == editingTargetName }
    fun startInline(target: PickTarget, initial: String, index: Int = -1, fieldKey: String = "") {
        editingTargetName = target.name
        editingMethodIndex = index
        editingFieldKey = fieldKey
        inlineDraft = initial
    }
    fun cancelInline() {
        editingTargetName = ""
        editingMethodIndex = -1
        editingFieldKey = ""
        inlineDraft = ""
    }
    fun primaryIdentityValue(target: PickTarget): String = when (target) {
        PickTarget.NAME -> card.name
        PickTarget.ROLE -> card.role
        PickTarget.DEPARTMENT -> card.department
        PickTarget.COMPANY -> card.company
        else -> ""
    }
    fun startAddFlexibleIdentity(target: PickTarget) {
        if (primaryIdentityValue(target).isBlank()) {
            startInline(target, "")
        } else {
            startInline(target, "", fieldKey = ADD_EXTRA_FIELD_SENTINEL)
        }
    }
    fun copyText(value: String, label: String = "Copied") {
        if (value.isBlank()) return
        copyToClipboard(context, value)
        album.message(label)
    }
    fun replaceMethod(index: Int, next: ContactMethod?) {
        val existing = card.methods.getOrNull(index) ?: return
        savingInline = true
        album.run {
            try {
                album.shelf.replaceMethod(card.id, existing, next)
                cancelInline()
            } finally { savingInline = false }
        }
    }
    fun toggleMethod(method: ContactMethod) {
        album.run { album.shelf.toggleMethod(card.id, method) }
    }
    fun applyValue(
        target: PickTarget,
        rawValue: String,
        editingIndex: Int? = null,
        platformLabel: String = "",
        notify: Boolean = false,
        appendIdentity: Boolean = false
    ) {
        val clean = rawValue.trim()
        val idKey = identityKeyFor(target)
        when {
            target == PickTarget.TITLE -> {
                savingInline = true
                album.run {
                    try {
                        album.shelf.edit(card.id, title = clean)
                        cancelInline()
                        if (notify) album.message("Saved to Title")
                    } finally { savingInline = false }
                }
            }
            idKey != null -> {
                savingInline = true
                album.run {
                    try {
                        if (appendIdentity) {
                            if (clean.isNotEmpty()) {
                                album.shelf.addFlexibleValue(card.id, idKey, clean)
                                if (notify) album.message("Added to ${target.title}")
                            }
                        } else if (clean.isEmpty()) {
                            album.shelf.removePrimaryIdentity(card.id, idKey)
                        } else {
                            when (target) {
                                PickTarget.NAME -> album.shelf.edit(card.id, name = clean)
                                PickTarget.ROLE -> album.shelf.edit(card.id, role = clean)
                                PickTarget.DEPARTMENT -> album.shelf.edit(card.id, department = clean)
                                PickTarget.COMPANY -> album.shelf.edit(card.id, company = clean)
                                else -> Unit
                            }
                            if (notify) album.message("Saved to ${target.title}")
                        }
                        cancelInline()
                    } finally { savingInline = false }
                }
            }
            target == PickTarget.NOTES -> {
                savingInline = true
                val nextNotes = if (notify && card.notes.isNotBlank() && clean.isNotEmpty())
                    card.notes.trimEnd() + "\n" + clean else clean
                album.run {
                    try {
                        album.shelf.edit(card.id, notes = nextNotes)
                        cancelInline()
                        if (notify) album.message("Added to Notes")
                    } finally { savingInline = false }
                }
            }
            else -> {
                val type = target.contactType ?: return
                val resolved = when {
                    target == PickTarget.FAX -> ContactMethod(ContactType.OTHER, clean, label = "Fax")
                    platformLabel.isNotBlank() -> socialMethodFor(platformLabel, clean)
                    else -> ContactMethod(type, clean)
                }
                if (editingIndex != null && editingIndex in card.methods.indices) {
                    val existing = card.methods[editingIndex]
                    val updated = if (clean.isEmpty()) null else {
                        if (target == PickTarget.FAX || platformLabel.isNotBlank()) resolved
                        else existing.copy(type = type, value = clean)
                    }
                    replaceMethod(editingIndex, updated)
                } else if (clean.isNotEmpty()) {
                    savingInline = true
                    album.run {
                        try {
                            album.shelf.addMethod(card.id, resolved)
                            cancelInline()
                            if (notify) album.message("Added to ${resolved.platform}")
                        } finally { savingInline = false }
                    }
                } else {
                    cancelInline()
                }
            }
        }
    }
    fun scan() {
        if (card.back == null) {
            album.pairing = card.id
            album.fromDetail = true
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frontAspect = card.front.aspect.coerceAtLeast(0.1f)
        val backAspect = (card.back?.aspect ?: frontAspect).coerceAtLeast(0.1f)
        val heroWidth = (maxWidth - 32.dp).coerceAtLeast(1.dp)
        val heroHeight by animateDpAsState(
            targetValue = minOf(396.dp, maxOf(heroWidth / frontAspect, heroWidth / backAspect)),
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
            label = "detailHeroHeight"
        )
        val heroHeightPx = with(density) { heroHeight.toPx() }
        val collapseSpanPx = (heroHeightPx + titleSlotPx).coerceAtLeast(1f)
        val defaultFling = ScrollableDefaults.flingBehavior()
        val flingDecay = rememberSplineBasedDecay<Float>()
        val latestCollapseSpan by rememberUpdatedState(collapseSpanPx)
        // Magnetic snap FlingBehavior: carries user velocity straight into either expanded (0)
        // or fully docked Top Bar (collapseSpanPx) whenever a scroll or fling would rest in between.
        val heroSnapFling = remember(scrollState, defaultFling, flingDecay) {
            object : FlingBehavior {
                override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                    val maxScroll = scrollState.maxValue.toFloat()
                    val endTarget = minOf(latestCollapseSpan, maxScroll)
                    if (endTarget < 24f) {
                        return with(defaultFling) { performFling(initialVelocity) }
                    }
                    val cur = scrollState.value.toFloat()
                    val predicted = flingDecay.calculateTargetValue(cur, initialVelocity)
                    val restsInTransition = predicted > 0.5f && predicted < endTarget - 0.5f
                    if (!restsInTransition) {
                        return with(defaultFling) { performFling(initialVelocity) }
                    }
                    val snapTarget = when {
                        initialVelocity > 260f -> endTarget
                        initialVelocity < -260f -> 0f
                        else -> if (predicted >= endTarget * 0.45f) endTarget else 0f
                    }
                    var prev = cur
                    animate(
                        initialValue = cur,
                        targetValue = snapTarget,
                        initialVelocity = initialVelocity.coerceIn(-2400f, 2400f),
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f)
                    ) { value, _ ->
                        val delta = value - prev
                        if (delta != 0f) {
                            scrollBy(delta)
                            prev = value
                        }
                    }
                    return 0f
                }
            }
        }
        val cardCollapsed by remember(collapseSpanPx) {
            derivedStateOf { scrollState.value > collapseSpanPx * 0.72f }
        }

        // Exact visible card box inside PostcardFaces for the active face (handles landscape, portrait, and square)
        val activeAspect = if (back && card.back != null) backAspect else frontAspect
        val actualCardW = minOf(heroWidth, heroHeight * activeAspect)
        val actualCardH = actualCardW / activeAspect
        val miniScale = minOf(40.dp / actualCardW, 30.dp / actualCardH).coerceIn(0.06f, 0.30f)
        val shrunkCardW = actualCardW * miniScale

        val startCenterXPx = with(density) { (maxWidth / 2).toPx() }
        val startCenterYPx = topBarPx + heroHeightPx / 2f
        val endCenterXPx = with(density) { (52.dp + shrunkCardW / 2).toPx() }
        val endCenterYPx = topBarPx / 2f

        val collapsedTitleScale = 0.82f
        val collapsedTitleX = 52.dp + shrunkCardW + 10.dp
        val expandedTitleMaxPx = with(density) { (maxWidth - 32.dp).coerceAtLeast(100.dp).toPx() }
        val collapsedTitleMaxPx = with(density) {
            ((maxWidth - collapsedTitleX - 100.dp) / collapsedTitleScale).coerceAtLeast(100.dp).toPx()
        }
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val minEdgeXPx = with(density) { 16.dp.toPx() }
        val collapsedXPx = with(density) { collapsedTitleX.toPx() }

        // 1. Solid Top Bar (clips scrolled cards underneath)
        Column(
            Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(topBarHeight)
                .zIndex(2f)
                .background(MaterialTheme.colorScheme.surface)
                .detailContentTransition(
                    enter = fadeIn(tween(220, delayMillis = 40)),
                    exit = fadeOut(tween(120))
                )
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton({ album.selected = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = { editingCard = true },
                    modifier = Modifier.semantics { contentDescription = "Edit postcard" }
                ) {
                    Icon(
                        Icons.Default.Edit,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { exporting = true },
                    modifier = Modifier.semantics { contentDescription = "Export postcard" }
                ) {
                    Icon(
                        Icons.Default.Share,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            HorizontalDivider(
                Modifier.graphicsLayer {
                    val p = (scrollState.value.toFloat() / collapseSpanPx).coerceIn(0f, 1f)
                    alpha = ((p - 0.78f) / 0.22f).coerceIn(0f, 1f) * 0.45f
                },
                color = MaterialTheme.colorScheme.outlineVariant
            )
        }

        // 2. Single continuous Postcard gliding & shrinking smoothly right into the Top Bar slot beside Back
        Box(
            Modifier
                .align(Alignment.TopStart)
                .zIndex(3f)
                .padding(top = topBarHeight, start = 16.dp, end = 16.dp)
                .fillMaxWidth()
                .height(heroHeight)
                .graphicsLayer {
                    val p = (scrollState.value.toFloat() / collapseSpanPx).coerceIn(0f, 1f)
                    if (p > 0f) {
                        val scaleT = p * (1.45f - 0.45f * p)
                        val s = 1f + (miniScale - 1f) * scaleT
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                        translationX = (endCenterXPx - startCenterXPx) * p
                        translationY = (endCenterYPx - startCenterYPx) * p
                    }
                }
        ) {
            if (frontImage != null) {
                PostcardFaces(
                    frontImage, backImage, back, { album.showBack = !back }, ::scan,
                    Modifier.fillMaxWidth(),
                    onDelete = { album.delete(card) },
                    onSwap = { album.run { album.shelf.swap(card) } },
                    onEdit = { editor = "Edit title" },
                    onRetake = { album.startRetake(card, it) },
                    onExport = { exporting = true },
                    onLongPress = { editingCard = true },
                    heroEnabled = heroAtRest,
                    enabled = heroAtRest,
                    cardTitle = card.label,
                    cardId = card.id,
                    hasBack = card.back != null,
                    backAspect = card.back?.aspect,
                    frontSpin = frontSpin,
                    backSpin = backSpin
                )
            } else {
                Box(Modifier.fillMaxWidth().height(heroHeight), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        }

        // Tap target over the collapsed mini-postcard in the Top Bar to smoothly expand back to top
        if (cardCollapsed) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .zIndex(4f)
                    .offset(x = 50.dp, y = 8.dp)
                    .size(shrunkCardW + 8.dp, 40.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .semantics { contentDescription = "Scroll to postcard" }
                    .clickable {
                        scope.launch {
                            scrollState.animateScrollTo(0, spring(stiffness = Spring.StiffnessMediumLow))
                        }
                    }
            )
        }

        // 3. Single continuous Title: ONLY rendered when card.title is explicitly filled.
        if (explicitTitle.isNotEmpty()) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .zIndex(3f)
                    .layout { measurable, constraints ->
                        val p = (scrollState.value.toFloat() / collapseSpanPx).coerceIn(0f, 1f)
                        val xT = p * p * (3f - 2f * p)
                        val currentMaxW = (expandedTitleMaxPx + (collapsedTitleMaxPx - expandedTitleMaxPx) * xT)
                            .roundToInt()
                            .coerceAtLeast(1)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = currentMaxW))
                        layout(placeable.width, placeable.height) {
                            val expandedX = ((maxWidthPx - placeable.width) / 2f).coerceAtLeast(minEdgeXPx)
                            val expandedY = topBarPx + heroHeightPx + (titleSlotPx - placeable.height) / 2f
                            val collapsedY = (topBarPx - placeable.height) / 2f
                            val x = expandedX + (collapsedXPx - expandedX) * xT
                            val y = expandedY + (collapsedY - expandedY) * p
                            placeable.placeRelative(x.roundToInt(), y.roundToInt())
                        }
                    }
                    .detailContentTransition()
                    .graphicsLayer {
                        val p = (scrollState.value.toFloat() / collapseSpanPx).coerceIn(0f, 1f)
                        val s = 1f - (1f - collapsedTitleScale) * p
                        scaleX = s
                        scaleY = s
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = "Edit title") { editor = "Edit title" }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    explicitTitle,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    Modifier
                        .layout { measurable, constraints ->
                            val p = (scrollState.value.toFloat() / collapseSpanPx).coerceIn(0f, 1f)
                            val vis = (1f - p * 2.4f).coerceIn(0f, 1f)
                            val placeable = measurable.measure(constraints)
                            val w = (placeable.width * vis).roundToInt()
                            layout(w, placeable.height) {
                                if (w > 0) placeable.placeRelative(0, 0)
                            }
                        }
                        .graphicsLayer {
                            val p = (scrollState.value.toFloat() / collapseSpanPx).coerceIn(0f, 1f)
                            alpha = (1f - p * 2.4f).coerceIn(0f, 1f)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Default.Edit,
                        null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
        }

        // 4. Scrollable metadata cards clipped strictly below Top Bar — strictly dynamic, zero empty slots.
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = topBarHeight)
                .clipToBounds()
                .verticalScroll(scrollState, flingBehavior = heroSnapFling)
                .imePadding()
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(heroHeight + titleSlotHeight))

            Column(
                Modifier
                    .fillMaxWidth()
                    .zIndex(1f)
                    .detailContentTransition(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val typeSpecs = remember(card.cardType) { fieldSpecsFor(card.cardType) }
                val existingFieldKeys = remember(card.fields) { card.fields.mapTo(HashSet()) { it.key.lowercase() } }
                val missingTypeSpecs = remember(typeSpecs, existingFieldKeys) {
                    typeSpecs.filter { it.key !in existingFieldKeys }
                }

                // 0. Compact Action Strip: Card type + optional barcode pill + unified "+ Add" entry
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box {
                        FilterChip(
                            selected = true,
                            onClick = { cardTypeMenu = true },
                            label = { Text(card.cardType.label) },
                            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) }
                        )
                        DropdownMenu(cardTypeMenu, { cardTypeMenu = false }) {
                            CardType.entries.forEach { t ->
                                DropdownMenuItem(
                                    text = { Text(t.label) },
                                    trailingIcon = {
                                        if (t == card.cardType) {
                                            Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                        }
                                    },
                                    onClick = {
                                        cardTypeMenu = false
                                        if (t != card.cardType) {
                                            album.run { album.shelf.setCardType(card.id, t) }
                                        }
                                    }
                                )
                            }
                        }
                    }
                    if (card.barcodes.isNotEmpty()) {
                        AssistChip(
                            onClick = { activeBarcode = card.barcodes.first() },
                            label = {
                                Text(
                                    if (card.barcodes.size == 1) card.barcodes.first().displayFormat
                                    else "${card.barcodes.size} codes"
                                )
                            }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    AssistChip(
                        onClick = { addFieldSheet = true },
                        leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(16.dp)) },
                        label = { Text("Add") }
                    )
                }

                // Subtle inline progress badge while OCR & auto-extraction are still running
                if (side != null && side.state == "pending") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                "Recognizing text & fields…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // 1. Barcodes / QR (only when detected — sleek standalone tiles, no wrapper header)
                if (card.barcodes.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (barcode in card.barcodes) {
                            BarcodeInlineTile(
                                barcode = barcode,
                                onExpand = { activeBarcode = barcode },
                                onCopy = { copyText(barcode.value, "Copied ${barcode.displayFormat}") }
                            )
                        }
                    }
                }

                // 2. Unified dynamic info card — no "Person" header, no fragmented single-row boxes.
                // Flexibly supports multiple names (e.g. Chinese + English), multiple job titles,
                // multiple departments/organizations, custom-labeled fields, and contacts.
                val extraNames = remember(card.fields) { card.fields.filter { it.key.equals("name", ignoreCase = true) } }
                val extraRoles = remember(card.fields) { card.fields.filter { it.key.equals("role", ignoreCase = true) } }
                val extraDepts = remember(card.fields) { card.fields.filter { it.key.equals("department", ignoreCase = true) } }
                val extraCompanies = remember(card.fields) { card.fields.filter { it.key.equals("company", ignoreCase = true) } }
                val otherFields = remember(card.fields) {
                    card.fields.filter { it.key.lowercase() !in identityFieldKeys }
                }

                val showPrimaryName = card.name.isNotBlank() || (editingTarget == PickTarget.NAME && editingFieldKey.isEmpty())
                val showPrimaryRole = card.role.isNotBlank() || (editingTarget == PickTarget.ROLE && editingFieldKey.isEmpty())
                val showPrimaryDept = card.department.isNotBlank() || (editingTarget == PickTarget.DEPARTMENT && editingFieldKey.isEmpty())
                val showPrimaryCompany = card.company.isNotBlank() || (editingTarget == PickTarget.COMPANY && editingFieldKey.isEmpty())
                val addingExtraName = editingTarget == PickTarget.NAME && editingFieldKey == ADD_EXTRA_FIELD_SENTINEL
                val addingExtraRole = editingTarget == PickTarget.ROLE && editingFieldKey == ADD_EXTRA_FIELD_SENTINEL
                val addingExtraDept = editingTarget == PickTarget.DEPARTMENT && editingFieldKey == ADD_EXTRA_FIELD_SENTINEL
                val addingExtraCompany = editingTarget == PickTarget.COMPANY && editingFieldKey == ADD_EXTRA_FIELD_SENTINEL

                val phoneIndices = card.methods.indices.filter { card.methods[it].type == ContactType.PHONE }
                val faxIndices = card.methods.indices.filter { card.methods[it].isFax }
                val emailIndices = card.methods.indices.filter { card.methods[it].type == ContactType.EMAIL }
                val websiteIndices = card.methods.indices.filter { card.methods[it].type == ContactType.WEBSITE }
                val socialIndices = card.methods.indices.filter {
                    val m = card.methods[it]
                    m.type != ContactType.PHONE && m.type != ContactType.EMAIL && m.type != ContactType.WEBSITE && m.type != ContactType.ADDRESS && !m.isFax
                }
                val addressIndices = card.methods.indices.filter { card.methods[it].type == ContactType.ADDRESS }
                val addingPhone = editingTarget == PickTarget.PHONE && editingMethodIndex == -1
                val addingFax = editingTarget == PickTarget.FAX && editingMethodIndex == -1
                val addingEmail = editingTarget == PickTarget.EMAIL && editingMethodIndex == -1
                val addingWebsite = editingTarget == PickTarget.WEBSITE && editingMethodIndex == -1
                val addingAddress = editingTarget == PickTarget.ADDRESS && editingMethodIndex == -1

                val hasUnifiedInfo = showPrimaryName || extraNames.isNotEmpty() || addingExtraName ||
                    showPrimaryRole || extraRoles.isNotEmpty() || addingExtraRole ||
                    showPrimaryDept || extraDepts.isNotEmpty() || addingExtraDept ||
                    showPrimaryCompany || extraCompanies.isNotEmpty() || addingExtraCompany ||
                    otherFields.isNotEmpty() ||
                    phoneIndices.isNotEmpty() || addingPhone ||
                    faxIndices.isNotEmpty() || addingFax ||
                    emailIndices.isNotEmpty() || addingEmail ||
                    websiteIndices.isNotEmpty() || addingWebsite ||
                    socialIndices.isNotEmpty() ||
                    addressIndices.isNotEmpty() || addingAddress

                if (hasUnifiedInfo) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().animateContentSize()
                    ) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            var rowCount = 0

                            @Composable
                            fun rowDivider() {
                                if (rowCount > 0) {
                                    HorizontalDivider(
                                        Modifier.padding(horizontal = 16.dp),
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                    )
                                }
                                rowCount++
                            }

                            @Composable
                            fun renderIdentityGroup(
                                target: PickTarget,
                                key: String,
                                defaultLabel: String,
                                primaryValue: String,
                                showPrimary: Boolean,
                                extras: List<CardField>,
                                addingExtra: Boolean
                            ) {
                                if (showPrimary) {
                                    rowDivider()
                                    val editingPrimary = editingTarget == target && editingFieldKey.isEmpty()
                                    SingleInlineField(
                                        label = defaultLabel,
                                        value = primaryValue,
                                        isEditing = editingPrimary,
                                        draft = inlineDraft,
                                        saving = savingInline,
                                        hasCardText = hasCardText,
                                        onDraftChange = { inlineDraft = it },
                                        onStartEdit = { startInline(target, primaryValue) },
                                        onSave = { applyValue(target, inlineDraft) },
                                        onCancel = ::cancelInline,
                                        onCopy = { copyText(primaryValue, "Copied ${defaultLabel.lowercase()}") },
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = target,
                                                initialValue = if (editingPrimary) inlineDraft else primaryValue
                                            )
                                        },
                                        onEditLabel = {
                                            fieldRequest = CardFieldEditorRequest(
                                                initialKey = key,
                                                initialLabel = defaultLabel,
                                                initialValue = primaryValue,
                                                isPrimaryIdentity = true
                                            )
                                        },
                                        onRemove = {
                                            album.run { album.shelf.removePrimaryIdentity(card.id, key) }
                                        }
                                    )
                                }
                                for (extra in extras) {
                                    rowDivider()
                                    val editingThis = editingTarget == target && editingFieldKey == extra.dedupKey
                                    SingleInlineField(
                                        label = extra.displayLabel,
                                        value = extra.value,
                                        isEditing = editingThis,
                                        draft = inlineDraft,
                                        saving = savingInline,
                                        hasCardText = hasCardText,
                                        onDraftChange = { inlineDraft = it },
                                        onStartEdit = { startInline(target, extra.value, fieldKey = extra.dedupKey) },
                                        onSave = {
                                            val clean = inlineDraft.trim()
                                            savingInline = true
                                            album.run {
                                                try {
                                                    val next = if (clean.isEmpty()) null else extra.copy(value = clean)
                                                    album.shelf.upsertCardField(card.id, extra, next)
                                                    cancelInline()
                                                } finally { savingInline = false }
                                            }
                                        },
                                        onCancel = ::cancelInline,
                                        onCopy = { copyText(extra.value, "Copied ${extra.displayLabel}") },
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = target,
                                                initialValue = if (editingThis) inlineDraft else extra.value,
                                                onPickedOverride = { picked ->
                                                    val clean = picked.trim()
                                                    album.run {
                                                        val next = if (clean.isEmpty()) null else extra.copy(value = clean)
                                                        album.shelf.upsertCardField(card.id, extra, next)
                                                        cancelInline()
                                                    }
                                                }
                                            )
                                        },
                                        onEditLabel = {
                                            fieldRequest = CardFieldEditorRequest(
                                                existing = extra,
                                                initialKey = extra.key,
                                                initialLabel = extra.displayLabel,
                                                initialValue = extra.value
                                            )
                                        },
                                        onRemove = {
                                            album.run { album.shelf.upsertCardField(card.id, extra, null) }
                                        }
                                    )
                                }
                                if (addingExtra) {
                                    rowDivider()
                                    SingleInlineField(
                                        label = defaultLabel,
                                        value = "",
                                        isEditing = true,
                                        draft = inlineDraft,
                                        saving = savingInline,
                                        hasCardText = hasCardText,
                                        onDraftChange = { inlineDraft = it },
                                        onStartEdit = {},
                                        onSave = {
                                            val clean = inlineDraft.trim()
                                            if (clean.isEmpty()) {
                                                cancelInline()
                                            } else {
                                                savingInline = true
                                                album.run {
                                                    try {
                                                        album.shelf.addFlexibleValue(card.id, key, clean)
                                                        cancelInline()
                                                    } finally { savingInline = false }
                                                }
                                            }
                                        },
                                        onCancel = ::cancelInline,
                                        onCopy = {},
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = target,
                                                initialValue = inlineDraft,
                                                onPickedOverride = { picked ->
                                                    val clean = picked.trim()
                                                    if (clean.isNotEmpty()) {
                                                        album.run {
                                                            album.shelf.addFlexibleValue(card.id, key, clean)
                                                            cancelInline()
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                    )
                                }
                            }

                            renderIdentityGroup(PickTarget.NAME, "name", "Name", card.name, showPrimaryName, extraNames, addingExtraName)
                            renderIdentityGroup(PickTarget.ROLE, "role", "Job title", card.role, showPrimaryRole, extraRoles, addingExtraRole)
                            renderIdentityGroup(PickTarget.DEPARTMENT, "department", "Department", card.department, showPrimaryDept, extraDepts, addingExtraDept)
                            renderIdentityGroup(PickTarget.COMPANY, "company", "Organization", card.company, showPrimaryCompany, extraCompanies, addingExtraCompany)

                            for (field in otherFields) {
                                rowDivider()
                                var fieldMenu by remember(field.dedupKey) { mutableStateOf(false) }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .clickable {
                                            fieldRequest = CardFieldEditorRequest(
                                                existing = field,
                                                initialKey = field.key,
                                                initialLabel = field.displayLabel,
                                                initialValue = field.value
                                            )
                                        }
                                        .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f).padding(end = 6.dp)) {
                                        Text(
                                            field.displayLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            field.value,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    IconButton(
                                        onClick = { copyText(field.value, "Copied ${field.displayLabel}") },
                                        modifier = Modifier.size(36.dp)
                                    ) { CopyIcon() }
                                    Box {
                                        IconButton({ fieldMenu = true }, Modifier.size(36.dp)) {
                                            Icon(
                                                Icons.Default.MoreVert,
                                                "Options for ${field.displayLabel}",
                                                Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        DropdownMenu(fieldMenu, { fieldMenu = false }) {
                                            DropdownMenuItem(
                                                text = { Text("Edit") },
                                                onClick = {
                                                    fieldMenu = false
                                                    fieldRequest = CardFieldEditorRequest(
                                                        existing = field,
                                                        initialKey = field.key,
                                                        initialLabel = field.displayLabel,
                                                        initialValue = field.value
                                                    )
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Copy") },
                                                onClick = {
                                                    fieldMenu = false
                                                    copyText(field.value, "Copied ${field.displayLabel}")
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                                                onClick = {
                                                    fieldMenu = false
                                                    album.run { album.shelf.upsertCardField(card.id, field, null) }
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            for (type in coreContactSlots) {
                                val target = PickTarget.entries.first { it.contactType == type }
                                val indices = when (type) {
                                    ContactType.PHONE -> phoneIndices
                                    ContactType.EMAIL -> emailIndices
                                    else -> websiteIndices
                                }
                                val addingHere = editingTarget == target && editingMethodIndex == -1
                                indices.forEachIndexed { ordinal, index ->
                                    rowDivider()
                                    val method = card.methods[index]
                                    val desc = "${type.title} ${ordinal + 1}"
                                    val isEditingThis = editingTarget == target && editingMethodIndex == index
                                    if (isEditingThis) {
                                        InlineMethodEditor(
                                            target = target,
                                            label = type.title,
                                            description = desc,
                                            draft = inlineDraft,
                                            saving = savingInline,
                                            hasCardText = hasCardText,
                                            onDraftChange = { inlineDraft = it },
                                            onSave = { applyValue(target, inlineDraft, editingIndex = index) },
                                            onCancel = ::cancelInline,
                                            onPick = {
                                                pickRequest = PickRequest(
                                                    target = target,
                                                    initialValue = inlineDraft,
                                                    editingIndex = index
                                                )
                                            }
                                        )
                                    } else {
                                        MethodDisplayRow(
                                            method = method,
                                            description = desc,
                                            hasCardText = hasCardText,
                                            onEdit = { startInline(target, method.value, index = index) },
                                            onChangePlatform = null,
                                            onPick = {
                                                pickRequest = PickRequest(
                                                    target = target,
                                                    initialValue = method.value,
                                                    editingIndex = index
                                                )
                                            },
                                            onCopy = { copyText(method.value, "Copied ${type.title.lowercase()}") },
                                            onContact = { openContactMethod(context, method, album::message) },
                                            onUseAsName = {
                                                album.run {
                                                    val remaining = card.methods.filterIndexed { i, _ -> i != index }
                                                    album.shelf.edit(card.id, name = method.value, methods = remaining)
                                                }
                                            },
                                            onRemove = { replaceMethod(index, null) }
                                        )
                                    }
                                }
                                if (addingHere) {
                                    rowDivider()
                                    InlineMethodEditor(
                                        target = target,
                                        label = type.title,
                                        description = "${type.title} ${indices.size + 1}",
                                        draft = inlineDraft,
                                        saving = savingInline,
                                        hasCardText = hasCardText,
                                        onDraftChange = { inlineDraft = it },
                                        onSave = { applyValue(target, inlineDraft) },
                                        onCancel = ::cancelInline,
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = target,
                                                initialValue = inlineDraft,
                                                multiSelect = true
                                            )
                                        }
                                    )
                                }
                                if (type == ContactType.PHONE && (faxIndices.isNotEmpty() || addingFax)) {
                                    faxIndices.forEachIndexed { ordinal, index ->
                                        rowDivider()
                                        val method = card.methods[index]
                                        val desc = "Fax ${ordinal + 1}"
                                        val isEditingThis = editingTarget == PickTarget.FAX && editingMethodIndex == index
                                        if (isEditingThis) {
                                            InlineMethodEditor(
                                                target = PickTarget.FAX,
                                                label = "Fax",
                                                description = desc,
                                                draft = inlineDraft,
                                                saving = savingInline,
                                                hasCardText = hasCardText,
                                                onDraftChange = { inlineDraft = it },
                                                onSave = {
                                                    applyValue(PickTarget.FAX, inlineDraft, editingIndex = index)
                                                },
                                                onCancel = ::cancelInline,
                                                onPick = {
                                                    pickRequest = PickRequest(
                                                        target = PickTarget.FAX,
                                                        initialValue = inlineDraft,
                                                        editingIndex = index
                                                    )
                                                }
                                            )
                                        } else {
                                            MethodDisplayRow(
                                                method = method,
                                                description = desc,
                                                hasCardText = hasCardText,
                                                onEdit = { startInline(PickTarget.FAX, method.value, index = index) },
                                                onChangePlatform = null,
                                                onPick = {
                                                    pickRequest = PickRequest(
                                                        target = PickTarget.FAX,
                                                        initialValue = method.value,
                                                        editingIndex = index
                                                    )
                                                },
                                                onCopy = { copyText(method.value, "Copied fax") },
                                                onContact = null,
                                                onUseAsName = {
                                                    album.run {
                                                        val remaining = card.methods.filterIndexed { i, _ -> i != index }
                                                        album.shelf.edit(card.id, name = method.value, methods = remaining)
                                                    }
                                                },
                                                onRemove = { replaceMethod(index, null) }
                                            )
                                        }
                                    }
                                    if (addingFax) {
                                        rowDivider()
                                        InlineMethodEditor(
                                            target = PickTarget.FAX,
                                            label = "Fax",
                                            description = "Fax ${faxIndices.size + 1}",
                                            draft = inlineDraft,
                                            saving = savingInline,
                                            hasCardText = hasCardText,
                                            onDraftChange = { inlineDraft = it },
                                            onSave = { applyValue(PickTarget.FAX, inlineDraft) },
                                            onCancel = ::cancelInline,
                                            onPick = {
                                                pickRequest = PickRequest(
                                                    target = PickTarget.FAX,
                                                    initialValue = inlineDraft,
                                                    multiSelect = true
                                                )
                                            }
                                        )
                                    }
                                }
                            }

                            socialIndices.forEachIndexed { ordinal, index ->
                                rowDivider()
                                val method = card.methods[index]
                                val target = when (method.type) {
                                    ContactType.WECHAT -> PickTarget.WECHAT
                                    ContactType.WEBSITE -> PickTarget.WEBSITE
                                    else -> PickTarget.OTHER
                                }
                                val desc = "${method.platform} ${ordinal + 1}"
                                val isEditingThis = editingTarget == target && editingMethodIndex == index
                                if (isEditingThis) {
                                    InlineMethodEditor(
                                        target = target,
                                        label = method.platform,
                                        description = desc,
                                        draft = inlineDraft,
                                        saving = savingInline,
                                        hasCardText = hasCardText,
                                        onDraftChange = { inlineDraft = it },
                                        onSave = {
                                            applyValue(target, inlineDraft, editingIndex = index, platformLabel = method.platform)
                                        },
                                        onCancel = ::cancelInline,
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = target,
                                                initialValue = inlineDraft,
                                                editingIndex = index,
                                                platformLabel = method.platform
                                            )
                                        }
                                    )
                                } else {
                                    MethodDisplayRow(
                                        method = method,
                                        description = desc,
                                        hasCardText = hasCardText,
                                        onEdit = { startInline(target, method.value, index = index) },
                                        onChangePlatform = {
                                            socialRequest = SocialEditorRequest(
                                                initialPlatform = method.platform,
                                                initialValue = method.value,
                                                editingIndex = index
                                            )
                                        },
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = target,
                                                initialValue = method.value,
                                                editingIndex = index,
                                                platformLabel = method.platform
                                            )
                                        },
                                        onCopy = { copyText(method.value, "Copied ${method.platform}") },
                                        onContact = { openContactMethod(context, method, album::message) },
                                        onUseAsName = {
                                            album.run {
                                                val remaining = card.methods.filterIndexed { i, _ -> i != index }
                                                album.shelf.edit(card.id, name = method.value, methods = remaining)
                                            }
                                        },
                                        onRemove = { replaceMethod(index, null) }
                                    )
                                }
                            }

                            addressIndices.forEachIndexed { ordinal, index ->
                                rowDivider()
                                val method = card.methods[index]
                                val isEditingThis = editingTarget == PickTarget.ADDRESS && editingMethodIndex == index
                                if (isEditingThis) {
                                    InlineMethodEditor(
                                        target = PickTarget.ADDRESS,
                                        label = "Address",
                                        description = "Address ${ordinal + 1}",
                                        draft = inlineDraft,
                                        saving = savingInline,
                                        hasCardText = hasCardText,
                                        onDraftChange = { inlineDraft = it },
                                        onSave = { applyValue(PickTarget.ADDRESS, inlineDraft, editingIndex = index) },
                                        onCancel = ::cancelInline,
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = PickTarget.ADDRESS,
                                                initialValue = inlineDraft,
                                                editingIndex = index
                                            )
                                        }
                                    )
                                } else {
                                    MethodDisplayRow(
                                        method = method,
                                        description = "Address ${ordinal + 1}",
                                        hasCardText = hasCardText,
                                        onEdit = { startInline(PickTarget.ADDRESS, method.value, index = index) },
                                        onChangePlatform = null,
                                        onPick = {
                                            pickRequest = PickRequest(
                                                target = PickTarget.ADDRESS,
                                                initialValue = method.value,
                                                editingIndex = index
                                            )
                                        },
                                        onCopy = { copyText(method.value, "Copied address") },
                                        onContact = null,
                                        onUseAsName = {
                                            album.run {
                                                val remaining = card.methods.filterIndexed { i, _ -> i != index }
                                                album.shelf.edit(card.id, name = method.value, methods = remaining)
                                            }
                                        },
                                        onRemove = { replaceMethod(index, null) }
                                    )
                                }
                            }
                            if (addingAddress) {
                                rowDivider()
                                InlineMethodEditor(
                                    target = PickTarget.ADDRESS,
                                    label = "Address",
                                    description = "Address ${addressIndices.size + 1}",
                                    draft = inlineDraft,
                                    saving = savingInline,
                                    hasCardText = hasCardText,
                                    onDraftChange = { inlineDraft = it },
                                    onSave = { applyValue(PickTarget.ADDRESS, inlineDraft) },
                                    onCancel = ::cancelInline,
                                    onPick = {
                                        pickRequest = PickRequest(
                                            target = PickTarget.ADDRESS,
                                            initialValue = inlineDraft,
                                            multiSelect = true
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                // 3. Tags (compact single card, only shown when tags exist)
                if (card.tags.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { editor = "Edit tags" }
                                .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FlowRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for (tag in card.tags) {
                                    Text(
                                        tag,
                                        Modifier
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer)
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                            IconButton({ editor = "Edit tags" }, Modifier.size(36.dp)) {
                                Icon(
                                    Icons.Default.Edit,
                                    "Edit tags",
                                    Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // 4. Notes (compact clean card, only shown when notes exist or actively editing)
                if (card.notes.isNotBlank() || editingTarget == PickTarget.NOTES) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().animateContentSize()
                    ) {
                        if (editingTarget == PickTarget.NOTES) {
                            InlineMethodEditor(
                                target = PickTarget.NOTES,
                                label = "Notes",
                                description = "Notes",
                                draft = inlineDraft,
                                saving = savingInline,
                                hasCardText = hasCardText,
                                onDraftChange = { inlineDraft = it },
                                onSave = { applyValue(PickTarget.NOTES, inlineDraft) },
                                onCancel = ::cancelInline,
                                onPick = { pickRequest = PickRequest(PickTarget.NOTES, initialValue = inlineDraft) }
                            )
                        } else {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { startInline(PickTarget.NOTES, card.notes) }
                                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(Modifier.weight(1f).padding(end = 6.dp)) {
                                    Text(
                                        "Notes",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        card.notes,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                IconButton({ copyText(card.notes, "Copied notes") }, Modifier.size(36.dp)) {
                                    CopyIcon()
                                }
                            }
                        }
                    }
                }

                // 5. Recognized text — COLLAPSED BY DEFAULT; tap header to expand & use Select to fill / Copy / Edit.
                if (side != null && (side.text.isNotBlank() || side.state == "failed")) {
                    val nonEmptyLines = remember(side.text) {
                        side.text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                    }
                    val chevronDeg by animateFloatAsState(
                        targetValue = if (textExpanded) 180f else 0f,
                        animationSpec = tween(200),
                        label = "recognizedTextChevron"
                    )
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().animateContentSize()
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        textExpanded = !textExpanded
                                        if (!textExpanded) selectToFill = false
                                    }
                                    .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    Modifier.weight(1f).padding(end = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        if (side.correction != null) "Recognized text · Edited" else "Recognized text",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (!textExpanded) {
                                        val isFailed = side.state == "failed" && side.text.isBlank()
                                        val preview = when {
                                            isFailed -> "Recognition failed"
                                            nonEmptyLines.size > 1 -> "${nonEmptyLines.size} lines · ${nonEmptyLines.first()}"
                                            nonEmptyLines.size == 1 -> nonEmptyLines.first()
                                            else -> ""
                                        }
                                        if (preview.isNotEmpty()) {
                                            Text(
                                                preview,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (isFailed) MaterialTheme.colorScheme.error
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (!textExpanded && side.state == "failed" && side.text.isBlank()) {
                                    TextButton(
                                        onClick = { album.run { album.shelf.retry(side) } },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                                    ) { Text("Retry") }
                                }
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (textExpanded) "Collapse recognized text" else "Expand recognized text",
                                    modifier = Modifier
                                        .size(22.dp)
                                        .graphicsLayer { rotationZ = chevronDeg },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            AnimatedVisibility(visible = textExpanded) {
                                Column(Modifier.fillMaxWidth()) {
                                    HorizontalDivider(
                                        Modifier.padding(horizontal = 16.dp),
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                    )
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (side.text.isNotBlank()) {
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                FilterChip(
                                                    selected = selectToFill,
                                                    onClick = { selectToFill = !selectToFill },
                                                    label = { Text("Select to fill") }
                                                )
                                                Spacer(Modifier.weight(1f))
                                                IconButton({ copyText(side.text, "Copied text") }, Modifier.size(36.dp)) {
                                                    CopyIcon()
                                                }
                                                IconButton({ editor = "Review text" }, Modifier.size(36.dp)) {
                                                    Icon(
                                                        Icons.Default.Edit,
                                                        "Review",
                                                        Modifier.size(18.dp),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                        if (side.text.isNotBlank() && selectToFill) {
                                            QuickSelectTextAssigner(
                                                text = side.text,
                                                card = card,
                                                onAssign = { target, span ->
                                                    applyValue(
                                                        target,
                                                        span,
                                                        notify = true,
                                                        appendIdentity = identityKeyFor(target) != null
                                                    )
                                                },
                                                onAssignSocial = { span ->
                                                    val parsed = parseMethod(span)
                                                    val guessedPlatform = when {
                                                        parsed.label.isNotBlank() && !parsed.isFax -> parsed.platform
                                                        parsed.type == ContactType.WECHAT -> "WeChat"
                                                        else -> "WhatsApp"
                                                    }
                                                    socialRequest = SocialEditorRequest(
                                                        initialPlatform = guessedPlatform,
                                                        initialValue = if ((parsed.label.isNotBlank() && !parsed.isFax) || parsed.type == ContactType.WECHAT) parsed.value else span
                                                    )
                                                },
                                                onAssignDetail = { span ->
                                                    val firstMissing = missingTypeSpecs.firstOrNull()
                                                    fieldRequest = CardFieldEditorRequest(
                                                        initialKey = firstMissing?.key.orEmpty(),
                                                        initialLabel = firstMissing?.label.orEmpty(),
                                                        initialValue = span
                                                    )
                                                },
                                                onCopy = { span -> copyText(span, "Copied selection") }
                                            )
                                        } else {
                                            SelectionContainer {
                                                Text(
                                                    side.text.ifBlank { "Text recognition failed" },
                                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = if (side.text.isBlank()) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (side.state != "pending") {
                                                TextButton(
                                                    onClick = { album.run { album.shelf.retry(side) } },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                                ) { Text("Read again") }
                                            }
                                            if (side.text.isNotBlank() && !selectToFill) {
                                                TextButton(
                                                    onClick = { editor = "Review text" },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                                ) { Text("Review & edit") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (addFieldSheet) {
        val sheetSpecs = remember(card.cardType) { fieldSpecsFor(card.cardType) }
        val sheetExistingKeys = remember(card.fields) { card.fields.mapTo(HashSet()) { it.key.lowercase() } }
        val sheetMissingSpecs = remember(sheetSpecs, sheetExistingKeys) {
            sheetSpecs.filter { it.key !in sheetExistingKeys }
        }
        AddFieldSheet(
            card = card,
            missingSpecs = sheetMissingSpecs,
            canRescan = side != null && side.state != "pending",
            onDismiss = { addFieldSheet = false },
            onAddTitle = { addFieldSheet = false; editor = "Edit title" },
            onAddIdentityTarget = { target -> addFieldSheet = false; startAddFlexibleIdentity(target) },
            onAddContactTarget = { target -> addFieldSheet = false; startInline(target, "", index = -1) },
            onAddSocial = { addFieldSheet = false; socialRequest = SocialEditorRequest() },
            onAddCardDetail = { spec ->
                addFieldSheet = false
                fieldRequest = CardFieldEditorRequest(
                    initialKey = spec?.key.orEmpty(),
                    initialLabel = spec?.label.orEmpty()
                )
            },
            onAddTags = { addFieldSheet = false; editor = "Edit tags" },
            onAddNotes = { addFieldSheet = false; startInline(PickTarget.NOTES, card.notes) },
            onRescan = {
                addFieldSheet = false
                side?.let { s -> album.run { album.shelf.retry(s) } }
            }
        )
    }

    fieldRequest?.let { req ->
        CardFieldEditorDialog(
            request = req,
            hasCardText = hasCardText,
            onPickFromText = { currentLabel, currentValue ->
                val pickTarget = when (req.initialKey.lowercase()) {
                    "name" -> PickTarget.NAME
                    "role" -> PickTarget.ROLE
                    "department" -> PickTarget.DEPARTMENT
                    "company" -> PickTarget.COMPANY
                    else -> PickTarget.OTHER
                }
                fieldRequest = null
                pickRequest = PickRequest(
                    target = pickTarget,
                    initialValue = currentValue,
                    platformLabel = currentLabel.ifBlank { "Detail" },
                    onPickedOverride = { picked ->
                        fieldRequest = req.copy(initialLabel = currentLabel, initialValue = picked)
                    }
                )
            },
            onDismiss = { fieldRequest = null },
            onDelete = when {
                req.isPrimaryIdentity -> {
                    {
                        album.run { album.shelf.removePrimaryIdentity(card.id, req.initialKey) }
                        fieldRequest = null
                    }
                }
                req.existing != null -> {
                    {
                        album.run { album.shelf.upsertCardField(card.id, req.existing, null) }
                        fieldRequest = null
                    }
                }
                else -> null
            },
            onSave = { key, label, value ->
                album.run {
                    if (req.isPrimaryIdentity) {
                        album.shelf.updatePrimaryIdentity(card.id, req.initialKey, label, value)
                    } else {
                        album.shelf.upsertCardField(card.id, req.existing, CardField(key, value, label))
                    }
                }
                fieldRequest = null
            }
        )
    }

    activeBarcode?.let { code ->
        BrightBarcodeDialog(
            barcode = code,
            onCopy = { copyText(code.value, "Copied ${code.displayFormat}") },
            onDismiss = { activeBarcode = null }
        )
    }

    socialRequest?.let { req ->
        AddSocialAccountSheet(
            initialPlatform = req.initialPlatform,
            initialValue = req.initialValue,
            isEditing = req.editingIndex != null,
            hasCardText = hasCardText,
            onPickFromText = { chosenPlatform, currentVal ->
                val target = when (chosenPlatform.lowercase()) {
                    "wechat", "weixin", "微信" -> PickTarget.WECHAT
                    "website", "web", "url" -> PickTarget.WEBSITE
                    else -> PickTarget.OTHER
                }
                socialRequest = null
                pickRequest = PickRequest(
                    target = target,
                    initialValue = currentVal,
                    editingIndex = req.editingIndex,
                    platformLabel = chosenPlatform
                )
            },
            onSave = { method ->
                val editIdx = req.editingIndex
                if (editIdx != null && editIdx in card.methods.indices) {
                    replaceMethod(editIdx, method)
                } else {
                    album.run { album.shelf.addMethod(card.id, method) }
                }
            },
            onDismiss = { socialRequest = null }
        )
    }

    pickRequest?.let { req ->
        val selectedKeys = req.target.contactType?.let { type ->
            card.methods.filter { it.type == type }.map { it.key }.toSet()
        }.orEmpty()
        QuickTextPickerSheet(
            target = req.target,
            frontText = frontText,
            backText = backText,
            initialValue = req.initialValue,
            titleOverride = req.platformLabel.takeIf { it.isNotBlank() },
            selectedKeys = selectedKeys,
            multiToggle = if (req.multiSelect && req.target.contactType != null) ::toggleMethod else null,
            onApply = { value ->
                val override = req.onPickedOverride
                if (override != null) override(value)
                else applyValue(req.target, value, editingIndex = req.editingIndex, platformLabel = req.platformLabel)
            },
            onDismiss = { pickRequest = null }
        )
    }

    if (editor.isNotEmpty()) {
        EditSheet(
            title = editor,
            album = album,
            card = card,
            side = side ?: card.front,
            cards = cards,
            hasCardText = hasCardText,
            onPickTitle = { current ->
                editor = ""
                pickRequest = PickRequest(PickTarget.TITLE, initialValue = current)
            },
            close = { editor = "" }
        )
    }

    if (editingCard) {
        PostcardEditSheet(
            card = card,
            album = album,
            onEditPhoto = { isBack -> album.startPhotoEdit(card, isBack) },
            onEditTitle = { editor = "Edit title" },
            onScanBack = ::scan,
            onRetake = { isBack -> album.startRetake(card, isBack) },
            onDelete = { album.delete(card) },
            onDismiss = { editingCard = false }
        )
    }

    if (exporting) {
        ExportSheet(
            cards = listOf(card),
            album = album,
            onDismiss = { exporting = false },
            onDone = { msg ->
                exporting = false
                album.message(msg)
            }
        )
    }
}

@Composable
private fun SingleInlineField(
    label: String,
    value: String,
    isEditing: Boolean,
    draft: String,
    saving: Boolean,
    hasCardText: Boolean,
    onDraftChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onPick: () -> Unit,
    onEditLabel: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null
) {
    if (isEditing) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                label = { Text(label) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSave() }),
                trailingIcon = {
                    if (draft.isNotEmpty()) {
                        IconButton({ onDraftChange("") }) { Icon(Icons.Default.Close, "Clear $label") }
                    }
                }
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (hasCardText) {
                    TextButton(onPick, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        PickTextIcon(Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pick text")
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onCancel, enabled = !saving) { Text("Cancel") }
                Button(onSave, enabled = !saving, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                    Text("Save")
                }
            }
        }
    } else {
        var menu by remember { mutableStateOf(false) }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(onClick = onStartEdit)
                .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    value,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (value.isNotBlank()) {
                IconButton(onCopy, Modifier.size(36.dp)) { CopyIcon() }
            }
            if (onEditLabel != null || onRemove != null) {
                Box {
                    IconButton({ menu = true }, Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.MoreVert,
                            "Options for $label",
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onStartEdit() })
                        if (onEditLabel != null) {
                            DropdownMenuItem(text = { Text("Edit label…") }, onClick = { menu = false; onEditLabel() })
                        }
                        if (hasCardText) {
                            DropdownMenuItem(text = { Text("Pick from text") }, onClick = { menu = false; onPick() })
                        }
                        if (value.isNotBlank()) {
                            DropdownMenuItem(text = { Text("Copy") }, onClick = { menu = false; onCopy() })
                        }
                        if (onRemove != null) {
                            DropdownMenuItem(
                                text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                                onClick = { menu = false; onRemove() }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineMethodEditor(
    target: PickTarget,
    label: String,
    description: String,
    draft: String,
    saving: Boolean,
    hasCardText: Boolean,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onPick: () -> Unit
) {
    val formattedPhonePreview = remember(target, draft) {
        if ((target != PickTarget.PHONE && target != PickTarget.FAX) || draft.isBlank()) null
        else formatPhoneNumber(draft).takeIf { it.isNotBlank() && it != draft.trim() }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
            label = { Text(label) },
            supportingText = formattedPhonePreview?.let { preview ->
                { Text(preview, color = MaterialTheme.colorScheme.primary) }
            },
            singleLine = !target.multiLine,
            minLines = if (target.multiLine) 2 else 1,
            maxLines = if (target.multiLine) 4 else 2,
            keyboardOptions = KeyboardOptions(
                keyboardType = target.keyboardType,
                imeAction = if (target.multiLine) ImeAction.Default else ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onSave() }),
            trailingIcon = {
                if (draft.isNotEmpty()) {
                    IconButton({ onDraftChange("") }) { Icon(Icons.Default.Close, "Clear $description") }
                }
            }
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (hasCardText) {
                TextButton(onPick, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    PickTextIcon(Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Pick text")
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onCancel, enabled = !saving) { Text("Cancel") }
            Button(onSave, enabled = !saving, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                Text("Save")
            }
        }
    }
}

@Composable
private fun MethodDisplayRow(
    method: ContactMethod,
    description: String,
    hasCardText: Boolean,
    onEdit: () -> Unit,
    onChangePlatform: (() -> Unit)?,
    onPick: () -> Unit,
    onCopy: () -> Unit,
    onContact: (() -> Unit)?,
    onUseAsName: () -> Unit,
    onRemove: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val isSocial = method.type != ContactType.PHONE && method.type != ContactType.EMAIL && method.type != ContactType.ADDRESS
    val accent = platformAccentColor(method.platform, method.type)
    val labelTint = if (method.type == ContactType.ADDRESS) MaterialTheme.colorScheme.onSurfaceVariant else accent
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(onClick = onEdit)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (method.type == ContactType.ADDRESS) {
                    Icon(Icons.Default.LocationOn, null, Modifier.size(14.dp), tint = labelTint)
                } else {
                    PlatformIcon(method.platform, method.type, Modifier.size(14.dp))
                }
                Text(
                    method.platform,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = labelTint
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                method.value,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        if (onContact != null) {
            IconButton(
                onClick = onContact,
                modifier = Modifier.size(36.dp).semantics {
                    contentDescription = "Contact via ${method.platform} ${method.value}"
                }
            ) {
                if (isSocial) {
                    CompositionLocalProvider(LocalContentColor provides accent) {
                        OpenLinkIcon(Modifier.size(18.dp))
                    }
                } else {
                    ContactMethodIcon(method)
                }
            }
        }
        IconButton(onCopy, Modifier.size(36.dp)) {
            CopyIcon()
        }
        Box {
            IconButton({ menu = true }, Modifier.size(36.dp)) {
                Icon(Icons.Default.MoreVert, "Options for $description", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(menu, { menu = false }) {
                if (onContact != null) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                when (method.type) {
                                    ContactType.PHONE -> "Call"
                                    ContactType.EMAIL -> "Send email"
                                    ContactType.WEBSITE -> "Open website"
                                    else -> "Contact via ${method.platform}"
                                }
                            )
                        },
                        onClick = { menu = false; onContact() }
                    )
                }
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                if (onChangePlatform != null) {
                    DropdownMenuItem(text = { Text("Change platform") }, onClick = { menu = false; onChangePlatform() })
                }
                if (hasCardText) {
                    DropdownMenuItem(text = { Text("Pick from text") }, onClick = { menu = false; onPick() })
                }
                DropdownMenuItem(text = { Text("Copy") }, onClick = { menu = false; onCopy() })
                DropdownMenuItem(text = { Text("Use as name") }, onClick = { menu = false; onUseAsName() })
                DropdownMenuItem(
                    text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onRemove() }
                )
            }
        }
    }
}

private fun assignedBadgeFor(token: String, card: Card): String? {
    val clean = token.trim()
    if (clean.isEmpty()) return null
    val norm = normalize(clean)
    if (card.allNames.any { normalize(it) == norm }) return "Name"
    if (card.allRoles.any { normalize(it) == norm }) return "Role"
    if (card.allDepartments.any { normalize(it) == norm }) return "Dept"
    if (card.allCompanies.any { normalize(it) == norm }) return "Org"
    if (card.title.isNotBlank() && normalize(card.title) == norm) return "Title"
    val matchedMethod = card.methods.firstOrNull { method ->
        normalize(method.value) == norm ||
            (method.type == ContactType.PHONE && method.value.filter(Char::isDigit).let { d ->
                d.length >= 7 && d == clean.filter(Char::isDigit)
            })
    }
    if (matchedMethod != null) return matchedMethod.platform
    val matchedField = card.fields.firstOrNull { normalize(it.value) == norm }
    return matchedField?.displayLabel
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickSelectTextAssigner(
    text: String,
    card: Card,
    onAssign: (PickTarget, String) -> Unit,
    onAssignSocial: (String) -> Unit,
    onAssignDetail: (String) -> Unit,
    onCopy: (String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val chips = remember(text) {
        buildList {
            text.lineSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .forEachIndexed { lineIdx, line ->
                    tokenizeForPick(line).forEachIndexed { tokIdx, token ->
                        if (token.selectable && token.text.isNotBlank()) {
                            add((lineIdx to tokIdx) to token.text)
                        }
                    }
                }
        }
    }
    val chipTextById = remember(chips) { chips.toMap() }
    var selectedIds by remember(text) { mutableStateOf(emptyList<Pair<Int, Int>>()) }
    var trimming by remember(text) { mutableStateOf(false) }
    var flowCoords by remember(text) { mutableStateOf<LayoutCoordinates?>(null) }
    val chipCoords = remember(text) { HashMap<Pair<Int, Int>, LayoutCoordinates>() }

    val selectedBase = remember(chipTextById, selectedIds) {
        joinPickedTokens(selectedIds.mapNotNull { chipTextById[it] })
    }
    var trimText by remember(selectedBase, trimming) { mutableStateOf(selectedBase) }
    val activeSelection = remember(selectedBase, trimming, trimText) {
        if (!trimming) selectedBase else trimText.trim()
    }

    fun clearSelection() {
        selectedIds = emptyList()
        trimming = false
    }

    val selectedSet = remember(selectedIds) { selectedIds.toSet() }
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp).animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "Tap or hold & slide words in order to combine",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { flowCoords = it }
                .wordDragSelect(
                    key = text,
                    hitTest = { pos ->
                        val root = flowCoords?.takeIf { it.isAttached } ?: return@wordDragSelect null
                        chipCoords.entries.firstOrNull { (_, c) ->
                            c.isAttached && root.localBoundingBoxOf(c, clipBounds = false).contains(pos)
                        }?.key
                    },
                    isPicked = { it in selectedSet },
                    onToggle = { id ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        selectedIds = if (id in selectedIds) selectedIds.filterNot { it == id } else selectedIds + id
                        trimming = false
                    },
                    onSetPicked = { id, adding, withTick ->
                        val currentlyIn = id in selectedIds
                        if (adding != currentlyIn) {
                            if (withTick) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            selectedIds = if (adding) selectedIds + id else selectedIds.filterNot { it == id }
                            trimming = false
                        }
                    },
                    onHaptic = { haptic.performHapticFeedback(it) }
                ),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((id, word) in chips) {
                val isSelected = id in selectedSet
                val badge = remember(
                    word, card.name, card.role, card.department, card.company, card.title, card.methods, card.fields
                ) {
                    assignedBadgeFor(word, card)
                }
                val bg = when {
                    isSelected -> MaterialTheme.colorScheme.primaryContainer
                    badge != null -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
                val shape = RoundedCornerShape(10.dp)
                val borderMod = if (isSelected) {
                    Modifier.border(BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary), shape)
                } else Modifier
                Row(
                    modifier = Modifier
                        .onGloballyPositioned { coords -> chipCoords[id] = coords }
                        .clip(shape)
                        .background(bg)
                        .then(borderMod)
                        .heightIn(min = 32.dp)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        word,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface
                    )
                    if (badge != null) {
                        Text(
                            badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Inline assignment bar opens directly below the unified word flow, showing the exact assembled preview.
        AnimatedVisibility(visible = activeSelection.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (trimming) "Edit selected text" else activeSelection,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = { trimming = !trimming },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(if (trimming) "Reset" else "Edit")
                        }
                        TextButton(
                            onClick = { onCopy(activeSelection); clearSelection() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("Copy")
                        }
                        IconButton(::clearSelection, Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, "Clear selection", Modifier.size(16.dp))
                        }
                    }
                    if (trimming) {
                        OutlinedTextField(
                            value = trimText,
                            onValueChange = { trimText = it },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 4
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val targets = listOf(
                            PickTarget.NAME, PickTarget.ROLE, PickTarget.DEPARTMENT, PickTarget.COMPANY,
                            PickTarget.PHONE, PickTarget.FAX, PickTarget.EMAIL, PickTarget.WEBSITE,
                            PickTarget.ADDRESS, PickTarget.TITLE, PickTarget.NOTES
                        )
                        for (target in targets) {
                            Surface(
                                onClick = { onAssign(target, activeSelection); clearSelection() },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    target.title,
                                    Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                        Surface(
                            onClick = { onAssignSocial(activeSelection); clearSelection() },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                "Social…",
                                Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Surface(
                            onClick = { onAssignDetail(activeSelection); clearSelection() },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                "Detail…",
                                Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditSheet(
    title: String,
    album: Album,
    card: Card,
    side: Side,
    cards: List<Card>,
    hasCardText: Boolean,
    onPickTitle: (String) -> Unit,
    close: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by rememberSaveable(title, card.id) {
        mutableStateOf(
            when (title) {
                "Review text" -> side.text
                "Edit title" -> card.title
                else -> ""
            }
        )
    }
    var all by rememberSaveable(title, card.id) {
        mutableStateOf(cards.flatMap { it.tags }.distinct().sortedBy(::tagKey))
    }
    var checked by rememberSaveable(title, card.id) { mutableStateOf(card.tags) }
    var original by rememberSaveable(title, card.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    fun addTag() {
        val label = cleanTags(listOf(text)).firstOrNull() ?: return
        val tag = all.firstOrNull { tagKey(it) == tagKey(label) } ?: label
        if (tag !in all) all = listOf(tag) + all
        if (tag !in checked) checked = checked + tag
        text = ""
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            when (title) {
                "Edit tags" -> {
                    OutlinedTextField(
                        text, { text = it.take(40) }, Modifier.fillMaxWidth(),
                        label = { Text("New tag") }, singleLine = true, trailingIcon = {
                            IconButton(::addTag, enabled = text.isNotBlank()) { Icon(Icons.Default.Add, "Add tag") }
                        }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addTag() })
                    )
                    Column(Modifier.heightIn(max = 265.dp).verticalScroll(rememberScrollState())) {
                        for (tag in all) {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    checked = if (tag in checked) checked - tag else checked + tag
                                }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(tag, Modifier.weight(1f))
                                Checkbox(tag in checked, null)
                            }
                        }
                    }
                }
                "Review text" -> {
                    Photo(album.shelf.file(side), "Original", Modifier.fillMaxWidth().heightIn(max = 190.dp), maxSide = 960)
                    OutlinedTextField(
                        text, { text = it; original = false }, Modifier.fillMaxWidth(),
                        minLines = 3, maxLines = 8, label = { Text("Postcard text") }
                    )
                    TextButton({ text = side.raw; original = true }) { Text("Restore recognized text") }
                }
                else -> {
                    OutlinedTextField(
                        text, { text = it.take(80) }, Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Title (optional)") },
                        placeholder = {
                            Text(
                                "Leave blank to hide title",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        trailingIcon = {
                            if (text.isNotEmpty()) {
                                IconButton({ text = "" }) { Icon(Icons.Default.Close, "Clear title") }
                            }
                        }
                    )
                    if (hasCardText) {
                        TextButton({ onPickTitle(text) }) {
                            PickTextIcon(Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pick from card text")
                        }
                    }
                }
            }
            Button(
                onClick = {
                    saving = true
                    album.run {
                        try {
                            when (title) {
                                "Edit tags" -> { addTag(); album.shelf.setTags(card.id, checked) }
                                "Review text" -> album.shelf.correct(side, if (original) null else text)
                                else -> album.shelf.edit(card.id, title = text)
                            }
                            close()
                        } finally { saving = false }
                    }
                },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("Save") }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun BarcodeInlineTile(
    barcode: CardBarcode,
    onExpand: () -> Unit,
    onCopy: () -> Unit
) {
    val is2D = remember(barcode.format) { is2DBarcodeFormat(barcode.format) }
    val bmp by produceState<Bitmap?>(null, barcode.format, barcode.value) {
        value = withContext(Dispatchers.Default) {
            OfflineBarcodeScanner.renderBitmap(
                barcode = barcode,
                width = if (is2D) 280 else 480,
                height = if (is2D) 280 else 160
            )
        }
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onExpand)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.White,
                modifier = if (is2D) Modifier.size(72.dp) else Modifier.width(116.dp).height(60.dp)
            ) {
                Box(Modifier.fillMaxSize().padding(5.dp), contentAlignment = Alignment.Center) {
                    val image = bmp
                    if (image != null) {
                        Image(
                            bitmap = image.asImageBitmap(),
                            contentDescription = barcode.displayFormat,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            barcode.displayFormat,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF444444),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    if (barcode.back) "${barcode.displayFormat} · Back" else barcode.displayFormat,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    barcode.value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "Tap to enlarge for scanning",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onCopy, Modifier.size(36.dp)) {
                CopyIcon()
            }
        }
    }
}

@Composable
private fun BrightBarcodeDialog(
    barcode: CardBarcode,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val is2D = remember(barcode.format) { is2DBarcodeFormat(barcode.format) }
    val bmp by produceState<Bitmap?>(null, barcode.format, barcode.value) {
        value = withContext(Dispatchers.Default) {
            OfflineBarcodeScanner.renderBitmap(
                barcode = barcode,
                width = if (is2D) 640 else 900,
                height = if (is2D) 640 else 280
            )
        }
    }

    DisposableEffect(context) {
        val window = context.findActivity()?.window
        val prevBrightness = window?.attributes?.screenBrightness
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = 1.0f
            window.attributes = lp
        }
        onDispose {
            if (window != null && prevBrightness != null) {
                val lp = window.attributes
                lp.screenBrightness = prevBrightness
                window.attributes = lp
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.White,
            contentColor = Color(0xFF111111),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    if (barcode.back) "${barcode.displayFormat} · Back" else barcode.displayFormat,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF111111)
                )
                val image = bmp
                if (image != null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(Color.White, RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = image.asImageBitmap(),
                            contentDescription = barcode.displayFormat,
                            contentScale = ContentScale.Fit,
                            modifier = if (is2D) {
                                Modifier.fillMaxWidth().aspectRatio(1f)
                            } else {
                                Modifier.fillMaxWidth().height(150.dp)
                            }
                        )
                    }
                }
                SelectionContainer {
                    Text(
                        barcode.value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF333333)
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onCopy) {
                        Text("Copy")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onDismiss) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

@Composable
private fun CardFieldEditorDialog(
    request: CardFieldEditorRequest,
    hasCardText: Boolean,
    onPickFromText: ((currentLabel: String, currentValue: String) -> Unit)?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (key: String, label: String, value: String) -> Unit
) {
    var label by remember(request) { mutableStateOf(request.initialLabel) }
    var value by remember(request) { mutableStateOf(request.initialValue) }
    val canSave = label.trim().isNotEmpty() && value.trim().isNotEmpty()

    fun saveNow() {
        val cleanLabel = label.trim()
        val cleanValue = value.trim()
        if (cleanLabel.isEmpty() || cleanValue.isEmpty()) return
        val initKey = request.initialKey.trim().lowercase(java.util.Locale.ROOT)
        // Preserve semantic identity keys ("name", "role", "department", "company") even when the user
        // customizes the display label (e.g. "中文名", "English name", "第二职位", "兼任组织").
        val key = when {
            initKey in identityFieldKeys -> initKey
            initKey.isNotBlank() &&
                (request.initialLabel.isBlank() || cleanLabel.equals(request.initialLabel.trim(), ignoreCase = true)) -> initKey
            else -> cleanLabel.lowercase(java.util.Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{N}]+"""), "_")
                .trim('_')
                .ifBlank { "field_${cleanLabel.hashCode().toUInt().toString(16)}" }
        }
        onSave(key, cleanLabel, cleanValue)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (request.existing != null || request.isPrimaryIdentity) "Edit field" else "Add field") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(40) },
                    label = { Text("Label") },
                    placeholder = { Text("e.g. English name, Venue, Seat") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.take(240) },
                    label = { Text("Value") },
                    minLines = 1,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { saveNow() })
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (hasCardText && onPickFromText != null) {
                        TextButton(
                            onClick = { onPickFromText(label, value) },
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            PickTextIcon(Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pick text")
                        }
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    if (onDelete != null) {
                        TextButton(
                            onClick = onDelete,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Remove")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = ::saveNow, enabled = canSave) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AddFieldSheet(
    card: Card,
    missingSpecs: List<CardFieldSpec>,
    canRescan: Boolean,
    onDismiss: () -> Unit,
    onAddTitle: () -> Unit,
    onAddIdentityTarget: (PickTarget) -> Unit,
    onAddContactTarget: (PickTarget) -> Unit,
    onAddSocial: () -> Unit,
    onAddCardDetail: (CardFieldSpec?) -> Unit,
    onAddTags: () -> Unit,
    onAddNotes: () -> Unit,
    onRescan: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Add field", style = MaterialTheme.typography.titleLarge)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Fields",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (card.title.isBlank()) {
                        AssistChip(onClick = onAddTitle, label = { Text("Title") })
                    }
                    // Always allow adding additional names (e.g. Chinese + English), roles, departments, organizations.
                    AssistChip(onClick = { onAddIdentityTarget(PickTarget.NAME) }, label = { Text("Name") })
                    AssistChip(onClick = { onAddIdentityTarget(PickTarget.ROLE) }, label = { Text("Job title") })
                    AssistChip(onClick = { onAddIdentityTarget(PickTarget.DEPARTMENT) }, label = { Text("Department") })
                    AssistChip(onClick = { onAddIdentityTarget(PickTarget.COMPANY) }, label = { Text("Organization") })
                    AssistChip(onClick = { onAddContactTarget(PickTarget.PHONE) }, label = { Text("Phone") })
                    AssistChip(onClick = { onAddContactTarget(PickTarget.FAX) }, label = { Text("Fax") })
                    AssistChip(onClick = { onAddContactTarget(PickTarget.EMAIL) }, label = { Text("Email") })
                    AssistChip(onClick = { onAddContactTarget(PickTarget.WEBSITE) }, label = { Text("Website") })
                    AssistChip(onClick = onAddSocial, label = { Text("Social") })
                    AssistChip(onClick = { onAddContactTarget(PickTarget.ADDRESS) }, label = { Text("Address") })
                    AssistChip(onClick = onAddTags, label = { Text("Tags") })
                    if (card.notes.isBlank()) {
                        AssistChip(onClick = onAddNotes, label = { Text("Notes") })
                    }
                    AssistChip(
                        onClick = { onAddCardDetail(null) },
                        leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(16.dp)) },
                        label = { Text("Custom field") }
                    )
                }
            }

            if (missingSpecs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${card.cardType.label} presets",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (spec in missingSpecs) {
                            AssistChip(
                                onClick = { onAddCardDetail(spec) },
                                leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(16.dp)) },
                                label = { Text(spec.label) }
                            )
                        }
                    }
                }
            }

            if (canRescan) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                TextButton(onClick = onRescan) {
                    Text("Recognize text & fields again")
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}
