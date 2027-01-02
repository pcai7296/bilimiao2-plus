package cn.a10miaomiao.bilimiao.compose.components.video.quickaction

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import cn.a10miaomiao.bilimiao.compose.common.HapticFeedbackType
import cn.a10miaomiao.bilimiao.compose.common.rememberHapticFeedback
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val RadialMenuSize = 288.dp
private val RadialBackdropRadius = 138.dp
private val RadialOrbitRadius = 84.dp
private val RadialButtonSize = 60.dp
private val RadialHitRadius = 48.dp

private fun VideoQuickAction.angleDegrees(): Float = when (this) {
    VideoQuickAction.DOWNLOAD -> -90f
    VideoQuickAction.FAVORITE -> 150f
    VideoQuickAction.WATCH_LATER -> 30f
}

/**
 * 视频流卡片的长按轮盘菜单宿主。
 *
 * 交互：长按卡片 → 在按压位置弹出轮盘 → 手指不抬起，拖到某个按钮 → 松手即执行。
 * 松手时若没有停在按钮上则取消，不触发动作。
 */
@Composable
fun VideoRadialMenuBox(
    target: VideoQuickTarget?,
    state: VideoQuickActionState?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val haptic = rememberHapticFeedback()
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize
    var centerInWindow by remember { mutableStateOf<Offset?>(null) }
    var selected by remember { mutableStateOf<VideoQuickAction?>(null) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val enabled = target != null && state != null
    val menuSizePx = with(density) { RadialMenuSize.toPx() }
    val orbitPx = with(density) { RadialOrbitRadius.toPx() }
    val hitRadiusPx = with(density) { RadialHitRadius.toPx() }

    Box(
        modifier = modifier
            .onGloballyPositioned { coordinates = it }
            .then(
                if (!enabled) {
                    Modifier
                } else {
                    Modifier.pointerInput(target, state, windowSize, menuSizePx) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { pressOffset ->
                                val windowCenter = coordinates?.localToWindow(pressOffset) ?: pressOffset
                                val clampedCenter = clampMenuCenter(
                                    center = windowCenter,
                                    windowSize = windowSize,
                                    menuSizePx = menuSizePx,
                                )
                                centerInWindow = clampedCenter
                                selected = null
                                haptic.perform(HapticFeedbackType.LONG_PRESS)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val currentCenter = centerInWindow
                                if (currentCenter != null) {
                                    val pointer = coordinates?.localToWindow(change.position)
                                        ?: change.position
                                    val newSelected = hitTest(
                                        pointer = pointer,
                                        center = currentCenter,
                                        orbitPx = orbitPx,
                                        hitRadiusPx = hitRadiusPx,
                                    )
                                    if (newSelected != selected) {
                                        selected = newSelected
                                        if (newSelected != null) {
                                            haptic.perform(HapticFeedbackType.SEGMENT_FREQUENT_TICK)
                                        }
                                    }
                                }
                            },
                            onDragEnd = {
                                val action = selected
                                val currentTarget = target
                                val currentState = state
                                haptic.perform(HapticFeedbackType.GESTURE_END)
                                centerInWindow = null
                                selected = null
                                if (action != null && currentTarget != null && currentState != null) {
                                    currentState.perform(action, currentTarget)
                                }
                            },
                            onDragCancel = {
                                centerInWindow = null
                                selected = null
                            },
                        )
                    }
                }
            )
    ) {
        content()
        val currentCenter = centerInWindow
        if (enabled && currentCenter != null) {
            VideoRadialMenuPopup(
                centerInWindow = currentCenter,
                selected = selected,
                onDismissRequest = {
                    centerInWindow = null
                    selected = null
                },
            )
        }
    }
}

@Composable
private fun VideoRadialMenuPopup(
    centerInWindow: Offset,
    selected: VideoQuickAction?,
    onDismissRequest: () -> Unit,
) {
    val positionProvider = remember(centerInWindow) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val centerX = centerInWindow.x.roundToInt()
                val centerY = centerInWindow.y.roundToInt()
                val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
                val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
                return IntOffset(
                    x = (centerX - popupContentSize.width / 2).coerceIn(0, maxX),
                    y = (centerY - popupContentSize.height / 2).coerceIn(0, maxY),
                )
            }
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        VideoRadialMenuContent(selected = selected)
    }
}

@Composable
private fun VideoRadialMenuContent(
    selected: VideoQuickAction?,
) {
    Box(modifier = Modifier.size(RadialMenuSize)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                color = Color(0xCC141414),
                radius = RadialBackdropRadius.toPx(),
                center = center,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.10f),
                radius = RadialOrbitRadius.toPx(),
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
        // 中心提示：松手前显示当前选中的动作
        Text(
            text = selected?.label ?: "拖到按钮松手",
            modifier = Modifier
                .align(Alignment.Center)
                .width(96.dp),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
        VideoQuickAction.entries.forEach { action ->
            val angleRad = action.angleDegrees() * PI / 180.0
            val x = (cos(angleRad) * RadialOrbitRadius.value).toFloat().dp
            val y = (sin(angleRad) * RadialOrbitRadius.value).toFloat().dp
            RadialMenuButton(
                action = action,
                selected = selected == action,
                labelAbove = action == VideoQuickAction.DOWNLOAD,
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(x = x, y = y),
            )
        }
    }
}

@Composable
private fun RadialMenuButton(
    action: VideoQuickAction,
    selected: Boolean,
    labelAbove: Boolean,
    modifier: Modifier = Modifier,
) {
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.14f else 1f,
        label = "radialMenuButtonScale",
    )
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        Color(0xFF2A2A2A)
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        Color.White
    }
    Box(modifier = modifier.size(RadialButtonSize)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(containerColor)
                .border(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) {
                        Color.White.copy(alpha = 0.9f)
                    } else {
                        Color.White.copy(alpha = 0.18f)
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = action.label,
                tint = contentColor,
                modifier = Modifier.size(26.dp),
            )
        }
        Text(
            text = action.label,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .align(if (labelAbove) Alignment.TopCenter else Alignment.BottomCenter)
                .offset(y = if (labelAbove) (-20).dp else 20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0x99000000))
                .padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

private fun clampMenuCenter(
    center: Offset,
    windowSize: IntSize,
    menuSizePx: Float,
): Offset {
    if (windowSize.width <= 0 || windowSize.height <= 0) return center
    val half = menuSizePx / 2f
    val minX = min(half, windowSize.width / 2f)
    val maxX = max(windowSize.width - half, minX)
    val minY = min(half, windowSize.height / 2f)
    val maxY = max(windowSize.height - half, minY)
    return Offset(
        x = center.x.coerceIn(minX, maxX),
        y = center.y.coerceIn(minY, maxY),
    )
}

/**
 * 根据手指位置命中最近的动作按钮。必须落到按钮周围 [hitRadiusPx] 内才算选中，
 * 松手时未命中任何按钮则取消。
 */
private fun hitTest(
    pointer: Offset,
    center: Offset,
    orbitPx: Float,
    hitRadiusPx: Float,
): VideoQuickAction? {
    var best: VideoQuickAction? = null
    var bestDistance = hitRadiusPx
    VideoQuickAction.entries.forEach { action ->
        val angleRad = action.angleDegrees() * PI / 180.0
        val buttonCenter = center + Offset(
            x = (cos(angleRad) * orbitPx).toFloat(),
            y = (sin(angleRad) * orbitPx).toFloat(),
        )
        val distance = (pointer - buttonCenter).getDistance()
        if (distance <= bestDistance) {
            bestDistance = distance
            best = action
        }
    }
    return best
}
