package app.farhop.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.farhop.AppContainer
import app.farhop.data.MessagesRepository
import app.farhop.identity.LocalIdentity
import app.farhop.ui.contact.MyCodeSheet
import app.farhop.ui.qr.Qr
import app.farhop.ui.theme.farhop
import app.farhop.util.ShareApp
import kotlinx.coroutines.launch

/**
 * The one place a person adds someone: show my code, scan theirs, or hand them
 * the app itself. Written for people who have never used a "mesh" — every
 * option says what will happen in plain words.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddFriendSheet(container: AppContainer, me: LocalIdentity?, onCreateGroup: (() -> Unit)? = null, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCode by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2, dragHandle = { SheetHandle() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text("Add a friend", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Stand next to each other once. One of you shows a code, the other scans it — that's it. After that your phones recognise each other anywhere, even with no network.",
                style = MaterialTheme.typography.bodyMedium,
                color = m.textMuted,
            )
            Spacer(Modifier.height(18.dp))
            BigAction(Icons.Rounded.QrCodeScanner, "Scan their code", "Point the camera at the code on your friend's screen.") {
                scope.launch {
                    val raw = when (val s = Qr.scan(context)) {
                        is Qr.ScanResult.Scanned -> s.text
                        Qr.ScanResult.Cancelled -> return@launch
                        Qr.ScanResult.CameraDenied -> { Toast.makeText(context, "Farhop needs the camera to read a code. Allow Camera for Farhop in the phone's Settings, or turn on \"Let new people find me\" on both phones and add each other from the People tab.", Toast.LENGTH_LONG).show(); return@launch }
                        is Qr.ScanResult.Unavailable -> { Toast.makeText(context, "Scanning isn't available on this phone. Turn on \"Let new people find me\" on both phones and add each other from the People tab instead.", Toast.LENGTH_LONG).show(); return@launch }
                    }
                    Qr.decodeTrip(raw)?.let { pack ->
                        // A trip pack: configure channels, groups, stars and settings in one go.
                        val summary = container.messages.applyTripPack(pack)
                        Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
                        onDismiss()
                        return@launch
                    }
                    val card = Qr.decodeCard(raw)
                    val mine = me ?: return@launch
                    val r = if (card == null) MessagesRepository.ImportResult.Invalid else container.messages.importCard(card, mine.signPub)
                    val msg = when (r) {
                        is MessagesRepository.ImportResult.Added -> if (r.mutual) "You and ${card?.name} are friends ✓" else "Request sent to ${card?.name}. You can chat once they accept (if they scan your code too, it's instant)."
                        is MessagesRepository.ImportResult.KeyMismatch -> "Careful: this code doesn't match the ${r.existingName} you already know. Nothing was changed."
                        MessagesRepository.ImportResult.Invalid -> "That isn't a Farhop code."
                        MessagesRepository.ImportResult.Self -> "That's your own code 🙂"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (r is MessagesRepository.ImportResult.Added) onDismiss()
                }
            }
            Spacer(Modifier.height(10.dp))
            BigAction(Icons.Rounded.QrCode2, "Show my code", "Let your friend scan it with their Farhop.") { showCode = true }
            Spacer(Modifier.height(10.dp))
            BigAction(Icons.Rounded.Share, "Share the Farhop app", "Friend doesn't have Farhop yet? Send them the app over Bluetooth or Quick Share — no internet needed.") {
                if (!ShareApp.share(context)) Toast.makeText(context, "Couldn't open the share menu on this phone.", Toast.LENGTH_LONG).show()
            }
            if (onCreateGroup != null) {
                Spacer(Modifier.height(10.dp))
                BigAction(androidx.compose.material.icons.Icons.Rounded.Groups, "Create a group", "Pick friends; everyone gets an invite to accept.", onClick = onCreateGroup)
            }
            Spacer(Modifier.height(28.dp))
        }
    }

    if (showCode && me != null) MyCodeSheet(me) { showCode = false }
}

@Composable
private fun BigAction(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(m.surface3)
            .border(1.dp, m.lineBright, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.size(46.dp).glow(m.signal, radius = 4.dp, alpha = 0.25f).background(m.signal.copy(alpha = 0.16f), CircleShape).border(1.dp, m.signal.copy(alpha = 0.4f), CircleShape),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = m.signal, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
    }
}
