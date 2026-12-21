package com.gamemodstudio.feature.runner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gamemodstudio.core.ui.theme.StudioPalette
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Multi-touch, zero-lag Virtual Gamepad supporting:
 * - 4 layouts: Analog Stick / Continuous Slide D-Pad / Compact RPG / Hidden
 * - Custom draggable positioning for both Left Movement Pad and Right Action Cluster
 * - Auto-Dash (SHIFT lock), Haptic feedback, Opacity & Scale customization
 */
@Composable
fun VirtualGamepadOverlay(
    config: GamepadConfig,
    autoDashLocked: Boolean,
    isEditingPositions: Boolean = false,
    onUpdateConfig: (GamepadConfig) -> Unit = {},
    onFinishEditingPositions: () -> Unit = {},
    onToggleAutoDash: () -> Unit,
    onKeyChange: (GamepadKey, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val clean = config.sanitized()
    if (clean.layout == GamepadLayoutMode.HIDDEN && !isEditingPositions) return

    val haptics = LocalHapticFeedback.current
    val tracker = remember { GamepadKeyTracker() }
    val latestOnKey by rememberUpdatedState(onKeyChange)
    val latestConfig by rememberUpdatedState(clean)
    val latestOnUpdate by rememberUpdatedState(onUpdateConfig)

    fun emitDiff(diff: GamepadKeyDiff, triggerHaptic: Boolean = true) {
        if (isEditingPositions) return
        diff.released.forEach { latestOnKey(it, false) }
        diff.pressed.forEach { latestOnKey(it, true) }
        if (triggerHaptic && latestConfig.hapticEnabled && diff.pressed.isNotEmpty()) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Release any held keys cleanly if layout switches, edit mode opens, or overlay leaves composition
    DisposableEffect(clean.layout, isEditingPositions) {
        onDispose {
            val released = tracker.releaseAll()
            released.released.forEach { latestOnKey(it, false) }
        }
    }

    val scale = clean.scale
    val alpha = if (isEditingPositions) clean.opacity.coerceAtLeast(0.85f) else clean.opacity
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isEditingPositions) Modifier.background(Color.Black.copy(alpha = 0.38f))
                else Modifier
            )
            .navigationBarsPadding()
    ) {
        val screenWPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val screenHPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        val leftPadDp = (if (clean.layout == GamepadLayoutMode.SLIDE_DPAD) 144f else 138f) * scale
        val leftPadPx = with(density) { leftPadDp.dp.toPx() }
        val rightClusterWPx = with(density) { (148f * scale).dp.toPx() }
        val rightClusterHPx = with(density) { (126f * scale).dp.toPx() }

        val leftX = (clean.leftXFrac * screenWPx).coerceIn(0f, (screenWPx - leftPadPx).coerceAtLeast(0f))
        val leftY = (clean.leftYFrac * screenHPx - leftPadPx).coerceIn(0f, (screenHPx - leftPadPx).coerceAtLeast(0f))

        val rightX = (clean.rightXFrac * screenWPx - rightClusterWPx).coerceIn(0f, (screenWPx - rightClusterWPx).coerceAtLeast(0f))
        val rightY = (clean.rightYFrac * screenHPx - rightClusterHPx).coerceIn(0f, (screenHPx - rightClusterHPx).coerceAtLeast(0f))

        // Left movement pad (Analog or Slide D-Pad)
        if (clean.layout == GamepadLayoutMode.ANALOG_STICK || clean.layout == GamepadLayoutMode.SLIDE_DPAD) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(leftX.roundToInt(), leftY.roundToInt()) }
                    .then(
                        if (isEditingPositions) {
                            Modifier
                                .pointerInput(screenWPx, screenHPx) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        latestOnUpdate(
                                            latestConfig.withDraggedLeft(dragAmount.x, dragAmount.y, screenWPx, screenHPx)
                                        )
                                    }
                                }
                        } else Modifier
                    )
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (isEditingPositions) StudioPalette.AccentCyan.copy(alpha = 0.14f) else Color.Transparent,
                    border = if (isEditingPositions) BorderStroke(1.8.dp, StudioPalette.AccentCyan) else null
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (isEditingPositions) {
                            Text(
                                text = "Kéo cụm trái",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioPalette.AccentCyan,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        if (clean.layout == GamepadLayoutMode.ANALOG_STICK) {
                            AnalogStickPad(
                                sizeDp = leftPadDp.dp,
                                alpha = alpha,
                                allowDiagonals = clean.eightWayEnabled,
                                interactive = !isEditingPositions,
                                onDirectionsChange = { dirs -> emitDiff(tracker.updateDirectionalKeys(dirs)) }
                            )
                        } else {
                            ContinuousSlideDPad(
                                sizeDp = leftPadDp.dp,
                                alpha = alpha,
                                allowDiagonals = clean.eightWayEnabled,
                                interactive = !isEditingPositions,
                                onDirectionsChange = { dirs -> emitDiff(tracker.updateDirectionalKeys(dirs)) }
                            )
                        }
                    }
                }
            }
        }

        // Right action cluster (Analog / Slide D-Pad / Compact RPG)
        if (clean.layout != GamepadLayoutMode.HIDDEN) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(rightX.roundToInt(), rightY.roundToInt()) }
                    .then(
                        if (isEditingPositions) {
                            Modifier
                                .pointerInput(screenWPx, screenHPx) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        latestOnUpdate(
                                            latestConfig.withDraggedRight(dragAmount.x, dragAmount.y, screenWPx, screenHPx)
                                        )
                                    }
                                }
                        } else Modifier
                    )
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (isEditingPositions) StudioPalette.StatusSuccess.copy(alpha = 0.14f) else Color.Transparent,
                    border = if (isEditingPositions) BorderStroke(1.8.dp, StudioPalette.StatusSuccess) else null
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.padding(if (isEditingPositions) 4.dp else 0.dp)
                    ) {
                        if (isEditingPositions) {
                            Text(
                                text = "Kéo cụm nút phải",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioPalette.StatusSuccess,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(bottom = 2.dp)
                            )
                        }
                        ActionButtonsCluster(
                            scale = scale,
                            alpha = alpha,
                            autoDashLocked = autoDashLocked,
                            compact = clean.layout == GamepadLayoutMode.COMPACT_RPG,
                            interactive = !isEditingPositions,
                            onToggleAutoDash = {
                                if (!isEditingPositions) {
                                    if (clean.hapticEnabled) {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    onToggleAutoDash()
                                }
                            },
                            onActionChange = { key, down ->
                                emitDiff(tracker.setActionKey(key, down))
                            }
                        )
                    }
                }
            }
        }

        // Floating top toolbar when dragging pad positions
        if (isEditingPositions) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(16.dp),
                color = StudioPalette.SurfaceElevated.copy(alpha = 0.94f),
                border = BorderStroke(1.2.dp, StudioPalette.AccentCyan)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Kéo từng cụm nút đến vị trí thích hợp",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    OutlinedButton(
                        onClick = { latestOnUpdate(latestConfig.resetPositions()) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Đặt lại", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = onFinishEditingPositions,
                        colors = ButtonDefaults.buttonColors(containerColor = StudioPalette.StatusSuccess),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("Xong", style = MaterialTheme.typography.labelSmall, color = StudioPalette.CanvasDeep, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalogStickPad(
    sizeDp: Dp,
    alpha: Float,
    allowDiagonals: Boolean,
    interactive: Boolean,
    onDirectionsChange: (Set<GamepadKey>) -> Unit,
    modifier: Modifier = Modifier
) {
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    var activeDirs by remember { mutableStateOf<Set<GamepadKey>>(emptySet()) }
    val latestAllowDiag by rememberUpdatedState(allowDiagonals)
    val latestCallback by rememberUpdatedState(onDirectionsChange)

    Box(
        modifier = modifier
            .size(sizeDp)
            .then(
                if (interactive) {
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pointerId = down.id
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val maxRadius = (minOf(size.width, size.height) / 2f) * 0.72f

                            fun applyPosition(pos: Offset) {
                                val rawDx = pos.x - center.x
                                val rawDy = pos.y - center.y
                                val dist = hypot(rawDx.toDouble(), rawDy.toDouble()).toFloat()
                                val clamped = if (dist > maxRadius && dist > 0f) {
                                    val ratio = maxRadius / dist
                                    Offset(rawDx * ratio, rawDy * ratio)
                                } else {
                                    Offset(rawDx, rawDy)
                                }
                                knobOffset = clamped
                                val dirs = VirtualGamepadEngine.resolveStickDirections(
                                    dx = clamped.x,
                                    dy = clamped.y,
                                    radius = maxRadius,
                                    deadzoneRatio = 0.22f,
                                    allowDiagonals = latestAllowDiag
                                )
                                if (dirs != activeDirs) {
                                    activeDirs = dirs
                                    latestCallback(dirs)
                                }
                            }

                            down.consume()
                            applyPosition(down.position)

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                applyPosition(change.position)
                            }

                            knobOffset = Offset.Zero
                            if (activeDirs.isNotEmpty()) {
                                activeDirs = emptySet()
                                latestCallback(emptySet())
                            }
                        }
                    }
                } else Modifier
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val outerR = minOf(size.width, size.height) / 2f - 4.dp.toPx()
            val knobR = outerR * 0.40f
            val baseColor = StudioPalette.SurfaceElevated.copy(alpha = alpha * 0.62f)
            val borderColor = StudioPalette.AccentCyan.copy(alpha = alpha * 0.72f)

            drawCircle(color = baseColor, radius = outerR, center = center)
            drawCircle(color = borderColor, radius = outerR, center = center, style = Stroke(width = 2.dp.toPx()))
            drawCircle(
                color = Color.White.copy(alpha = alpha * 0.14f),
                radius = outerR * 0.22f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )

            fun drawTick(key: GamepadKey, offset: Offset) {
                val active = key in activeDirs
                drawCircle(
                    color = if (active) StudioPalette.AccentCyan.copy(alpha = 0.95f) else Color.White.copy(alpha = alpha * 0.35f),
                    radius = if (active) 4.5.dp.toPx() else 2.5.dp.toPx(),
                    center = center + offset
                )
            }
            val tickDist = outerR * 0.78f
            drawTick(GamepadKey.UP, Offset(0f, -tickDist))
            drawTick(GamepadKey.DOWN, Offset(0f, tickDist))
            drawTick(GamepadKey.LEFT, Offset(-tickDist, 0f))
            drawTick(GamepadKey.RIGHT, Offset(tickDist, 0f))

            val knobCenter = center + knobOffset
            val isMoving = activeDirs.isNotEmpty()
            drawCircle(
                color = (if (isMoving) StudioPalette.AccentCyan else Color(0xFF94A3B8)).copy(alpha = alpha * 0.85f),
                radius = knobR,
                center = knobCenter
            )
            drawCircle(
                color = Color.White.copy(alpha = alpha * 0.9f),
                radius = knobR,
                center = knobCenter,
                style = Stroke(width = 1.8.dp.toPx())
            )
            drawCircle(
                color = StudioPalette.CanvasDeep.copy(alpha = alpha * 0.55f),
                radius = knobR * 0.38f,
                center = knobCenter
            )
        }
    }
}

