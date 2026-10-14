package app.farhop.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.farhop.ui.theme.farhop

/** Avatar colour from a contact's stable hue: readable on ink, never clashes with the accent. */
fun avatarColor(hue: Float, dark: Boolean): Color =
    if (dark) Color.hsl(hue, 0.55f, 0.62f) else Color.hsl(hue, 0.55f, 0.42f)

@Composable
fun Avatar(
    name: String,
    hue: Float,
    size: Dp = 44.dp,
    verified: Boolean = false,
    live: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val m = MaterialTheme.farhop
    val color = avatarColor(hue, m.isDark)
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(color.copy(alpha = 0.95f), color.copy(alpha = 0.6f))))
                .then(if (live) Modifier.border(2.dp, m.signal, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials(name),
                style = if (size >= 56.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = Color(0xFF0B1220),
                fontWeight = FontWeight.Bold,
            )
        }
        if (verified) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.38f)
                    .background(MaterialTheme.colorScheme.background, CircleShape)
                    .padding(1.5.dp)
                    .background(m.verified, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Verified, contentDescription = "Verified", tint = Color.White, modifier = Modifier.size(size * 0.24f))
            }
        }
    }
}

fun initials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> (parts[0].take(1) + parts[1].take(1)).uppercase()
    }
}

/** A raised card with a hairline border; the main container on every screen. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    tone: Color = MaterialTheme.farhop.surface2,
    padding: PaddingValues = PaddingValues(18.dp),
    content: @Composable () -> Unit,
) {
    val m = MaterialTheme.farhop
    Box(
        modifier = modifier
            .clip(shape)
            .background(tone)
            .border(1.dp, m.line, shape)
            .padding(padding),
    ) { content() }
}

/** Small capsule label: `● Direct`, `Queued`, `Relay ×2`. */
@Composable
fun Pill(
    text: String,
    color: Color,
    onColor: Color = Color(0xFF0B1220),
    icon: ImageVector? = null,
    filled: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bg = if (filled) color else color.copy(alpha = 0.14f)
    val fg = if (filled) onColor else color
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

/** A dot that breathes when [active]; used for "mesh running" indicators. */
@Composable
fun LiveDot(active: Boolean, color: Color = MaterialTheme.farhop.signal, size: Dp = 8.dp) {
    val transition = rememberInfiniteTransition(label = "live")
    val pulse by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val faint = MaterialTheme.farhop.textFaint
    Box(
        modifier = Modifier
            .size(size)
            .drawBehind {
                if (active) {
                    drawCircle(color.copy(alpha = 0.25f * pulse), radius = this.size.minDimension * 0.9f)
                }
            }
            .clip(CircleShape)
            .background(if (active) color else faint),
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.farhop.textFaint,
        modifier = modifier.padding(horizontal = 4.dp),
        letterSpacing = androidx.compose.ui.unit.TextUnit(1.2f, androidx.compose.ui.unit.TextUnitType.Sp),
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val m = MaterialTheme.farhop
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(m.surface3, CircleShape)
                .border(1.dp, m.line, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = m.signal, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = m.textMuted, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            action()
        }
    }
}

/** Thin horizontal rule. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.farhop.line))
}

/** Animated concentric ring used behind the talk button and the radar. */
@Composable
fun SignalRings(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.farhop.signal,
    rings: Int = 3,
    active: Boolean = true,
    strokeWidth: Dp = 1.5.dp,
) {
    val transition = rememberInfiniteTransition(label = "rings")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    Box(
        modifier
            .alpha(if (active) 1f else 0.35f)
            .drawBehind {
                val maxR = size.minDimension / 2f
                for (i in 0 until rings) {
                    val t = ((phase + i.toFloat() / rings) % 1f)
                    val r = maxR * (0.3f + 0.7f * t)
                    val a = (1f - t) * 0.6f
                    drawCircle(color.copy(alpha = if (active) a else 0.2f), radius = r, style = Stroke(strokeWidth.toPx()))
                }
            },
    )
}

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

@Composable
fun GapW(w: Dp) = Spacer(Modifier.width(w))
