package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.audio.AudioFileManager
import com.example.data.MicInputMode
import com.example.ui.BottomTab
import com.example.ui.RecordingStatus
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

private enum class SpreadActionTarget(val label: String) {
    DISCARD("Discard"),
    LOCK("Lock"),
    PAUSE("Pause")
}

// Reference color tokens matching the design screenshots
private val ActiveTabPurpleLight = Color(0xFF4B00FF)
private val ActiveTabPurpleDark = Color(0xFF937BFF)
private val InactiveTabGrayLight = Color(0xFF9E9E9E)
private val InactiveTabGrayDark = Color(0xFF94A3B8)
private val MicActiveRed = Color(0xFFFF0808)
private val SpreadDiscardRust = Color(0xFFB53405)
private val SpreadLockCoral = Color(0xFFFF7A3B)
private val SpreadPauseLime = Color(0xFFDCE13A)

/**
 * Custom C1-continuous notched shape for the bottom tab bar, carving a smooth circular cradle
 * around the centered floating microphone button.
 */
private class NotchedBottomBarShape(
    private val cutoutRadiusPx: Float,
    private val shoulderFilletPx: Float,
    private val cradleCenterYPx: Float
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val path = buildNotchedBarPath(
            width = size.width,
            height = size.height,
            cutoutRadiusPx = cutoutRadiusPx,
            shoulderFilletPx = shoulderFilletPx,
            cradleCenterYPx = cradleCenterYPx,
            closeBottom = true
        )
        return Outline.Generic(path)
    }
}

private fun buildNotchedBarPath(
    width: Float,
    height: Float,
    cutoutRadiusPx: Float,
    shoulderFilletPx: Float,
    cradleCenterYPx: Float,
    closeBottom: Boolean
): Path {
    val path = Path()
    val cx = width / 2f
    val r = cutoutRadiusPx
    val s = shoulderFilletPx
    val cy = cradleCenterYPx

    val verticalDelta = cy - s
    val sumRadii = r + s
    val dx = sqrt((sumRadii * sumRadii - verticalDelta * verticalDelta).coerceAtLeast(1f))

    val leftFilletCx = cx - dx
    val rightFilletCx = cx + dx

    // Convert radians to degrees
    val radToDeg = (180.0 / PI).toFloat()

    // Angle from left fillet center to notch circle center
    val leftFilletEndDeg = atan2(cy - s, dx) * radToDeg
    val leftFilletSweep = leftFilletEndDeg - (-90f)

    // Angle from notch circle center to left and right fillet centers
    val notchStartDeg = atan2(s - cy, -dx) * radToDeg
    val notchEndDeg = atan2(s - cy, dx) * radToDeg
    // Sweep counter-clockwise (decreasing angle through +90 deg bottom of screen coords)
    val notchSweep = notchEndDeg - notchStartDeg

    // Angle from right fillet center to notch circle center
    val rightFilletStartDeg = atan2(cy - s, -dx) * radToDeg
    val rightFilletSweep = 270f - rightFilletStartDeg

    path.moveTo(0f, 0f)
    path.lineTo(leftFilletCx.coerceAtLeast(0f), 0f)

    // Left shoulder fillet transitioning smoothly down into notch
    path.arcTo(
        rect = Rect(leftFilletCx - s, 0f, leftFilletCx + s, 2f * s),
        startAngleDegrees = -90f,
        sweepAngleDegrees = leftFilletSweep,
        forceMoveTo = false
    )

    // Circular cradle notch dipping under the mic button
    path.arcTo(
        rect = Rect(cx - r, cy - r, cx + r, cy + r),
        startAngleDegrees = notchStartDeg,
        sweepAngleDegrees = notchSweep,
        forceMoveTo = false
    )

    // Right shoulder fillet transitioning smoothly back up to top bar edge
    path.arcTo(
        rect = Rect(rightFilletCx - s, 0f, rightFilletCx + s, 2f * s),
        startAngleDegrees = rightFilletStartDeg,
        sweepAngleDegrees = rightFilletSweep,
        forceMoveTo = false
    )

    path.lineTo(width, 0f)

    if (closeBottom) {
        path.lineTo(width, height)
        path.lineTo(0f, height)
        path.close()
    }
    return path
}

