package tw.kuies.block.ui

import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import tw.kuies.block.core.ProtectionState
import tw.kuies.block.ui.theme.kuies

/**
 * Geometry for the slow expanding rings around the active shield.
 *
 * Kept as pure functions so the animation contract can be unit tested without a device: three rings
 * are phase-shifted across one cycle, each one starts at the inner ring and fades out as it reaches
 * the outer edge of the medallion. The shield itself never moves or scales.
 */
object ShieldRingAnimation {
    const val RING_COUNT = 3
    const val CYCLE_MILLIS = 3200
    const val BASE_RADIUS_FRACTION = 0.39f
    const val MAX_RADIUS_FRACTION = 0.49f
    const val MAX_ALPHA = 0.5f

    /** Only the verified active state, with the screen in the foreground and animations enabled. */
    fun shouldAnimate(
        state: ProtectionState,
        isServiceRunning: Boolean,
        isForeground: Boolean,
        animationsEnabled: Boolean
    ): Boolean = state == ProtectionState.ACTIVE &&
        isServiceRunning &&
        isForeground &&
        animationsEnabled

    fun phase(index: Int, progress: Float): Float {
        val shifted = (progress + index.toFloat() / RING_COUNT) % 1f
        return if (shifted < 0f) shifted + 1f else shifted
    }

    fun radiusFraction(index: Int, progress: Float): Float =
        BASE_RADIUS_FRACTION +
            (MAX_RADIUS_FRACTION - BASE_RADIUS_FRACTION) * phase(index, progress)

    fun alpha(index: Int, progress: Float): Float {
        val t = phase(index, progress)
        val fadeIn = (t / 0.12f).coerceIn(0f, 1f)
        return MAX_ALPHA * fadeIn * (1f - t)
    }
}

/** True when the system animator scale is above zero and animations are not turned off. */
internal fun systemAnimationsEnabled(context: Context): Boolean {
    val scale = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
    }.getOrDefault(1f)
    return scale > 0f && ValueAnimator.areAnimatorsEnabled()
}

/**
 * The shield medallion in the hero card: static glow, two base rings and the shield itself.
 *
 * The expanding outer rings exist only while [state] is ACTIVE, the VPN service really runs, the
 * Activity is resumed and system animations are enabled. Leaving that state removes the animation
 * from composition entirely, so nothing ticks in the background or on other screens, and only this
 * small Canvas redraws — the surrounding card does not recompose.
 */
@Composable
internal fun ShieldMedallion(
    state: ProtectionState,
    isServiceRunning: Boolean,
    iconRes: Int,
    accent: Color,
    containerColor: Color,
    lifecycleOwner: LifecycleOwner,
    modifier: Modifier = Modifier
) {
    val ext = MaterialTheme.kuies
    var isForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var animationsEnabled by remember { mutableStateOf(true) }
    val context = LocalContext.current
    DisposableEffect(lifecycleOwner, context) {
        animationsEnabled = systemAnimationsEnabled(context)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME ||
                event == Lifecycle.Event.ON_PAUSE ||
                event == Lifecycle.Event.ON_STOP ||
                event == Lifecycle.Event.ON_START
            ) {
                isForeground =
                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                animationsEnabled = systemAnimationsEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val animate = ShieldRingAnimation.shouldAnimate(
        state = state,
        isServiceRunning = isServiceRunning,
        isForeground = isForeground,
        animationsEnabled = animationsEnabled
    )
    Box(
        modifier = modifier.size(176.dp),
        contentAlignment = Alignment.Center
    ) {
        val progressState: androidx.compose.runtime.State<Float>? = if (animate) {
            val transition = rememberInfiniteTransition(label = "shieldRings")
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = ShieldRingAnimation.CYCLE_MILLIS,
                        easing = LinearEasing
                    ),
                    repeatMode = RepeatMode.Restart
                ),
                label = "shieldRingProgress"
            )
        } else {
            null
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val minSide = size.minDimension
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ext.shieldGlow, Color.Transparent),
                    center = center,
                    radius = minSide * 0.55f
                ),
                radius = minSide * 0.55f,
                center = center
            )
            drawCircle(
                color = ext.shieldRing,
                radius = minSide * 0.47f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )
            drawCircle(
                color = accent.copy(alpha = 0.5f),
                radius = minSide * 0.39f,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )
            if (progressState != null) {
                val progress = progressState.value
                for (index in 0 until ShieldRingAnimation.RING_COUNT) {
                    val alpha = ShieldRingAnimation.alpha(index, progress)
                    if (alpha > 0.001f) {
                        drawCircle(
                            color = accent.copy(alpha = alpha),
                            radius = minSide * ShieldRingAnimation.radiusFraction(index, progress),
                            center = center,
                            style = Stroke(width = 1.5.dp.toPx())
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .size(118.dp)
                .clip(CircleShape)
                .background(containerColor)
                .border(1.5.dp, accent, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (state == ProtectionState.STARTING || state == ProtectionState.RECONNECTING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(104.dp),
                    color = accent,
                    strokeWidth = 2.5.dp
                )
            }
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(70.dp)
            )
        }
    }
}