@Composable
private fun ContinuousSlideDPad(
    sizeDp: Dp,
    alpha: Float,
    allowDiagonals: Boolean,
    interactive: Boolean,
    onDirectionsChange: (Set<GamepadKey>) -> Unit,
    modifier: Modifier = Modifier
) {
    var activeDirs by remember { mutableStateOf<Set<GamepadKey>>(emptySet()) }
    val latestAllowDiag by rememberUpdatedState(allowDiagonals)
    val latestCallback by rememberUpdatedState(onDirectionsChange)

    Box(
        modifier = modifier
            .size(sizeDp)
            .then(
                if (interactive) {
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pointerId = down.id
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val radius = minOf(size.width, size.height) / 2f

                            fun applyPos(pos: Offset) {
                                val dirs = VirtualGamepadEngine.resolveStickDirections(
                                    dx = pos.x - center.x,
                                    dy = pos.y - center.y,
                                    radius = radius,
                                    deadzoneRatio = 0.16f,
                                    allowDiagonals = latestAllowDiag
                                )
                                if (dirs != activeDirs) {
                                    activeDirs = dirs
                                    latestCallback(dirs)
                                }
                            }

                            down.consume()
                            applyPos(down.position)

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                applyPos(change.position)
                            }

                            if (activeDirs.isNotEmpty()) {
                                activeDirs = emptySet()
                                latestCallback(emptySet())
                            }
                        }
                    }
                } else Modifier
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val arm = w * 0.34f
            val pad = (w - arm) / 2f
            val corner = CornerRadius(10.dp.toPx(), 10.dp.toPx())

            val baseFill = StudioPalette.SurfaceElevated.copy(alpha = alpha * 0.68f)
            val borderStroke = StudioPalette.AccentCyan.copy(alpha = alpha * 0.65f)
            val activeFill = StudioPalette.AccentCyan.copy(alpha = (alpha + 0.15f).coerceAtMost(0.95f))

            drawRoundRect(color = baseFill, topLeft = Offset(pad, 2.dp.toPx()), size = Size(arm, h - 4.dp.toPx()), cornerRadius = corner)
            drawRoundRect(color = baseFill, topLeft = Offset(2.dp.toPx(), pad), size = Size(w - 4.dp.toPx(), arm), cornerRadius = corner)

            if (GamepadKey.UP in activeDirs) {
                drawRoundRect(color = activeFill, topLeft = Offset(pad, 2.dp.toPx()), size = Size(arm, pad), cornerRadius = corner)
            }
            if (GamepadKey.DOWN in activeDirs) {
                drawRoundRect(color = activeFill, topLeft = Offset(pad, pad + arm), size = Size(arm, pad - 2.dp.toPx()), cornerRadius = corner)
            }
            if (GamepadKey.LEFT in activeDirs) {
                drawRoundRect(color = activeFill, topLeft = Offset(2.dp.toPx(), pad), size = Size(pad, arm), cornerRadius = corner)
            }
            if (GamepadKey.RIGHT in activeDirs) {
                drawRoundRect(color = activeFill, topLeft = Offset(pad + arm, pad), size = Size(pad - 2.dp.toPx(), arm), cornerRadius = corner)
            }

            drawRoundRect(color = borderStroke, topLeft = Offset(pad, 2.dp.toPx()), size = Size(arm, h - 4.dp.toPx()), cornerRadius = corner, style = Stroke(width = 1.5.dp.toPx()))
            drawRoundRect(color = borderStroke, topLeft = Offset(2.dp.toPx(), pad), size = Size(w - 4.dp.toPx(), arm), cornerRadius = corner, style = Stroke(width = 1.5.dp.toPx()))

            drawCircle(color = StudioPalette.CanvasDeep.copy(alpha = alpha * 0.72f), radius = arm * 0.28f, center = Offset(w / 2f, h / 2f))

            fun drawArrow(cx: Float, cy: Float, dx1: Float, dy1: Float, dx2: Float, dy2: Float, dx3: Float, dy3: Float, active: Boolean) {
                val p = Path().apply {
                    moveTo(cx + dx1, cy + dy1)
                    lineTo(cx + dx2, cy + dy2)
                    lineTo(cx + dx3, cy + dy3)
                    close()
                }
                drawPath(p, color = if (active) StudioPalette.CanvasDeep else Color.White.copy(alpha = alpha * 0.9f))
            }
            val a = 6.dp.toPx()
            drawArrow(w / 2f, pad * 0.5f, 0f, -a, -a, a * 0.7f, a, a * 0.7f, GamepadKey.UP in activeDirs)
            drawArrow(w / 2f, h - pad * 0.5f, 0f, a, -a, -a * 0.7f, a, -a * 0.7f, GamepadKey.DOWN in activeDirs)
            drawArrow(pad * 0.5f, h / 2f, -a, 0f, a * 0.7f, -a, a * 0.7f, a, GamepadKey.LEFT in activeDirs)
            drawArrow(w - pad * 0.5f, h / 2f, a, 0f, -a * 0.7f, -a, -a * 0.7f, a, GamepadKey.RIGHT in activeDirs)
        }
    }
}

