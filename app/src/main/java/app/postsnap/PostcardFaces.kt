package app.postsnap

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sign

// Both faces are loaded before rotating. Their normals point in opposite directions,
// so only the surface facing the viewer is drawn, including during a reversed drag.
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PostcardFaces(
    front: ImageBitmap, back: ImageBitmap?, showingBack: Boolean,
    turn: () -> Unit, scan: () -> Unit, modifier: Modifier = Modifier,
    onDelete: () -> Unit,
    onSwap: (() -> Unit)? = null, onEdit: (() -> Unit)? = null, onRetake: ((Boolean) -> Unit)? = null,
    onExport: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    externalMenuOpen: Boolean = false,
    onExternalMenuDismiss: () -> Unit = {},
    heroEnabled: Boolean = true,
    dismissPreview: (() -> Unit)? = null, enabled: Boolean = true,
    onInteracting: (Boolean) -> Unit = {}, cardTitle: String = "",
    cardId: Long? = null, hasBack: Boolean = back != null, backAspect: Float? = null,
    frontSpin: Float = 0f, backSpin: Float = 0f
) {
    val compact = dismissPreview != null
    val scope = rememberCoroutineScope()
    val flip by rememberUpdatedState(turn)
    var heading by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var degrees by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val showMenu = menu || externalMenuOpen
    fun closeMenu() {
        menu = false
        onExternalMenuDismiss()
    }
    val interacting = dragging || settling || showMenu
    LaunchedEffect(interacting) { onInteracting(interacting) }
    val reversed by remember { derivedStateOf { abs(degrees) >= 90f } }
    val visibleBack = showingBack xor reversed
    val empty = showingBack && !hasBack
    val side = if (visibleBack) "Back" else "Front"

    fun settle(destination: Float) {
        if (settling) return
        settling = true
        scope.launch {
            try {
                val duration = (430 * abs(destination-degrees) / 180f).toInt().coerceAtLeast(110)
                animate(degrees,destination,animationSpec=tween(duration)) { value,_ -> degrees = value }
                if (destination != 0f) flip()
            } finally {
                degrees = 0f
                heading = 0f
                settling = false
            }
        }
    }
    fun tapFlip() {
        if (settling || dragging) return
        heading = 0f
        settle(if (showingBack) 180f else -180f)
    }

    val gestures = Modifier.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        var travel = Offset.Zero
        fun finish(cancelled: Boolean) {
            if (!dragging) return
            dragging = false
            settle(if (!cancelled && degrees >= 38f) 180f else 0f)
        }
        detectDragGestures(
            onDragStart = {
                travel = Offset.Zero
                dragging = !settling
            },
            onDragEnd = { finish(false) },
            onDragCancel = { finish(true) }
        ) { change, delta ->
            change.consume()
            if (dragging) {
                travel += delta
                heading = Math.toDegrees(atan2(travel.y,travel.x).toDouble()).toFloat()
                val fraction = Offset(travel.x/size.width,travel.y/size.height).getDistance()
                degrees = (180f*fraction).coerceAtMost(180f)
            }
        }
    }
    BoxWithConstraints(modifier,contentAlignment = Alignment.Center) {
        val limit = if (compact) maxHeight else 396.dp
        fun ratio(image: ImageBitmap) = image.width.toFloat()/image.height
        val targetFrontRatio = ratio(front)
        val targetBackRatio = back?.let(::ratio) ?: backAspect ?: targetFrontRatio
        val frontRatio by animateFloatAsState(
            targetValue = targetFrontRatio,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
            label = "frontFaceRatio"
        )
        val backRatio by animateFloatAsState(
            targetValue = targetBackRatio,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
            label = "backFaceRatio"
        )
        val height by animateDpAsState(
            targetValue = minOf(limit, maxOf(maxWidth / targetFrontRatio, maxWidth / targetBackRatio)),
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
            label = "facesHeight"
        )
        Box(Modifier.fillMaxWidth().height(height),contentAlignment = Alignment.Center) {
            for (isBack in listOf(false,true)) {
                val picture = if (isBack) back else front
                val aspect = if (isBack) backRatio else frontRatio
                val faceSpin = if (isBack) backSpin else frontSpin
                val width = minOf(this@BoxWithConstraints.maxWidth,height*aspect)
                // Rotate into the drag direction, flip about the local Y axis,
                // then cancel the in-plane rotation so both faces end upright.
                val heroMod = if (cardId != null && !compact && isBack == showingBack && heroEnabled) {
                    Modifier.sharedCardHero(cardId, cornerRadius = 12.dp)
                } else Modifier
                val face = heroMod
                    .width(width).aspectRatio(aspect)
                    .graphicsLayer { rotationZ = heading }
                    .graphicsLayer {
                        val angle = degrees
                        val other = isBack != showingBack
                        alpha = if (other == (abs(angle) >= 90f)) 1f else 0f
                        val rotation = if (other) angle - sign(angle)*180f else angle
                        cameraDistance = 10f*density
                        rotationY = rotation
                        val shrink = 1f - .07f*(1f-abs(90f-abs(angle))/90f)
                        scaleX = shrink
                        scaleY = shrink
                    }.graphicsLayer {
                        rotationZ = -heading + faceSpin
                        if (faceSpin != 0f) {
                            val spinFrac = (abs(faceSpin) % 90f) / 90f
                            val spinScale = 1f - 0.08f * kotlin.math.sin(spinFrac * kotlin.math.PI).toFloat()
                            scaleX = spinScale
                            scaleY = spinScale
                        }
                        shadowElevation = (if (compact) 6.dp else 3.dp).toPx()
                        shape = RoundedCornerShape(if (compact) 7.dp else 12.dp)
                        clip = true
                    }.drawWithContent {
                        drawContent()
                        drawRect(Color.Black,alpha = .22f * (1f-abs(90f-abs(degrees))/90f))
                    }
                if (picture != null) Image(picture,null,face)
                else if (isBack && hasBack) Box(
                    face.background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp) }
                else Column(face.background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Default.Add,null,tint = MaterialTheme.colorScheme.primary)
                    if (!compact) Text("Tap to scan back",style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            // Only the card itself owns a swipe. Its margins remain scrollable.
            val aspect = if (showingBack) backRatio else ratio(front)
            Box(Modifier.width(minOf(this@BoxWithConstraints.maxWidth,height*aspect))
                .aspectRatio(aspect).then(gestures)
                .semantics { contentDescription = if (compact) "New postcard" else "$side of postcard" }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    enabled = enabled, onLongClickLabel = "Edit postcard",
                    onLongClick = {
                        if (!settling && !dragging) {
                            if (onLongPress != null) onLongPress() else menu = true
                        }
                    },
                    onClickLabel = if (empty) "Scan back" else "Flip postcard",
                    onClick = {
                        if (!settling && !dragging) {
                            if (empty) scan() else tapFlip()
                        }
                    }
                ))
        }
    }
    if (showMenu) CardOptionsSheet(
        close = ::closeMenu,
        onDelete = onDelete,
        preview = { Image(front, "Postcard to delete", it, contentScale = ContentScale.Crop) },
        title = cardTitle.ifBlank { if (compact) "New postcard" else "" },
        subtitle = if (back != null) "Both sides" else "Front only"
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CardQuickTile(
                label = if (showingBack) "Show front" else "Show back",
                icon = { FlipCardIcon(Modifier.size(19.dp)) },
                modifier = Modifier.weight(1f)
            ) { closeMenu(); tapFlip() }
            if (onExport != null) {
                CardQuickTile(
                    label = "Share",
                    icon = { Icon(Icons.Default.Share, null, Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f)
                ) { closeMenu(); onExport() }
            }
            when {
                empty -> CardQuickTile(
                    label = "Scan back",
                    icon = { RetakeCameraIcon(Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f)
                ) { closeMenu(); scan() }
                dismissPreview != null -> CardQuickTile(
                    label = "Dismiss",
                    icon = { Icon(Icons.Default.Close, null, Modifier.size(19.dp)) },
                    modifier = Modifier.weight(1f)
                ) { closeMenu(); dismissPreview() }
                onEdit != null -> CardQuickTile(
                    label = "Edit title",
                    icon = { Icon(Icons.Default.Edit, null, Modifier.size(18.dp)) },
                    modifier = Modifier.weight(1f)
                ) { closeMenu(); onEdit() }
            }
        }
        val hasCameraGroup = onRetake != null || (onSwap != null && back != null) ||
            (empty && (onEdit != null || dismissPreview != null))
        if (hasCameraGroup) {
            CardActionGroup {
                var hasRows = false
                if (onRetake != null) {
                    hasRows = true
                    if (back != null) {
                        CardSplitActionRow(
                            leftLabel = "Retake front",
                            leftIcon = { RetakeCameraIcon(Modifier.size(18.dp)) },
                            onLeft = { closeMenu(); onRetake(false) },
                            rightLabel = "Retake back",
                            rightIcon = { RetakeCameraIcon(Modifier.size(18.dp)) },
                            onRight = { closeMenu(); onRetake(true) }
                        )
                    } else {
                        CardAction("Retake front", icon = { RetakeCameraIcon(Modifier.size(19.dp)) }) {
                            closeMenu(); onRetake(false)
                        }
                    }
                }
                if (onSwap != null && back != null) {
                    if (hasRows) HorizontalDivider(
                        Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    hasRows = true
                    CardAction("Swap front and back", icon = { SwapIcon(Modifier.size(19.dp)) }) {
                        closeMenu(); onSwap()
                    }
                }
                if (empty && onEdit != null) {
                    if (hasRows) HorizontalDivider(
                        Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    hasRows = true
                    CardAction("Edit title", icon = { Icon(Icons.Default.Edit, null, Modifier.size(19.dp)) }) {
                        closeMenu(); onEdit()
                    }
                }
                if (empty && dismissPreview != null) {
                    if (hasRows) HorizontalDivider(
                        Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    CardAction("Dismiss preview", icon = { Icon(Icons.Default.Close, null, Modifier.size(19.dp)) }) {
                        closeMenu(); dismissPreview()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostcardEditSheet(
    card: Card,
    album: Album,
    activeBack: Boolean = false,
    onEditTitle: (() -> Unit)? = null,
    onScanBack: () -> Unit,
    onRetake: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val latestCard by rememberUpdatedState(card)
    val latestActiveBack by rememberUpdatedState(activeBack && card.back != null)
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val rotateIconAngle = remember { Animatable(0f) }

    fun triggerRotate() {
        if (busy) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            rotateIconAngle.animateTo(
                rotateIconAngle.value + 90f,
                spring(dampingRatio = 0.72f, stiffness = 360f)
            )
        }
        busy = true
        val targetCard = latestCard
        val targetBack = latestActiveBack
        scope.launch {
            try {
                album.rotate(targetCard, targetBack, 1)
            } catch (_: Exception) {
                album.message("Couldn't rotate photo. Please try again.")
            } finally {
                busy = false
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete postcard?") },
            text = {
                Text("This permanently deletes the whole postcard, including both sides, text and contact details saved with it.")
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    onDismiss()
                    onDelete()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        )
        return
    }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !busy || it != SheetValue.Hidden }
        )
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Edit postcard",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = buildList {
                        card.displayTitle.takeIf(String::isNotBlank)?.let(::add)
                        add(if (card.back != null) "Both sides" else "Front only")
                    }.joinToString(" · ")
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(enabled = !busy, onClick = onDismiss)
                        .semantics { contentDescription = "Close edit postcard" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            CardActionGroup {
                CardAction(
                    "Rotate 90°",
                    icon = {
                        RotateRightIcon(Modifier.size(19.dp).graphicsLayer { rotationZ = rotateIconAngle.value })
                    },
                    enabled = !busy
                ) {
                    triggerRotate()
                }
                HorizontalDivider(
                    Modifier.padding(horizontal = 14.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                if (card.back != null) {
                    CardSplitActionRow(
                        leftLabel = "Retake front",
                        leftIcon = { RetakeCameraIcon(Modifier.size(18.dp)) },
                        onLeft = { onDismiss(); onRetake(false) },
                        rightLabel = "Retake back",
                        rightIcon = { RetakeCameraIcon(Modifier.size(18.dp)) },
                        onRight = { onDismiss(); onRetake(true) },
                        enabled = !busy
                    )
                    HorizontalDivider(
                        Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    CardAction("Swap front and back", icon = { SwapIcon(Modifier.size(19.dp)) }, enabled = !busy) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        busy = true
                        scope.launch {
                            try {
                                album.shelf.swap(latestCard)
                            } catch (_: Exception) {
                                album.message("Couldn't swap sides. Please try again.")
                            } finally {
                                busy = false
                            }
                        }
                    }
                } else {
                    CardAction("Retake front", icon = { RetakeCameraIcon(Modifier.size(19.dp)) }, enabled = !busy) {
                        onDismiss(); onRetake(false)
                    }
                    HorizontalDivider(
                        Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    CardAction("Add back", icon = { RetakeCameraIcon(Modifier.size(19.dp)) }, enabled = !busy) {
                        onDismiss(); onScanBack()
                    }
                }
                if (onEditTitle != null) {
                    HorizontalDivider(
                        Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    CardAction("Edit title", icon = { Icon(Icons.Default.Edit, null, Modifier.size(19.dp)) }, enabled = !busy) {
                        onDismiss(); onEditTitle()
                    }
                }
            }

            Surface(
                onClick = { if (!busy) confirmDelete = true },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.38f),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    Icon(
                        Icons.Default.Delete,
                        null,
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                    Text(
                        "Delete postcard",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CardOptionsSheet(
    close: () -> Unit,
    onDelete: () -> Unit,
    preview: @Composable (Modifier) -> Unit,
    title: String = "",
    subtitle: String = "",
    actions: @Composable ColumnScope.() -> Unit
) {
    var confirm by remember { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Delete postcard?") },
            text = {
                Text("This permanently deletes the whole postcard, including both sides, text and contact details saved with it.")
            },
            dismissButton = { TextButton(close) { Text("Cancel") } },
            confirmButton = {
                TextButton({ close(); onDelete() }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        )
        return
    }
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (title.isNotBlank()) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Card options",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (subtitle.isNotBlank()) {
                                Text(
                                    " · $subtitle",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Text(
                            "Card options",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(onClick = close)
                        .semantics { contentDescription = "Close options" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            actions()
            Surface(
                onClick = { confirm = true },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.38f),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    Icon(
                        Icons.Default.Delete,
                        null,
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                    Text(
                        "Delete postcard",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
internal fun CardActionGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun CardSplitActionRow(
    leftLabel: String,
    leftIcon: @Composable () -> Unit,
    onLeft: () -> Unit,
    rightLabel: String,
    rightIcon: @Composable () -> Unit,
    onRight: () -> Unit,
    enabled: Boolean = true
) {
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier
                .weight(1f)
                .clickable(enabled = enabled, onClick = onLeft)
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally)
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                leftIcon()
            }
            Text(
                leftLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        VerticalDivider(
            Modifier.padding(vertical = 10.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
        Row(
            Modifier
                .weight(1f)
                .clickable(enabled = enabled, onClick = onRight)
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally)
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                rightIcon()
            }
            Text(
                rightLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun CardQuickTile(
    label: String,
    subtitle: String? = null,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 11.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center
            ) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                    icon()
                }
            }
            Text(
                if (subtitle.isNullOrBlank()) label else "$label · $subtitle",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun CardAction(
    label: String,
    icon: (@Composable () -> Unit)? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    action: () -> Unit
) {
    val contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = action)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (icon != null) {
            CompositionLocalProvider(
                LocalContentColor provides if (destructive) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            ) { icon() }
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (destructive) FontWeight.Medium else FontWeight.Normal,
            color = contentColor
        )
    }
}
