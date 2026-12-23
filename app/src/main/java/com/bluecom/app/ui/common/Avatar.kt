package com.bluecom.app.ui.common

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val AvatarPalette = listOf(
    Color(0xFF00A884), Color(0xFF5E47DE), Color(0xFFD9468F), Color(0xFFE08A00),
    Color(0xFF1F8FFF), Color(0xFF7E8C3C), Color(0xFFC1514A), Color(0xFF3F7F93),
)

fun avatarColor(seed: String): Color = AvatarPalette[(seed.hashCode() and Int.MAX_VALUE) % AvatarPalette.size]

private fun initials(name: String): String {
    val parts = name.trim().split(" ").filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2)
        else -> "${parts[0].first()}${parts[1].first()}"
    }.uppercase()
}

/** Round avatar with initials, or [icon] when given. A pulsing halo shows who currently holds the channel. */
@Composable
fun Avatar(
    name: String,
    size: Dp = 48.dp,
    icon: ImageVector? = null,
    speaking: Boolean = false,
    color: Color = avatarColor(name),
    modifier: Modifier = Modifier,
) {
    val halo = if (speaking) {
        val pulse by rememberInfiniteTransition(label = "halo").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "halo",
        )
        pulse
    } else {
        0f
    }
    Box(
        modifier = modifier
            .size(size)
            .drawBehind {
                if (speaking) {
                    drawCircle(
                        color = Color(0xFF25D366).copy(alpha = 0.18f + 0.22f * (1f - halo)),
                        radius = this.size.minDimension / 2f * (1.12f + 0.22f * halo),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).clip(CircleShape).background(color),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.5f))
            } else {
                Text(initials(name), color = Color.White, fontSize = (size.value * 0.38f).sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
