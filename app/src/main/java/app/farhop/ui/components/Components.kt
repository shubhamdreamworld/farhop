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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Hexagon
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import app.farhop.protocol.BundleMode
import app.farhop.ui.theme.LocalReducedMotion
import app.farhop.ui.theme.farhop

/** Dark ink used for text on top of any bright accent or avatar fill. */
val OnAccentInk = Color(0xFF05080F)

/** Avatar colour from a contact's stable hue: readable on ink, never clashes with the accent. */
fun avatarColor(hue: Float, dark: Boolean): Color =
    if (dark) Color.hsl(hue, 0.55f, 0.64f) else Color.hsl(hue, 0.55f, 0.42f)

// ---------------------------------------------------------------- glow ----

/**
 * A soft radial halo drawn *behind* the element in [color]. Used only for
 * things that are live right now, so glow always means "active".
 */
fun Modifier.glow(color: Color, radius: Dp = 14.dp, alpha: Float = 0.45f): Modifier = drawBehind {
    val r = size.minDimension / 2f + radius.toPx()
    drawCircle(
        brush = Brush.radialGradient(
            0f to color.copy(alpha = alpha),
            0.55f to color.copy(alpha = alpha * 0.35f),
            1f to Color.Transparent,
            center = center,
            radius = r,
        ),
        radius = r,
        center = center,
    )
}

/** Tinted drop shadow for wide elements (buttons, cards) that are live: the rectangular cousin of [glow]. */
fun Modifier.glowShadow(color: Color, shape: Shape, elevation: Dp = 14.dp): Modifier =
    shadow(elevation, shape, ambientColor = color, spotColor = color)

/** Background for whole screens: void black with a faint accent nebula at the top. */
fun Modifier.voidBackground(base: Color, accent: Color, dark: Boolean): Modifier = this
    .background(base)
    .drawBehind {
        if (!dark) return@drawBehind
        drawRect(
            Brush.radialGradient(
                0f to accent.copy(alpha = 0.10f),
                0.6f to accent.copy(alpha = 0.03f),
                1f to Color.Transparent,
                center = Offset(size.width * 0.85f, -size.height * 0.05f),
                radius = size.width * 0.9f,
            ),
        )
        drawRect(
            Brush.radialGradient(
                0f to Color(0xFF1A2A5A).copy(alpha = 0.35f),
                1f to Color.Transparent,
                center = Offset(size.width * 0.1f, size.height * 0.35f),
                radius = size.width * 0.8f,
            ),
        )
    }

