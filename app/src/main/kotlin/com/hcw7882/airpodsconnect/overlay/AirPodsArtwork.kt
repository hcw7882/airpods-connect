package com.hcw7882.airpodsconnect.overlay

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Clean-room Jetpack Compose vector illustrations for AirPods Pro 2 earbuds,
 * MagSafe Charging Case, and animated circular battery rings (zero third-party assets).
 */
@Composable
fun AnimatedBatteryRing(
    percent: Int?,
    charging: Boolean,
    size: Dp = 66.dp,
    strokeWidth: Dp = 4.dp,
    content: @Composable () -> Unit,
) {
    val targetSweep = ((percent ?: 0).coerceIn(0, 100) / 100f) * 360f
    val animatedSweep by animateFloatAsState(
        targetValue = targetSweep,
        animationSpec = tween(durationMillis = 550),
        label = "batteryRingSweep",
    )

    val ringColor = when {
        percent == null -> Color(0xFF475062)
        percent <= 15 -> Color(0xFFFF6B6B)
        charging -> Color(0xFF5CE68A)
        else -> Color(0xFF8AB4F8)
    }

    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            val topLeft = Offset(inset, inset)

            // Track
            drawArc(
                color = Color.White.copy(alpha = 0.10f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            // Active level arc
            if (percent != null && animatedSweep > 0f) {
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = animatedSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }
        content()
    }
}

@Composable
fun AirPodsEarbudGlyph(
    isLeft: Boolean,
    dimmed: Boolean = false,
    modifier: Modifier = Modifier.size(34.dp),
) {
    val alpha = if (dimmed) 0.42f else 1.0f
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bodyBrush = Brush.linearGradient(
            colors = listOf(Color(0xFFF6F8FC).copy(alpha = alpha), Color(0xFFC9D1DE).copy(alpha = alpha)),
            start = Offset(0f, 0f),
            end = Offset(w, h),
        )
        val meshColor = Color(0xFF2B303A).copy(alpha = alpha)
        val tipColor = Color(0xFFE7ECF4).copy(alpha = alpha)

        withTransform({
            if (!isLeft) {
                scale(scaleX = -1f, scaleY = 1f, pivot = Offset(w / 2f, h / 2f))
            }
        }) {
            // Silicone ear tip angled right (facing ear canal)
            drawOval(
                color = tipColor,
                topLeft = Offset(w * 0.56f, h * 0.16f),
                size = Size(w * 0.30f, h * 0.32f),
            )
            // Acoustic head capsule
            drawRoundRect(
                brush = bodyBrush,
                topLeft = Offset(w * 0.24f, h * 0.14f),
                size = Size(w * 0.46f, h * 0.38f),
                cornerRadius = CornerRadius(w * 0.22f, w * 0.22f),
            )
            // Vent / sensor grill
            drawRoundRect(
                color = meshColor,
                topLeft = Offset(w * 0.34f, h * 0.24f),
                size = Size(w * 0.14f, h * 0.08f),
                cornerRadius = CornerRadius(4f, 4f),
            )
            // Short tapered stem
            drawRoundRect(
                brush = bodyBrush,
                topLeft = Offset(w * 0.30f, h * 0.44f),
                size = Size(w * 0.18f, h * 0.42f),
                cornerRadius = CornerRadius(w * 0.09f, w * 0.09f),
            )
            // Metallic bottom charging contact tip
            drawRoundRect(
                color = Color(0xFF9AA4B4).copy(alpha = alpha),
                topLeft = Offset(w * 0.31f, h * 0.80f),
                size = Size(w * 0.16f, h * 0.06f),
                cornerRadius = CornerRadius(4f, 4f),
            )
        }
    }
}

@Composable
fun AirPodsCaseGlyph(
    lidOpen: Boolean,
    charging: Boolean,
    lowBattery: Boolean,
    modifier: Modifier = Modifier.size(38.dp),
) {
    val lidLift by animateFloatAsState(
        targetValue = if (lidOpen) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "caseLidLift",
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val caseBrush = Brush.verticalGradient(
            colors = listOf(Color(0xFFF6F8FC), Color(0xFFCFD6E2)),
        )
        val hingeColor = Color(0xFF959FAE)
        val ledColor = when {
            charging -> Color(0xFF4ADE80)
            lowBattery -> Color(0xFFFF8A4C)
            else -> Color(0xFF60A5FA)
        }

        // Case lower body
        val bodyTop = h * 0.36f
        val bodyHeight = h * 0.52f
        drawRoundRect(
            brush = caseBrush,
            topLeft = Offset(w * 0.12f, bodyTop),
            size = Size(w * 0.76f, bodyHeight),
            cornerRadius = CornerRadius(w * 0.22f, w * 0.22f),
        )

        // Subtle dark interior cavity visible as lid lifts
        if (lidLift > 0.05f) {
            drawRoundRect(
                color = Color(0xFF272C36).copy(alpha = lidLift * 0.9f),
                topLeft = Offset(w * 0.20f, bodyTop - h * 0.04f * lidLift),
                size = Size(w * 0.60f, h * 0.14f),
                cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
            )
        }

        // Animated lid cap
        val lidOffsetY = -h * 0.12f * lidLift
        drawRoundRect(
            brush = caseBrush,
            topLeft = Offset(w * 0.12f, h * 0.16f + lidOffsetY),
            size = Size(w * 0.76f, h * 0.22f),
            cornerRadius = CornerRadius(w * 0.20f, w * 0.20f),
        )

        // Seam / hinge groove
        drawLine(
            color = hingeColor.copy(alpha = 0.75f),
            start = Offset(w * 0.16f, bodyTop),
            end = Offset(w * 0.84f, bodyTop),
            strokeWidth = 1.6f,
        )

        // Front status LED dot
        drawCircle(
            color = ledColor,
            radius = w * 0.055f,
            center = Offset(w * 0.50f, bodyTop + bodyHeight * 0.42f),
        )
    }
}
