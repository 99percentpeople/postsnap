@file:OptIn(ExperimentalSharedTransitionApi::class)

package app.postsnap

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class RouteTransitionKind {
    NONE,
    CARD_TO_DETAIL,
    DETAIL_TO_LIBRARY,
    OPEN_SCANNER,
    OPEN_ALBUM,
    OTHER
}

internal val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
internal val LocalAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }
internal val LocalRouteTransitionKind = compositionLocalOf { RouteTransitionKind.NONE }

private val heroBoundsTransform = BoundsTransform { _, _ ->
    spring(dampingRatio = 0.88f, stiffness = 480f)
}

private val containerBoundsTransform = BoundsTransform { _, _ ->
    spring(dampingRatio = 0.88f, stiffness = 420f)
}

/**
 * Shared element hero transition for a postcard image between Library tile and Detail hero.
 * Always apply BEFORE size/clip modifiers so SharedTransitionScope controls bounds cleanly.
 */
@Composable
internal fun Modifier.sharedCardHero(
    cardId: Long,
    cornerRadius: Dp = 14.dp,
    enabled: Boolean = true
): Modifier {
    if (!enabled) return this
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalAnimatedVisibilityScope.current ?: return this
    return with(shared) {
        this@sharedCardHero.sharedElement(
            sharedContentState = rememberSharedContentState(key = "card-hero-$cardId"),
            animatedVisibilityScope = animated,
            boundsTransform = heroBoundsTransform,
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(cornerRadius))
        )
    }
}

/**
 * Material container transform expanding the Library "Scan" FAB smoothly into the Scanner screen.
 */
@Composable
internal fun Modifier.sharedScannerLaunch(
    enabled: Boolean = true,
    cornerRadius: Dp = 20.dp
): Modifier {
    if (!enabled) return this
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalAnimatedVisibilityScope.current ?: return this
    return with(shared) {
        this@sharedScannerLaunch.sharedBounds(
            sharedContentState = rememberSharedContentState(key = "scanner-launch"),
            animatedVisibilityScope = animated,
            enter = fadeIn(tween(200, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(150)),
            boundsTransform = containerBoundsTransform,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(cornerRadius))
        )
    }
}

/**
 * Keeps the Library collapsible header above the flying shared postcard hero during Card ↔ Detail
 * transitions so the card glides cleanly underneath the header instead of painting over it.
 */
@Composable
internal fun Modifier.libraryHeaderOverlay(): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val animated = LocalAnimatedVisibilityScope.current ?: return this
    val kind = LocalRouteTransitionKind.current
    val keepAboveHero = kind == RouteTransitionKind.CARD_TO_DETAIL ||
        kind == RouteTransitionKind.DETAIL_TO_LIBRARY
    return with(shared) {
        with(animated) {
            this@libraryHeaderOverlay
                .renderInSharedTransitionScopeOverlay(
                    zIndexInOverlay = 1f,
                    renderInOverlay = { isTransitionActive && keepAboveHero }
                )
                .animateEnterExit(
                    enter = if (keepAboveHero) fadeIn(tween(190, easing = FastOutSlowInEasing)) else EnterTransition.None,
                    exit = if (keepAboveHero) fadeOut(tween(110)) else ExitTransition.None
                )
        }
    }
}

/**
 * Subtle vertical glide-in for Detail chrome/cards so they rise cleanly beneath the hero postcard.
 */
@Composable
internal fun Modifier.detailContentTransition(
    enter: EnterTransition = fadeIn(tween(220, delayMillis = 50)) +
        slideInVertically(tween(270, easing = FastOutSlowInEasing)) { it / 20 },
    exit: ExitTransition = fadeOut(tween(130))
): Modifier {
    val animated = LocalAnimatedVisibilityScope.current ?: return this
    return with(animated) {
        this@detailContentTransition.animateEnterExit(enter = enter, exit = exit)
    }
}