// -------------------------------------------------------------- avatars ----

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
                .then(if (live) Modifier.glow(m.signal, radius = size * 0.18f, alpha = 0.5f) else Modifier)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(color.copy(alpha = 0.95f), color.copy(alpha = 0.6f))))
                .then(if (live) Modifier.border(2.dp, m.signal, CircleShape) else Modifier.border(1.dp, m.line, CircleShape)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials(name),
                style = if (size >= 56.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = OnAccentInk,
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

// ---------------------------------------------------------------- cards ----

/**
 * The main container on every screen: a raised panel with a hairline border
 * whose top edge catches a little light. [accent] tints the border when the
 * card is about something live or waiting.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    tone: Color = MaterialTheme.farhop.surface2,
    padding: PaddingValues = PaddingValues(18.dp),
    accent: Color? = null,
    content: @Composable () -> Unit,
) {
    val m = MaterialTheme.farhop
    val edge = accent?.copy(alpha = 0.55f) ?: m.lineBright
    Box(
        modifier = modifier
            .clip(shape)
            .background(tone)
            .border(1.dp, Brush.verticalGradient(0f to edge, 0.25f to m.line, 1f to m.line), shape)
            .padding(padding),
    ) { content() }
}

/** Small capsule label: `● Direct`, `Queued`, `Relay ×2`. */
@Composable
fun Pill(
    text: String,
    color: Color,
    onColor: Color = OnAccentInk,
    icon: ImageVector? = null,
    filled: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bg = if (filled) color else color.copy(alpha = 0.12f)
    val fg = if (filled) onColor else color
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, if (filled) Color.Transparent else color.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

/** A dot that breathes when [active]; used for "mesh running" indicators. Still under reduced motion. */
@Composable
fun LiveDot(active: Boolean, color: Color = MaterialTheme.farhop.signal, size: Dp = 8.dp) {
    val reduced = LocalReducedMotion.current
    val transition = rememberInfiniteTransition(label = "live")
    val pulse by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val p = if (reduced) 0.8f else pulse
    val faint = MaterialTheme.farhop.textFaint
    Box(
        modifier = Modifier
            .size(size)
            .drawBehind {
                if (active) drawCircle(color.copy(alpha = 0.30f * p), radius = this.size.minDimension * 1.1f)
            }
            .clip(CircleShape)
            .background(if (active) color else faint),
    )
}

/** Tiny spaced capitals with a leading tick: the HUD way to name a section. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    val m = MaterialTheme.farhop
    Row(modifier = modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(10.dp).height(1.dp).background(m.signal.copy(alpha = 0.7f)))
        Spacer(Modifier.width(6.dp))
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = m.textMuted,
            letterSpacing = TextUnit(1.6f, TextUnitType.Sp),
        )
    }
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
                .size(76.dp)
                .glow(m.signal, radius = 10.dp, alpha = 0.25f)
                .background(m.surface3, CircleShape)
                .border(1.dp, m.signal.copy(alpha = 0.35f), CircleShape),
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

/** Back arrow plus title for every screen that is not a tab. */
@Composable
fun SubScreenBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) trailing()
    }
}

/** Animated concentric rings used behind the talk button and on the lock screen. Static under reduced motion. */
@Composable
fun SignalRings(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.farhop.signal,
    rings: Int = 3,
    active: Boolean = true,
    strokeWidth: Dp = 1.5.dp,
) {
    val reduced = LocalReducedMotion.current
    val transition = rememberInfiniteTransition(label = "rings")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    val ph = if (reduced || !active) 0.35f else phase
    Box(
        modifier
            .alpha(if (active) 1f else 0.35f)
            .drawBehind {
                val maxR = size.minDimension / 2f
                for (i in 0 until rings) {
                    val t = ((ph + i.toFloat() / rings) % 1f)
                    val r = maxR * (0.3f + 0.7f * t)
                    val a = (1f - t) * 0.6f
                    drawCircle(color.copy(alpha = if (active) a else 0.2f), radius = r, style = Stroke(strokeWidth.toPx()))
                }
            },
    )
}

// ----------------------------------------------------------- protection ----

/**
 * How a message is sealed, as glyphs: lock = sealed for this contact only,
 * ↻ = forward secret (ratchet), ⬡ = post-quantum. Muted on purpose: they
 * inform, they never alarm.
 */
@Composable
fun ProtectionBadge(protection: Int, modifier: Modifier = Modifier, tint: Color = MaterialTheme.farhop.textFaint, size: Dp = 11.dp) {
    val ratchet = protection and BundleMode.RATCHET != 0
    val pq = protection and BundleMode.PQ != 0
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Lock, contentDescription = "Sealed for this contact", tint = tint, modifier = Modifier.size(size))
        if (ratchet) Icon(Icons.Rounded.Autorenew, contentDescription = "Forward secret", tint = tint, modifier = Modifier.size(size))
        if (pq) Icon(Icons.Rounded.Hexagon, contentDescription = "Post-quantum", tint = tint, modifier = Modifier.size(size))
    }
}

fun protectionWords(protection: Int): String {
    val pq = protection and BundleMode.PQ != 0
    val fs = protection and BundleMode.RATCHET != 0
    return when {
        pq && fs -> "post-quantum + forward secret"
        pq -> "post-quantum sealed"
        fs -> "forward secret"
        else -> "sealed for this contact only"
    }
}

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

@Composable
fun GapW(w: Dp) = Spacer(Modifier.width(w))