/**
 * Bottom Navigation Tab Bar with curved cradle notch, enlarged press state,
 * stationary jitter-free gesture tracking, decibel-reactive red aura, and spread-out drag targets
 * (Discard, Lock recording, Pause).
 */
@Composable
fun RecordingBottomBar(
    selectedTab: BottomTab,
    isSettingsOpen: Boolean,
    activeRemindersCount: Int,
    recordingStatus: RecordingStatus,
    isRecordingLocked: Boolean,
    micInputMode: MicInputMode = MicInputMode.TRADITIONAL,
    onSelectTab: (BottomTab) -> Unit,
    onOpenSettings: () -> Unit,
    onStartRecording: () -> Unit,
    onPauseRecording: () -> Unit,
    onResumeRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onLockRecording: () -> Unit,
    onTargetHover: () -> Unit,
    onPushToTalkStart: () -> Unit = onStartRecording,
    onPushToTalkStop: (Long) -> Unit = { onStopRecording() },
    onPushToTalkCancel: () -> Unit = onCancelRecording,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val density = LocalDensity.current

    val activeColor = if (isDark) ActiveTabPurpleDark else ActiveTabPurpleLight
    val inactiveColor = if (isDark) InactiveTabGrayDark else InactiveTabGrayLight
    val barBgColor = if (isDark) MaterialTheme.colorScheme.surfaceContainer else Color.White
    val barBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.45f else 0.55f)

    // Keep latest state references for stationary pointerInput(Unit) so active hold gestures never cancel on recomposition
    val currentStatus by rememberUpdatedState(recordingStatus)
    val currentLocked by rememberUpdatedState(isRecordingLocked)
    val currentMicMode by rememberUpdatedState(micInputMode)
    val latestOnStart by rememberUpdatedState(onPushToTalkStart)
    val latestOnStop by rememberUpdatedState(onPushToTalkStop)
    val latestOnTraditionalSave by rememberUpdatedState(onStopRecording)
    val latestOnCancel by rememberUpdatedState(onPushToTalkCancel)
    val latestOnLock by rememberUpdatedState(onLockRecording)
    val latestOnPause by rememberUpdatedState(onPauseRecording)
    val latestOnResume by rememberUpdatedState(onResumeRecording)
    val latestOnTargetHover by rememberUpdatedState(onTargetHover)

    var isHolding by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableStateOf(Offset.Zero) }
    var hoveredTarget by remember { mutableStateOf<SpreadActionTarget?>(null) }

    val isRecordingActive = recordingStatus !is RecordingStatus.Idle
    val isPaused = recordingStatus is RecordingStatus.Paused
    val showSpreadButtons = isHolding && !isRecordingLocked && !isPaused
    val showLockedControlStrip = isRecordingActive && (isRecordingLocked || isPaused) && !isHolding

    val durationMs = when (recordingStatus) {
        is RecordingStatus.Recording -> recordingStatus.durationMs
        is RecordingStatus.Paused -> recordingStatus.durationMs
        is RecordingStatus.Idle -> 0L
    }
    val amplitude = when (recordingStatus) {
        is RecordingStatus.Recording -> recordingStatus.amplitude
        else -> 0
    }

    // Geometry constants for notched tab bar & stationary anchor
    val barHeightDp = 64.dp
    val micIdleDiameterDp = 64.dp
    val micAnchorSizeDp = 88.dp
    val micAnchorBottomPaddingDp = 14.dp // Anchor center sits at 14 + 44 = 58dp from bottom -> 6dp below bar top!
    val notchCutoutRadiusPx = with(density) { 40.dp.toPx() }
    val notchFilletPx = with(density) { 12.dp.toPx() }
    val notchCenterYPx = with(density) { 6.dp.toPx() }
    val notchBorderStrokePx = with(density) { 0.9.dp.toPx() }

    val notchedBarShape = remember(notchCutoutRadiusPx, notchFilletPx, notchCenterYPx) {
        NotchedBottomBarShape(
            cutoutRadiusPx = notchCutoutRadiusPx,
            shoulderFilletPx = notchFilletPx,
            cradleCenterYPx = notchCenterYPx
        )
    }

    // Spread target offsets relative to the stationary center mic anchor
    val discardOffsetDp = Pair((-90).dp, (-68).dp)
    val lockOffsetDp = Pair(0.dp, (-116).dp)
    val pauseOffsetDp = Pair(90.dp, (-68).dp)

    val discardOffsetPx = with(density) { Offset(discardOffsetDp.first.toPx(), discardOffsetDp.second.toPx()) }
    val lockOffsetPx = with(density) { Offset(lockOffsetDp.first.toPx(), lockOffsetDp.second.toPx()) }
    val pauseOffsetPx = with(density) { Offset(pauseOffsetDp.first.toPx(), pauseOffsetDp.second.toPx()) }

    val dragDeadZonePx = with(density) { 8.dp.toPx() }
    val maxDragRadiusPx = with(density) { 114.dp.toPx() }
    val enterHitRadiusPx = with(density) { 54.dp.toPx() }
    val exitHitRadiusPx = with(density) { 66.dp.toPx() } // Hysteresis prevents edge flicker
    val sectorAssistMinDistPx = with(density) { 44.dp.toPx() }
    val sectorAssistMaxDistPx = with(density) { 78.dp.toPx() }

    // Smooth spring expansion for the 3 spread buttons
    val spreadProgress by animateFloatAsState(
        targetValue = if (showSpreadButtons) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.68f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "spreadProgress"
    )

    // Critically damped mic drag follow (zero overshoot/oscillation!)
    val animatedMicX by animateFloatAsState(
        targetValue = if (showSpreadButtons) dragOffsetPx.x else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = if (showSpreadButtons) 900f else Spring.StiffnessMediumLow
        ),
        label = "micDragX"
    )
    val animatedMicY by animateFloatAsState(
        targetValue = if (showSpreadButtons) dragOffsetPx.y else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = if (showSpreadButtons) 900f else Spring.StiffnessMediumLow
        ),
        label = "micDragY"
    )

    // Noticeably larger mic button on press! (64dp idle -> ~82dp held)
    val micScale by animateFloatAsState(
        targetValue = when {
            isHolding -> 1.28f
            isRecordingActive -> 1.12f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "micScale"
    )

    val micIsRed = isHolding || isRecordingActive

    // Convert raw amplitude (0..32767) into perceptual logarithmic voice decibels (0f..1f)
    val normalizedDb = remember(amplitude, micIsRed) {
        if (!micIsRed || amplitude <= 0) {
            0f
        } else {
            val dbfs = 20.0 * log10(amplitude.toDouble().coerceAtLeast(1.0) / 32767.0)
            // Map typical speech (-58 dBFS quiet .. -4 dBFS loud) to 0.0..1.0
            ((dbfs - (-58.0)) / 54.0).toFloat().coerceIn(0f, 1f)
        }
    }
    val smoothedDb by animateFloatAsState(
        targetValue = normalizedDb,
        animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
        label = "decibelLevel"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "micPulse")
    val idleBreathing by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathingGlow"
    )
    val auraShimmer by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(280, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "auraShimmer"
    )
    val dotPulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(550),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dotPulse"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Hands-free Locked / Paused control bar (slides cleanly above notched tab bar)
        AnimatedVisibility(
            visible = showLockedControlStrip,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 }
        ) {
            LockedRecordingStrip(
                isPaused = isPaused,
                durationMs = durationMs,
                amplitude = amplitude,
                dotPulseAlpha = dotPulseAlpha,
                onDiscard = onCancelRecording,
                onPause = onPauseRecording,
                onResume = onResumeRecording,
                onStopAndSave = onStopRecording
            )
        }

        // Bottom Tab Bar (with true curved notch) + Stationary Floating Mic + Spread-Out Fan
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.BottomCenter
        ) {
            // 1. Notched Background Tab Strip
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeightDp),
                shape = notchedBarShape,
                color = barBgColor,
                shadowElevation = 12.dp
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Subtle hairline top border curving seamlessly along the notch
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val topEdgePath = buildNotchedBarPath(
                            width = size.width,
                            height = size.height,
                            cutoutRadiusPx = notchCutoutRadiusPx,
                            shoulderFilletPx = notchFilletPx,
                            cradleCenterYPx = notchCenterYPx,
                            closeBottom = false
                        )
                        drawPath(
                            path = topEdgePath,
                            color = barBorderColor,
                            style = Stroke(width = notchBorderStrokePx)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(barHeightDp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Tab 1: Notes
                        BottomBarTabItem(
                            icon = Icons.Outlined.Description,
                            label = "Notes",
                            isSelected = !isSettingsOpen && selectedTab == BottomTab.NOTES,
                            activeColor = activeColor,
                            inactiveColor = inactiveColor,
                            onClick = { onSelectTab(BottomTab.NOTES) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bottom_tab_notes")
                        )

                        // Tab 2: Archives
                        BottomBarTabItem(
                            icon = Icons.Outlined.FolderOpen,
                            label = "Archives",
                            isSelected = !isSettingsOpen && selectedTab == BottomTab.ARCHIVES,
                            activeColor = activeColor,
                            inactiveColor = inactiveColor,
                            onClick = { onSelectTab(BottomTab.ARCHIVES) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bottom_tab_archives")
                        )

                        // Center gap reserved under the notched circular mic cradle
                        Spacer(modifier = Modifier.weight(1.05f))

                        // Tab 3: Reminders (Bell + Notification Dot)
                        BottomBarTabItem(
                            icon = Icons.Outlined.Notifications,
                            label = "Reminders",
                            isSelected = !isSettingsOpen && selectedTab == BottomTab.REMINDERS,
                            activeColor = activeColor,
                            inactiveColor = inactiveColor,
                            showBellDot = true,
                            hasActiveAlert = activeRemindersCount > 0,
                            onClick = { onSelectTab(BottomTab.REMINDERS) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bottom_tab_reminders")
                        )

                        // Tab 4: Settings
                        BottomBarTabItem(
                            icon = Icons.Outlined.Settings,
                            label = "Settings",
                            isSelected = isSettingsOpen,
                            activeColor = activeColor,
                            inactiveColor = inactiveColor,
                            onClick = onOpenSettings,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bottom_tab_settings")
                        )
                    }
                }
            }

            // 2. Stationary Anchor Box centered precisely over the cradle notch.
            //    CRITICAL for stability: pointerInput(Unit) lives ONLY here, NEVER on a moving/scaled child!
            Box(
                modifier = Modifier
                    .padding(bottom = micAnchorBottomPaddingDp)
                    .size(micAnchorSizeDp)
                    .zIndex(2f),
                contentAlignment = Alignment.Center
            ) {
                // Live floating timer pill cleanly above Lock button while holding
                androidx.compose.animation.AnimatedVisibility(
                    visible = showSpreadButtons,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(120)),
                    modifier = Modifier.offset(y = (-176).dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        shadowElevation = 4.dp,
                        modifier = Modifier.border(
                            width = 1.dp,
                            color = MicActiveRed.copy(alpha = 0.25f),
                            shape = RoundedCornerShape(20.dp)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .alpha(dotPulseAlpha)
                                    .background(MicActiveRed)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = AudioFileManager.formatDuration(durationMs),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            hoveredTarget?.let { target ->
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "• ${target.label}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = when (target) {
                                        SpreadActionTarget.DISCARD -> SpreadDiscardRust
                                        SpreadActionTarget.LOCK -> SpreadLockCoral
                                        SpreadActionTarget.PAUSE -> Color(0xFF9EA400)
                                    }
                                )
                            }
                        }
                    }
                }

                // 3. Three Spread-Out Action Buttons fanning out from behind the mic center
                if (spreadProgress > 0.01f) {
                    SpreadActionCircle(
                        icon = Icons.Outlined.Delete,
                        contentDescription = "Discard recording",
                        containerColor = SpreadDiscardRust,
                        targetOffsetDp = discardOffsetDp,
                        progress = spreadProgress,
                        isHovered = hoveredTarget == SpreadActionTarget.DISCARD,
                        label = "Discard",
                        modifier = Modifier.testTag("spread_discard_button")
                    )

                    SpreadActionCircle(
                        icon = Icons.Default.Lock,
                        contentDescription = "Lock recording",
                        containerColor = SpreadLockCoral,
                        targetOffsetDp = lockOffsetDp,
                        progress = spreadProgress,
                        isHovered = hoveredTarget == SpreadActionTarget.LOCK,
                        label = "Lock",
                        modifier = Modifier.testTag("spread_lock_button")
                    )

                    SpreadActionCircle(
                        icon = Icons.Default.Pause,
                        contentDescription = "Pause recording",
                        containerColor = SpreadPauseLime,
                        targetOffsetDp = pauseOffsetDp,
                        progress = spreadProgress,
                        isHovered = hoveredTarget == SpreadActionTarget.PAUSE,
                        label = "Pause",
                        modifier = Modifier.testTag("spread_pause_button")
                    )
                }

                // 4. Visual Decibel-Reactive Glowing Aura + Enlarged Mic Button (follows animatedMicX/Y)
                Box(
                    modifier = Modifier
                        .size(micIdleDiameterDp)
                        .offset {
                            IntOffset(
                                animatedMicX.roundToInt(),
                                animatedMicY.roundToInt()
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    // Decibel- & frequency-reactive luminous red aura (requiredSize escapes 64dp parent bounds)
                    if (micIsRed) {
                        val pressBase = if (isHolding) 0.34f else 0.22f
                        val shimmerBoost = smoothedDb * (0.10f * auraShimmer)
                        val auraEnergy = (pressBase + smoothedDb * 0.66f + shimmerBoost).coerceIn(0f, 1f)
                        val buttonRadiusPx = with(density) { (micIdleDiameterDp / 2f).toPx() * micScale }

                        Canvas(
                            modifier = Modifier.requiredSize(240.dp)
                        ) {
                            val maxSpreadRadius = (buttonRadiusPx + (20f + 56f * auraEnergy) * density.density)
                                .coerceAtMost(size.minDimension / 2f) * idleBreathing

                            // Soft ambient outer bloom — smooth continuous falloff extending well beyond button edge
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color(0xFFFF2424).copy(alpha = (0.72f + 0.24f * smoothedDb).coerceIn(0f, 0.96f)),
                                        0.38f to Color(0xFFFF1414).copy(alpha = (0.56f + 0.30f * smoothedDb).coerceIn(0f, 0.86f)),
                                        0.58f to Color(0xFFFF0808).copy(alpha = (0.34f + 0.30f * smoothedDb).coerceIn(0f, 0.64f)),
                                        0.76f to Color(0xFFFF0808).copy(alpha = (0.14f + 0.18f * smoothedDb).coerceIn(0f, 0.32f)),
                                        0.90f to Color(0xFFFF0808).copy(alpha = (0.04f + 0.06f * smoothedDb).coerceIn(0f, 0.10f)),
                                        1.0f to Color.Transparent
                                    ),
                                    center = center,
                                    radius = maxSpreadRadius
                                ),
                                radius = maxSpreadRadius
                            )

                            // Brighter vocal-core glow hugging the mic button perimeter
                            val innerGlowRadius = (buttonRadiusPx + (12f + 26f * auraEnergy) * density.density)
                                .coerceAtMost(maxSpreadRadius)
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color(0xFFFF4D4D).copy(alpha = (0.55f + 0.35f * smoothedDb).coerceIn(0f, 0.90f)),
                                        0.62f to Color(0xFFFF1A1A).copy(alpha = (0.28f + 0.32f * smoothedDb).coerceIn(0f, 0.60f)),
                                        1.0f to Color.Transparent
                                    ),
                                    center = center,
                                    radius = innerGlowRadius
                                ),
                                radius = innerGlowRadius
                            )
                        }
                    }

                    // The Circular Mic Button itself
                    Surface(
                        modifier = Modifier
                            .size(micIdleDiameterDp)
                            .scale(micScale)
                            .clip(CircleShape)
                            .then(
                                if (!micIsRed) {
                                    Modifier.border(
                                        width = 0.8.dp,
                                        color = if (isDark) MaterialTheme.colorScheme.outlineVariant else Color(0xFFE6E8EC),
                                        shape = CircleShape
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .testTag("record_fab")
                            .testTag("push_to_talk_button"),
                        shape = CircleShape,
                        color = when {
                            micIsRed -> MicActiveRed
                            isDark -> MaterialTheme.colorScheme.surfaceContainerHighest
                            else -> Color.White
                        },
                        shadowElevation = if (micIsRed) 2.dp else 9.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.MicNone,
                                contentDescription = if (micIsRed) "Recording microphone" else "Hold or tap to record",
                                tint = when {
                                    micIsRed -> Color.White
                                    isDark -> MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> InactiveTabGrayLight
                                },
                                modifier = Modifier.size(29.dp)
                            )
                        }
                    }
                }

                // 5. Invisible Stationary Touch Hit Area (exact same coordinate frame -> zero wobble/jumpiness!)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()

                                // If recording is already locked or paused, treat tap as resume or save
                                val wasAlreadyLockedOrPaused =
                                    currentLocked || currentStatus is RecordingStatus.Paused
                                if (wasAlreadyLockedOrPaused) {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null || !change.pressed) {
                                            if (currentStatus is RecordingStatus.Paused) {
                                                latestOnResume()
                                            } else {
                                                latestOnTraditionalSave()
                                            }
                                            break
                                        }
                                        change.consume()
                                    }
                                    return@awaitEachGesture
                                }

                                // Fresh press -> enlarge button, glow red, play WhatsApp start MP3 + haptic, start recording
                                val holdStartMs = System.currentTimeMillis()
                                isHolding = true
                                dragOffsetPx = Offset.Zero
                                hoveredTarget = null
                                latestOnStart()

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        val holdDuration = System.currentTimeMillis() - holdStartMs
                                        when (hoveredTarget) {
                                            SpreadActionTarget.DISCARD -> latestOnCancel()
                                            SpreadActionTarget.LOCK -> latestOnLock()
                                            SpreadActionTarget.PAUSE -> latestOnPause()
                                            null -> {
                                                if (currentMicMode == MicInputMode.TRADITIONAL && holdDuration < 250L) {
                                                    // Quick tap in Traditional mode locks hands-free recording
                                                    latestOnLock()
                                                } else {
                                                    latestOnStop(holdDuration)
                                                }
                                            }
                                        }
                                        isHolding = false
                                        dragOffsetPx = Offset.Zero
                                        hoveredTarget = null
                                        break
                                    } else {
                                        change.consume()
                                        val rawDx = change.position.x - down.position.x
                                        val rawDy = change.position.y - down.position.y
                                        val dist = hypot(rawDx, rawDy)

                                        // Dead zone keeps button rock-steady under minor finger roll/tilt
                                        dragOffsetPx = if (dist <= dragDeadZonePx || dist <= 0.001f) {
                                            Offset.Zero
                                        } else {
                                            val effectiveDist = (dist - dragDeadZonePx).coerceAtMost(maxDragRadiusPx)
                                            val factor = effectiveDist / dist
                                            Offset(rawDx * factor, rawDy * factor)
                                        }

                                        val fingerOffset = Offset(rawDx, rawDy)
                                        val candidates = listOf(
                                            SpreadActionTarget.DISCARD to discardOffsetPx,
                                            SpreadActionTarget.LOCK to lockOffsetPx,
                                            SpreadActionTarget.PAUSE to pauseOffsetPx
                                        )

                                        // Hysteresis: slightly wider radius to maintain current locked target cleanly
                                        val activeTarget = hoveredTarget
                                        val retainedTarget = activeTarget?.let { current ->
                                            val targetPos = candidates.first { it.first == current }.second
                                            val distToCurrent = hypot(fingerOffset.x - targetPos.x, fingerOffset.y - targetPos.y)
                                            if (distToCurrent <= exitHitRadiusPx) current else null
                                        }

                                        val nextTarget = retainedTarget ?: candidates
                                            .map { (target, pos) ->
                                                target to hypot(fingerOffset.x - pos.x, fingerOffset.y - pos.y)
                                            }
                                            .filter { it.second <= enterHitRadiusPx }
                                            .minByOrNull { it.second }
                                            ?.first
                                            ?: if (dist >= sectorAssistMinDistPx && rawDy < -20f) {
                                                candidates
                                                    .map { (target, pos) ->
                                                        target to hypot(fingerOffset.x - pos.x, fingerOffset.y - pos.y)
                                                    }
                                                    .filter { it.second <= sectorAssistMaxDistPx }
                                                    .minByOrNull { it.second }
                                                    ?.first
                                            } else {
                                                null
                                            }

                                        if (nextTarget != hoveredTarget) {
                                            hoveredTarget = nextTarget
                                            if (nextTarget != null) {
                                                latestOnTargetHover()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                )
            }
        }
    }
}

