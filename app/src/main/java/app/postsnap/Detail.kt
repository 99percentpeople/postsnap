package app.postsnap

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val coreContactSlots = listOf(ContactType.PHONE, ContactType.EMAIL)

private data class PickRequest(
    val target: PickTarget,
    val initialValue: String = "",
    val editingIndex: Int? = null,
    val multiSelect: Boolean = false,
    val platformLabel: String = ""
)

private data class SocialEditorRequest(
    val initialPlatform: String = "WhatsApp",
    val initialValue: String = "",
    val editingIndex: Int? = null
)

@Composable
private fun SectionCard(
    title: String,
    icon: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 6.dp, bottom = 14.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 42.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (icon != null) {
                    icon()
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                trailing()
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Detail(album: Album, card: Card, cards: List<Card>) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val topBarHeight = 56.dp
    val titleSlotHeight = 52.dp
    val topBarPx = with(density) { topBarHeight.toPx() }
    val titleSlotPx = with(density) { titleSlotHeight.toPx() }
    val heroAtRest by remember { derivedStateOf { scrollState.value == 0 } }
    var editor by rememberSaveable { mutableStateOf("") }
    var editingTargetName by rememberSaveable { mutableStateOf("") }
    var editingMethodIndex by rememberSaveable { mutableIntStateOf(-1) }
    var inlineDraft by rememberSaveable { mutableStateOf("") }
    var savingInline by remember { mutableStateOf(false) }
    var pickRequest by remember { mutableStateOf<PickRequest?>(null) }
    var socialRequest by remember { mutableStateOf<SocialEditorRequest?>(null) }
    var addPersonFieldMenu by remember { mutableStateOf(false) }
    var selectToFill by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var editingCard by remember { mutableStateOf(false) }

    val back = album.showBack
    val side = if (back) card.back else card.front
    val frontThumb = remember(card.front.file) {
        album.thumbnails.get(album.shelf.file(card.front, true))?.asImageBitmap()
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
    val options = remember(frontText, backText) { ContactOptions(frontText, backText) }
    val suggestedName = remember(frontText, backText) { contactDraft(backText, frontText).name }

    val editingTarget = PickTarget.entries.firstOrNull { it.name == editingTargetName }
    fun startInline(target: PickTarget, initial: String, index: Int = -1) {
        editingTargetName = target.name
        editingMethodIndex = index
        inlineDraft = initial
    }
    fun cancelInline() {
        editingTargetName = ""
        editingMethodIndex = -1
        inlineDraft = ""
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
        notify: Boolean = false
    ) {
        val clean = rawValue.trim()
        when (target) {
            PickTarget.TITLE -> {
                savingInline = true
                album.run {
                    try {
                        album.shelf.edit(card.id, title = clean)
                        cancelInline()
                        if (notify) album.message("Saved to Title")
                    } finally { savingInline = false }
                }
            }
            PickTarget.NAME -> {
                savingInline = true
                album.run {
                    try {
                        album.shelf.edit(card.id, name = clean)
                        cancelInline()
                        if (notify) album.message("Saved to Name")
                    } finally { savingInline = false }
                }
            }
            PickTarget.ROLE -> {
                savingInline = true
                album.run {
                    try {
                        album.shelf.edit(card.id, role = clean)
                        cancelInline()
                        if (notify) album.message("Saved to Job title")
                    } finally { savingInline = false }
                }
            }
            PickTarget.DEPARTMENT -> {
                savingInline = true
                album.run {
                    try {
                        album.shelf.edit(card.id, department = clean)
                        cancelInline()
                        if (notify) album.message("Saved to Department")
                    } finally { savingInline = false }
                }
            }
            PickTarget.COMPANY -> {
                savingInline = true
                album.run {
                    try {
                        album.shelf.edit(card.id, company = clean)
                        cancelInline()
                        if (notify) album.message("Saved to Organization")
                    } finally { savingInline = false }
                }
            }
            PickTarget.NOTES -> {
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
                val resolved = if (platformLabel.isNotBlank()) socialMethodFor(platformLabel, clean)
                else ContactMethod(type, clean)
                if (editingIndex != null && editingIndex in card.methods.indices) {
                    val existing = card.methods[editingIndex]
                    val updated = if (clean.isEmpty()) null else {
                        if (platformLabel.isNotBlank()) resolved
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

        // 3. Single continuous Title: centered below postcard (up to full content width) at rest,
        // gliding smoothly beside mini-postcard in Top Bar while adapting its max width cleanly.
        val displayHeading = card.displayTitle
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
                    if (displayHeading.isEmpty()) {
                        alpha = (1f - p * 2.2f).coerceIn(0f, 1f)
                    }
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = "Edit title") { editor = "Edit title" }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                displayHeading.ifEmpty { "Add title" },
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = if (displayHeading.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                color = if (displayHeading.isNotEmpty()) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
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

        // 4. Scrollable metadata cards clipped strictly below Top Bar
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

            val detectedRole = options.roles.firstOrNull().orEmpty()
            val detectedDepartment = options.departments.firstOrNull().orEmpty()
            val detectedCompany = options.companies.firstOrNull().orEmpty()
            val showRole = card.role.isNotBlank() || detectedRole.isNotBlank() || editingTarget == PickTarget.ROLE
            val showDepartment = card.department.isNotBlank() || detectedDepartment.isNotBlank() || editingTarget == PickTarget.DEPARTMENT
            val showCompany = card.company.isNotBlank() || detectedCompany.isNotBlank() || editingTarget == PickTarget.COMPANY
            val hiddenPersonTargets = buildList {
                if (!showRole) add(PickTarget.ROLE)
                if (!showDepartment) add(PickTarget.DEPARTMENT)
                if (!showCompany) add(PickTarget.COMPANY)
            }

            // 1. Standalone Person section (Name always shown; Role / Department / Organization shown if filled, detected, or added via +)
            SectionCard(
                title = "Person",
                icon = { Icon(Icons.Default.Person, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary) },
                trailing = {
                    if (hiddenPersonTargets.isNotEmpty()) Box {
                        IconButton(onClick = {
                            if (hiddenPersonTargets.size == 1) startInline(hiddenPersonTargets.single(), "")
                            else addPersonFieldMenu = true
                        }) {
                            Icon(Icons.Default.Add, "Add person field")
                        }
                        DropdownMenu(addPersonFieldMenu, { addPersonFieldMenu = false }) {
                            hiddenPersonTargets.forEach { target ->
                                DropdownMenuItem(
                                    text = { Text(target.title) },
                                    leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        addPersonFieldMenu = false
                                        startInline(target, "")
                                    }
                                )
                            }
                        }
                    }
                }
            ) {
                SingleInlineField(
                    label = "Name",
                    value = card.name,
                    placeholder = "Tap to add name",
                    isEditing = editingTarget == PickTarget.NAME,
                    draft = inlineDraft,
                    saving = savingInline,
                    hasCardText = hasCardText,
                    suggestedHint = if (card.name.isBlank() && suggestedName.isNotBlank()) suggestedName else null,
                    onDraftChange = { inlineDraft = it },
                    onStartEdit = { startInline(PickTarget.NAME, card.name) },
                    onSave = { applyValue(PickTarget.NAME, inlineDraft) },
                    onCancel = ::cancelInline,
                    onCopy = { copyText(card.name, "Copied name") },
                    onPick = {
                        pickRequest = PickRequest(
                            target = PickTarget.NAME,
                            initialValue = if (editingTarget == PickTarget.NAME) inlineDraft else card.name
                        )
                    },
                    onQuickUseSuggested = { applyValue(PickTarget.NAME, suggestedName) }
                )
                if (showRole) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SingleInlineField(
                        label = "Job title",
                        value = card.role,
                        placeholder = "Tap to add job title",
                        isEditing = editingTarget == PickTarget.ROLE,
                        draft = inlineDraft,
                        saving = savingInline,
                        hasCardText = hasCardText,
                        suggestedHint = if (card.role.isBlank() && detectedRole.isNotBlank()) detectedRole else null,
                        onDraftChange = { inlineDraft = it },
                        onStartEdit = { startInline(PickTarget.ROLE, card.role) },
                        onSave = { applyValue(PickTarget.ROLE, inlineDraft) },
                        onCancel = ::cancelInline,
                        onCopy = { copyText(card.role, "Copied job title") },
                        onPick = {
                            pickRequest = PickRequest(
                                target = PickTarget.ROLE,
                                initialValue = if (editingTarget == PickTarget.ROLE) inlineDraft else card.role
                            )
                        },
                        onQuickUseSuggested = { applyValue(PickTarget.ROLE, detectedRole) }
                    )
                }
                if (showDepartment) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SingleInlineField(
                        label = "Department",
                        value = card.department,
                        placeholder = "Tap to add department",
                        isEditing = editingTarget == PickTarget.DEPARTMENT,
                        draft = inlineDraft,
                        saving = savingInline,
                        hasCardText = hasCardText,
                        suggestedHint = if (card.department.isBlank() && detectedDepartment.isNotBlank()) detectedDepartment else null,
                        onDraftChange = { inlineDraft = it },
                        onStartEdit = { startInline(PickTarget.DEPARTMENT, card.department) },
                        onSave = { applyValue(PickTarget.DEPARTMENT, inlineDraft) },
                        onCancel = ::cancelInline,
                        onCopy = { copyText(card.department, "Copied department") },
                        onPick = {
                            pickRequest = PickRequest(
                                target = PickTarget.DEPARTMENT,
                                initialValue = if (editingTarget == PickTarget.DEPARTMENT) inlineDraft else card.department
                            )
                        },
                        onQuickUseSuggested = { applyValue(PickTarget.DEPARTMENT, detectedDepartment) }
                    )
                }
                if (showCompany) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SingleInlineField(
                        label = "Organization",
                        value = card.company,
                        placeholder = "Tap to add organization",
                        isEditing = editingTarget == PickTarget.COMPANY,
                        draft = inlineDraft,
                        saving = savingInline,
                        hasCardText = hasCardText,
                        suggestedHint = if (card.company.isBlank() && detectedCompany.isNotBlank()) detectedCompany else null,
                        onDraftChange = { inlineDraft = it },
                        onStartEdit = { startInline(PickTarget.COMPANY, card.company) },
                        onSave = { applyValue(PickTarget.COMPANY, inlineDraft) },
                        onCancel = ::cancelInline,
                        onCopy = { copyText(card.company, "Copied organization") },
                        onPick = {
                            pickRequest = PickRequest(
                                target = PickTarget.COMPANY,
                                initialValue = if (editingTarget == PickTarget.COMPANY) inlineDraft else card.company
                            )
                        },
                        onQuickUseSuggested = { applyValue(PickTarget.COMPANY, detectedCompany) }
                    )
                }
            }

            // 2. Standalone Address section (supports multiple addresses + pick from text)
            val addressIndices = card.methods.indices.filter { card.methods[it].type == ContactType.ADDRESS }
            val selectedAddressKeys = addressIndices.map { card.methods[it].key }.toSet()
            val suggestedAddresses = remember(options) { options.suggested(ContactType.ADDRESS) }
            val unaddedAddressCount = suggestedAddresses.count { it.method.key !in selectedAddressKeys }
            SectionCard(
                title = "Address",
                icon = { Icon(Icons.Default.LocationOn, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary) },
                trailing = {
                    if (unaddedAddressCount > 0) {
                        SuggestionBadge("$unaddedAddressCount suggested") {
                            pickRequest = PickRequest(PickTarget.ADDRESS, multiSelect = true)
                        }
                    }
                    if (hasCardText) {
                        IconButton(
                            { pickRequest = PickRequest(PickTarget.ADDRESS, multiSelect = true) },
                            Modifier.semantics { contentDescription = "Pick Address from text" }
                        ) { PickTextIcon() }
                    }
                    IconButton({ startInline(PickTarget.ADDRESS, "", index = -1) }) {
                        Icon(Icons.Default.Add, "Add Address")
                    }
                }
            ) {
                if (addressIndices.isEmpty() && editingTarget != PickTarget.ADDRESS) {
                    Text(
                        if (hasCardText) "Tap + to add, or pick from card text" else "Tap + to add an address",
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (hasCardText) pickRequest = PickRequest(PickTarget.ADDRESS, multiSelect = true)
                                else startInline(PickTarget.ADDRESS, "", index = -1)
                            }
                            .padding(vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                addressIndices.forEachIndexed { ordinal, index ->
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
                            showPlatform = false,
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
                if (editingTarget == PickTarget.ADDRESS && editingMethodIndex == -1) {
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
                        onPick = { pickRequest = PickRequest(PickTarget.ADDRESS, initialValue = inlineDraft) }
                    )
                }
            }

            // 3. Flexible Contact section: Phone & Email as base slots + dynamic Social accounts
            val socialIndices = card.methods.indices.filter {
                val type = card.methods[it].type
                type != ContactType.PHONE && type != ContactType.EMAIL && type != ContactType.ADDRESS
            }
            val savedMethodKeys = card.methods.map { it.key }.toSet()
            val suggestedSocials = remember(options, savedMethodKeys) {
                options.suggestions.map { it.method }.filter {
                    it.type != ContactType.PHONE && it.type != ContactType.EMAIL &&
                        it.type != ContactType.ADDRESS && it.key !in savedMethodKeys
                }
            }
            SectionCard(
                title = "Contact",
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_contact_section),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailing = {
                    IconButton(onClick = { socialRequest = SocialEditorRequest() }) {
                        Icon(Icons.Default.Add, "Add social account")
                    }
                }
            ) {
                // Core slots: Phone and Email
                coreContactSlots.forEach { type ->
                    val target = PickTarget.entries.first { it.contactType == type }
                    val indices = card.methods.indices.filter { card.methods[it].type == type }
                    val selectedKeys = indices.map { card.methods[it].key }.toSet()
                    val suggested = remember(options, type) { options.suggested(type) }
                    val unaddedCount = suggested.count { it.method.key !in selectedKeys }
                    val addingHere = editingTarget == target && editingMethodIndex == -1

                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable {
                                    if (hasCardText) pickRequest = PickRequest(target, multiSelect = true)
                                    else startInline(target, "", index = -1)
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PlatformIcon(type.title, type, Modifier.size(16.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(
                                type.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (unaddedCount > 0) {
                                Spacer(Modifier.width(8.dp))
                                SuggestionBadge("$unaddedCount suggested") {
                                    pickRequest = PickRequest(target, multiSelect = true)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (hasCardText) {
                                IconButton(
                                    onClick = { pickRequest = PickRequest(target, multiSelect = true) },
                                    modifier = Modifier.size(38.dp).semantics {
                                        contentDescription = "Pick ${type.title} from text"
                                    }
                                ) { PickTextIcon() }
                            }
                            IconButton(
                                onClick = { startInline(target, "", index = -1) },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(Icons.Default.Add, "Add ${type.title}", Modifier.size(20.dp))
                            }
                        }

                        indices.forEachIndexed { ordinal, index ->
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
                                    showPlatform = false,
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
                                onPick = { pickRequest = PickRequest(target, initialValue = inlineDraft) }
                            )
                        }
                        HorizontalDivider(
                            Modifier.padding(vertical = 2.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }

                // Dynamic Social / Other accounts (added on demand — not hardcoded)
                if (socialIndices.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text(
                            "Social & accounts",
                            Modifier.padding(vertical = 4.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        socialIndices.forEachIndexed { ordinal, index ->
                            val method = card.methods[index]
                            val target = PickTarget.entries.firstOrNull { it.contactType == method.type } ?: PickTarget.OTHER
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
                                    showPlatform = true,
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
                    }
                }

                // 1-tap suggested social/website pills detected in OCR
                if (suggestedSocials.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (item in suggestedSocials) {
                            AssistChip(
                                onClick = { album.run { album.shelf.addMethod(card.id, item) } },
                                leadingIcon = { PlatformIcon(item.platform, item.type, Modifier.size(16.dp)) },
                                label = {
                                    Text("${item.platform}: ${item.value}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            )
                        }
                    }
                }

                TextButton(
                    onClick = { socialRequest = SocialEditorRequest() },
                    modifier = Modifier.padding(top = 4.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add social account")
                }
            }

            // 4. Tags section
            SectionCard(
                title = "Tags",
                trailing = {
                    TextButton({ editor = "Edit tags" }) {
                        Text(if (card.tags.isEmpty()) "Add tags" else "Edit")
                    }
                }
            ) {
                if (card.tags.isEmpty()) {
                    Text(
                        "No tags",
                        Modifier.fillMaxWidth().clickable { editor = "Edit tags" }.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().clickable { editor = "Edit tags" }.padding(top = 2.dp),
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
                }
            }

            // 5. Standalone Notes section
            SectionCard(
                title = "Notes",
                trailing = {
                    if (card.notes.isNotBlank() && editingTarget != PickTarget.NOTES) {
                        IconButton({ copyText(card.notes, "Copied notes") }, Modifier.size(38.dp)) {
                            CopyIcon()
                        }
                    }
                    if (hasCardText) {
                        IconButton(
                            { pickRequest = PickRequest(PickTarget.NOTES, initialValue = card.notes) },
                            Modifier.size(38.dp)
                        ) { PickTextIcon() }
                    }
                    IconButton(
                        { startInline(PickTarget.NOTES, card.notes) },
                        Modifier.size(38.dp)
                    ) {
                        Icon(Icons.Default.Edit, "Edit notes", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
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
                    Text(
                        card.notes.ifBlank { "Tap to add a note" },
                        Modifier
                            .fillMaxWidth()
                            .clickable { startInline(PickTarget.NOTES, card.notes) }
                            .padding(vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (card.notes.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // 6. Recognized text section with direct select-to-fill into any field (including Social)
            if (side != null) {
                SectionCard(
                    title = if (side.correction != null) "Recognized text · Edited" else "Recognized text",
                    trailing = {
                        if (side.text.isNotBlank()) {
                            FilterChip(
                                selected = selectToFill,
                                onClick = { selectToFill = !selectToFill },
                                label = { Text("Select to fill") }
                            )
                            IconButton({ copyText(side.text, "Copied text") }, Modifier.size(38.dp)) {
                                CopyIcon()
                            }
                        }
                        IconButton({ editor = "Review text" }, Modifier.size(38.dp)) {
                            Icon(Icons.Default.Edit, "Review", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                ) {
                    if (side.text.isNotBlank() && selectToFill) {
                        QuickSelectTextAssigner(
                            text = side.text,
                            card = card,
                            onAssign = { target, span -> applyValue(target, span, notify = true) },
                            onAssignSocial = { span ->
                                val parsed = parseMethod(span)
                                val guessedPlatform = when {
                                    parsed.label.isNotBlank() -> parsed.platform
                                    parsed.type == ContactType.WECHAT -> "WeChat"
                                    parsed.type == ContactType.WEBSITE -> "Website"
                                    else -> "WhatsApp"
                                }
                                socialRequest = SocialEditorRequest(
                                    initialPlatform = guessedPlatform,
                                    initialValue = if (parsed.label.isNotBlank() || parsed.type == ContactType.WECHAT) parsed.value else span
                                )
                            },
                            onCopy = { span -> copyText(span, "Copied selection") }
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                side.text.ifBlank {
                                    when (side.state) {
                                        "pending" -> "Reading text…"
                                        "failed" -> "Text recognition failed"
                                        else -> "No text found"
                                    }
                                },
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (side.state != "pending") {
                            TextButton({ album.run { album.shelf.retry(side) } }) {
                                Text("Read again")
                            }
                        }
                        if (side.text.isNotBlank() && !selectToFill) {
                            TextButton({ editor = "Review text" }) {
                                Text("Review & edit")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            }
        }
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
                applyValue(req.target, value, editingIndex = req.editingIndex, platformLabel = req.platformLabel)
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
            activeBack = back && card.back != null,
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
private fun SuggestionBadge(label: String, onClick: () -> Unit) {
    Text(
        label,
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer
    )
}

@Composable
private fun SingleInlineField(
    label: String,
    value: String,
    placeholder: String,
    isEditing: Boolean,
    draft: String,
    saving: Boolean,
    hasCardText: Boolean,
    suggestedHint: String?,
    onDraftChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onPick: () -> Unit,
    onQuickUseSuggested: () -> Unit
) {
    if (isEditing) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(onClick = onStartEdit).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    value.ifBlank { placeholder },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (value.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                    color = if (value.isNotBlank()) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (suggestedHint != null) {
                    Spacer(Modifier.height(4.dp))
                    SuggestionBadge("Use \"$suggestedHint\"", onQuickUseSuggested)
                }
            }
            if (value.isNotBlank()) {
                IconButton(onCopy, Modifier.size(38.dp)) { CopyIcon() }
            }
            if (hasCardText) {
                IconButton(onPick, Modifier.size(38.dp).semantics { contentDescription = "Pick $label from text" }) {
                    PickTextIcon()
                }
            }
            IconButton(onStartEdit, Modifier.size(38.dp)) {
                Icon(Icons.Default.Edit, "Edit $label", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
        if (target != PickTarget.PHONE || draft.isBlank()) null
        else formatPhoneNumber(draft).takeIf { it.isNotBlank() && it != draft.trim() }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
    showPlatform: Boolean,
    onEdit: () -> Unit,
    onChangePlatform: (() -> Unit)?,
    onPick: () -> Unit,
    onCopy: () -> Unit,
    onContact: (() -> Unit)?,
    onUseAsName: () -> Unit,
    onRemove: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val accent = platformAccentColor(method.platform, method.type)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onEdit)
            .padding(start = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showPlatform) {
            ContactPlatformBadge(method, size = 34.dp, iconSize = 18.dp)
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            if (showPlatform) {
                Text(
                    method.platform,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = accent
                )
            }
            Text(method.value, style = MaterialTheme.typography.bodyMedium)
        }
        if (onContact != null) {
            IconButton(
                onClick = onContact,
                modifier = Modifier.size(36.dp).semantics {
                    contentDescription = "Contact via ${method.platform} ${method.value}"
                }
            ) {
                if (showPlatform) {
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
    if (card.name.isNotBlank() && normalize(card.name) == norm) return "Name"
    if (card.role.isNotBlank() && normalize(card.role) == norm) return "Role"
    if (card.department.isNotBlank() && normalize(card.department) == norm) return "Dept"
    if (card.company.isNotBlank() && normalize(card.company) == norm) return "Org"
    if (card.title.isNotBlank() && normalize(card.title) == norm) return "Title"
    val matchedMethod = card.methods.firstOrNull { method ->
        normalize(method.value) == norm ||
            (method.type == ContactType.PHONE && method.value.filter(Char::isDigit).let { d ->
                d.length >= 7 && d == clean.filter(Char::isDigit)
            })
    }
    return matchedMethod?.platform
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickSelectTextAssigner(
    text: String,
    card: Card,
    onAssign: (PickTarget, String) -> Unit,
    onAssignSocial: (String) -> Unit,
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
                    word, card.name, card.role, card.department, card.company, card.title, card.methods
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
                            PickTarget.ADDRESS, PickTarget.PHONE, PickTarget.EMAIL, PickTarget.TITLE,
                            PickTarget.NOTES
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
                    val titleFallback = card.name.trim().ifBlank { card.company.trim() }
                    OutlinedTextField(
                        text, { text = it.take(80) }, Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Title (optional)") },
                        placeholder = {
                            Text(
                                if (titleFallback.isNotEmpty()) "Leave blank to use \"$titleFallback\""
                                else "Leave blank for no title",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        supportingText = if (titleFallback.isNotEmpty() && text.isBlank()) {
                            { Text("Blank title will show \"$titleFallback\"") }
                        } else null,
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