@Composable
private fun ActionButtonsCluster(
    scale: Float,
    alpha: Float,
    autoDashLocked: Boolean,
    compact: Boolean,
    interactive: Boolean,
    onToggleAutoDash: () -> Unit,
    onActionChange: (GamepadKey, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                onClick = onToggleAutoDash,
                enabled = interactive,
                shape = RoundedCornerShape(16.dp),
                color = if (autoDashLocked) {
                    StudioPalette.StatusWarning.copy(alpha = (alpha + 0.12f).coerceAtMost(0.95f))
                } else {
                    StudioPalette.SurfaceElevated.copy(alpha = alpha * 0.72f)
                },
                border = BorderStroke(
                    1.2.dp,
                    if (autoDashLocked) StudioPalette.StatusWarning else StudioPalette.BorderStrong.copy(alpha = alpha)
                )
            ) {
                Text(
                    text = if (autoDashLocked) "CHẠY: BẬT" else "CHẠY",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (autoDashLocked) StudioPalette.CanvasDeep else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
            if (!compact) {
                MultiTouchRoundButton(
                    label = "SHIFT",
                    diameterDp = (46f * scale).dp,
                    alpha = alpha,
                    accent = StudioPalette.AccentViolet,
                    interactive = interactive,
                    onStateChange = { down -> onActionChange(GamepadKey.SHIFT, down) }
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            MultiTouchRoundButton(
                label = "ESC",
                diameterDp = (54f * scale).dp,
                alpha = alpha,
                accent = StudioPalette.AccentCyan,
                interactive = interactive,
                onStateChange = { down -> onActionChange(GamepadKey.CANCEL, down) }
            )
            MultiTouchRoundButton(
                label = "OK",
                diameterDp = (64f * scale).dp,
                alpha = alpha,
                accent = StudioPalette.StatusSuccess,
                interactive = interactive,
                onStateChange = { down -> onActionChange(GamepadKey.OK, down) }
            )
        }
    }
}

@Composable
private fun MultiTouchRoundButton(
    label: String,
    diameterDp: Dp,
    alpha: Float,
    accent: Color,
    interactive: Boolean,
    onStateChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val latestCallback by rememberUpdatedState(onStateChange)

    Surface(
        modifier = Modifier
            .size(diameterDp)
            .then(
                if (interactive) {
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val pointerId = down.id
                            down.consume()
                            if (!pressed) {
                                pressed = true
                                latestCallback(true)
                            }
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                            }
                            if (pressed) {
                                pressed = false
                                latestCallback(false)
                            }
                        }
                    }
                } else Modifier
            ),
        shape = CircleShape,
        color = if (pressed) {
            accent.copy(alpha = (alpha + 0.18f).coerceAtMost(0.95f))
        } else {
            StudioPalette.SurfaceElevated.copy(alpha = alpha * 0.68f)
        },
        border = BorderStroke(
            width = if (pressed) 2.2.dp else 1.5.dp,
            color = accent.copy(alpha = if (pressed) 0.98f else alpha * 0.85f)
        )
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = if (label.length <= 2) 15.sp else 11.sp,
                color = if (pressed) StudioPalette.CanvasDeep else Color.White,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
        }
    }
}