@Composable
private fun SpreadActionCircle(
    icon: ImageVector,
    contentDescription: String,
    containerColor: Color,
    targetOffsetDp: Pair<Dp, Dp>,
    progress: Float,
    isHovered: Boolean,
    label: String,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val xPx = with(density) { (targetOffsetDp.first * progress).toPx() }
    val yPx = with(density) { (targetOffsetDp.second * progress).toPx() }

    val hoverScale by animateFloatAsState(
        targetValue = if (isHovered) 1.24f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "hoverScale"
    )

    val combinedScale = (0.35f + 0.65f * progress) * hoverScale

    Box(
        modifier = modifier
            .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
            .scale(combinedScale)
            .alpha(progress.coerceIn(0f, 1f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .size(56.dp)
                .then(
                    if (isHovered) {
                        Modifier.border(2.5.dp, Color.White, CircleShape)
                    } else {
                        Modifier
                    }
                ),
            shape = CircleShape,
            color = containerColor,
            shadowElevation = if (isHovered) 12.dp else 6.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        if (isHovered) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xCC111827),
                modifier = Modifier.offset(y = (-42).dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun BottomBarTabItem(
    icon: ImageVector,
    label: String,
    isSelected: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    showBellDot: Boolean = false,
    hasActiveAlert: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tint = if (isSelected) activeColor else inactiveColor
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = false, radius = 32.dp),
                onClick = onClick
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(24.dp)
            )
            if (showBellDot) {
                Box(
                    modifier = Modifier
                        .offset(x = 1.dp, y = 1.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isSelected -> activeColor
                                hasActiveAlert -> MicActiveRed
                                else -> tint
                            }
                        )
                )
            }
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            maxLines = 1,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            color = tint
        )
    }
}

