package org.remotehub.android.ui

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Draws a high-contrast dual-ring TV focus frame ON TOP of the component's drawn content.
 *
 * Dual-ring contrast guarantees visibility on EVERY surface color (solid blue/green/dark primary
 * buttons, light orange banners, white cards, and dark-mode surfaces):
 * - Light mode: deep royal-blue outer ring + crisp pure-white inner halo + subtle blue wash
 * - Dark mode: crisp pure-white outer ring + vivid blue inner ring + subtle white wash
 *
 * The frame is drawn completely inside the component bounds so parent containers never clip it.
 */
internal fun ContentDrawScope.drawTvFocusRing(
    shape: Shape = RoundedCornerShape(12.dp),
    dark: Boolean = RhTheme.dark,
) {
    val minDim = size.minDimension
    if (minDim <= 1f || size.width <= 1f || size.height <= 1f) return

    val compact = minDim < 36.dp.toPx()
    val outerW = (if (compact) 2.5.dp else 3.25.dp).toPx()
    val innerW = (if (compact) 1.75.dp else 2.25.dp).toPx()

    val baseRadius = when (val outline = shape.createOutline(size, layoutDirection, this)) {
        is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
        is Outline.Rectangle -> 0f
        is Outline.Generic -> 12.dp.toPx()
    }.coerceIn(0f, minDim / 2f)

    val outerColor = if (dark) Color(0xFFFFFFFF) else Color(0xFF0044CC)
    val innerColor = if (dark) Color(0xFF0A84FF) else Color(0xFFFFFFFF)
    val washColor = if (dark) Color(0xFFFFFFFF).copy(alpha = 0.12f) else Color(0xFF0A84FF).copy(alpha = 0.14f)

    // 1. Soft wash so light / text-only buttons light up clearly as a full pill.
    drawRoundRect(
        color = washColor,
        topLeft = Offset.Zero,
        size = size,
        cornerRadius = CornerRadius(baseRadius, baseRadius),
    )

    // 2. Inner high-contrast ring (makes solid blue/green/dark buttons pop dramatically).
    val innerInset = outerW + innerW / 2f
    val innerWSize = size.width - innerInset * 2f
    val innerHSize = size.height - innerInset * 2f
    if (innerWSize > 2f && innerHSize > 2f) {
        val innerR = (baseRadius - innerInset).coerceAtLeast(1f)
        drawRoundRect(
            color = innerColor,
            topLeft = Offset(innerInset, innerInset),
            size = Size(innerWSize, innerHSize),
            cornerRadius = CornerRadius(innerR, innerR),
            style = Stroke(width = innerW),
        )
    }

    // 3. Outer bold focus ring flush with component bounds.
    val outerInset = outerW / 2f
    val outerWSize = size.width - outerInset * 2f
    val outerHSize = size.height - outerInset * 2f
    if (outerWSize > 2f && outerHSize > 2f) {
        val outerR = (baseRadius - outerInset).coerceAtLeast(1f)
        drawRoundRect(
            color = outerColor,
            topLeft = Offset(outerInset, outerInset),
            size = Size(outerWSize, outerHSize),
            cornerRadius = CornerRadius(outerR, outerR),
            style = Stroke(width = outerW),
        )
    }
}

/**
 * Adds a high-contrast, top-layer TV D-pad focus highlight frame without altering phone visuals.
 *
 * - When [onClick] is provided: clips to [shape] and attaches [clickable] (which is focusable).
 * - When [onClick] is null (for Button / OutlinedButton / TextButton / Surface): observes
 *   `hasFocus` on the underlying interactive component WITHOUT adding a duplicate `focusable()` node.
 * - Automatically hides while another window (such as a ModalBottomSheet or AlertDialog) holds
 *   window focus, preventing stale double focus frames on the background screen.
 */
fun Modifier.tvFocusHighlight(
    shape: Shape = RoundedCornerShape(14.dp),
    onClick: (() -> Unit)? = null,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val active = focused && windowFocused
    val dark = RhTheme.dark

    val visual = this
        .onFocusChanged { state ->
            focused = if (onClick != null) state.isFocused else state.hasFocus
        }
        .drawWithContent {
            drawContent()
            if (active) {
                drawTvFocusRing(shape = shape, dark = dark)
            }
        }

    if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        visual
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(),
                onClick = onClick,
            )
    } else {
        visual
    }
}

/**
 * Global fallback [IndicationNodeFactory] for `LocalIndication` so any plain `Modifier.clickable`
 * row or card across the app also receives the same high-contrast TV focus frame when focused via
 * D-pad, while preserving normal Material3 touch ripples on phones.
 */
internal data class TvFocusAwareIndication(
    private val dark: Boolean,
) : IndicationNodeFactory {
    private val rippleFactory: IndicationNodeFactory = ripple()

    override fun create(interactionSource: InteractionSource): DelegatableNode {
        return TvFocusIndicationNode(
            interactionSource = interactionSource,
            rippleNode = rippleFactory.create(interactionSource),
            dark = dark,
        )
    }

    private class TvFocusIndicationNode(
        private val interactionSource: InteractionSource,
        rippleNode: DelegatableNode,
        private val dark: Boolean,
    ) : DelegatingNode(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private var focusCount = 0

        init {
            delegate(rippleNode)
        }

        override fun onAttach() {
            coroutineScope.launch {
                interactionSource.interactions.collect { interaction ->
                    val prev = focusCount > 0
                    when (interaction) {
                        is FocusInteraction.Focus -> focusCount++
                        is FocusInteraction.Unfocus -> focusCount = (focusCount - 1).coerceAtLeast(0)
                    }
                    if ((focusCount > 0) != prev) {
                        invalidateDraw()
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (focusCount > 0 && currentValueOf(LocalWindowInfo).isWindowFocused) {
                val radius = (size.minDimension / 2f).coerceAtMost(12.dp.toPx())
                drawTvFocusRing(shape = RoundedCornerShape(radius), dark = dark)
            }
        }
    }
}
