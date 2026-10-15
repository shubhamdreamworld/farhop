package app.farhop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.farhop.data.SettingsRepository
import app.farhop.ui.theme.farhop

/** Pick or type a short status line that friends see. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusSheet(current: String, onSet: (String) -> Unit, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    var text by remember { mutableStateOf(current) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2, dragHandle = { SheetHandle() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text("Your status", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text("Friends see this next to your name, nearby and through the mesh. Strangers never do.", style = MaterialTheme.typography.bodyMedium, color = m.textMuted)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                for (p in PRESETS) {
                    val selected = text == p
                    Text(
                        p,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) m.onSignal else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .then(if (selected) Modifier.glow(m.signal, radius = 4.dp, alpha = 0.35f) else Modifier)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) m.signal else m.surface3)
                            .border(1.dp, if (selected) m.signal else m.lineBright, RoundedCornerShape(999.dp))
                            .clickable { text = p }
                            .heightIn(min = 44.dp)
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= SettingsRepository.MAX_STATUS_CHARS) text = it },
                singleLine = true,
                placeholder = { Text("Or write your own…") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSet(text.trim()); onDismiss() }),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = m.signal, unfocusedBorderColor = m.line, cursorColor = m.signal),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onSet(""); onDismiss() }) { Text("Clear", color = m.textMuted) }
                Spacer(Modifier.width(8.dp))
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onSet(text.trim()); onDismiss() }) { Text("Save", color = m.signal, fontWeight = FontWeight.SemiBold) }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

private val PRESETS = listOf("🟢 Available", "🔴 Busy", "🌙 Away", "🚶 On the move")

/** Sheet grab handle in the accent colour, so every sheet reads as part of the same HUD. */
@Composable
fun SheetHandle() {
    val m = MaterialTheme.farhop
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        androidx.compose.foundation.layout.Box(
            Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(999.dp)).background(m.signal.copy(alpha = 0.6f)),
        )
    }
}