@Composable
private fun LockedRecordingStrip(
    isPaused: Boolean,
    durationMs: Long,
    amplitude: Int,
    dotPulseAlpha: Float,
    onDiscard: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStopAndSave: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(CircleShape)
                            .alpha(if (isPaused) 1f else dotPulseAlpha)
                            .background(if (isPaused) MaterialTheme.colorScheme.tertiary else MicActiveRed)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isPaused) "RECORDING PAUSED" else "RECORDING LOCKED",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isPaused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                    )
                }

                Text(
                    text = AudioFileManager.formatDuration(durationMs),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            AudioWaveformView(
                amplitude = amplitude,
                isRecording = !isPaused,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp),
                barColor = if (isPaused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedIconButton(
                    onClick = onDiscard,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("cancel_recording_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Discard Recording",
                        tint = MaterialTheme.colorScheme.error
                    )
                }

                FilledTonalIconButton(
                    onClick = { if (isPaused) onResume() else onPause() },
                    modifier = Modifier
                        .size(50.dp)
                        .testTag(if (isPaused) "resume_recording_button" else "pause_recording_button")
                ) {
                    Icon(
                        imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (isPaused) "Resume Recording" else "Pause Recording",
                        modifier = Modifier.size(26.dp)
                    )
                }

                FilledIconButton(
                    onClick = onStopAndSave,
                    modifier = Modifier
                        .size(50.dp)
                        .testTag("stop_recording_button"),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Stop and Save Recording",
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    }
}
