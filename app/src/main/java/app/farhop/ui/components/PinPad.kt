package app.farhop.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.farhop.security.Vault
import app.farhop.ui.theme.farhop
import kotlin.math.roundToInt

/**
 * Six dots and a numeric keypad. [shakeKey] changes to play the "wrong" shake.
 * Digits are never echoed; the dots fill as the person types.
 */
@Composable
fun PinPad(
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean = true,
    shakeKey: Int = 0,
    length: Int = Vault.PASSCODE_LENGTH,
) {
    val m = MaterialTheme.farhop
    val haptics = LocalHapticFeedback.current
    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakeKey) {
        if (shakeKey > 0) {
            for (x in listOf(-18f, 18f, -12f, 12f, -6f, 6f, 0f)) shake.animateTo(x, androidx.compose.animation.core.tween(40))
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.offset { IntOffset(shake.value.roundToInt(), 0) },
        ) {
            repeat(length) { i ->
                val filled = i < value.length
                Box(
                    Modifier
                        .size(16.dp)
                        .then(if (filled) Modifier.glow(m.signal, radius = 5.dp, alpha = 0.5f) else Modifier)
                        .clip(CircleShape)
                        .background(if (filled) m.signal else m.surface4)
                        .border(1.dp, if (filled) m.signal else m.lineBright, CircleShape),
                )
            }
        }
        Spacer(Modifier.height(36.dp))
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "⌫"))
        for (r in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                for (k in r) {
                    if (k.isEmpty()) { Spacer(Modifier.size(74.dp)); continue }
                    Box(
                        Modifier
                            .size(74.dp)
                            .clip(CircleShape)
                            .background(if (k == "⌫") androidx.compose.ui.graphics.Color.Transparent else m.surface3)
                            .border(1.dp, if (k == "⌫") androidx.compose.ui.graphics.Color.Transparent else m.lineBright, CircleShape)
                            .clickable(enabled = enabled) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (k == "⌫") onChange(value.dropLast(1))
                                else if (value.length < length) onChange(value + k)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (k == "⌫") Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = "Delete", tint = m.textMuted)
                        else Text(k, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else m.textFaint)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}
