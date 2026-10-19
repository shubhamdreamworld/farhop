package app.farhop.ui.help

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.SubScreenBar
import androidx.compose.foundation.border
import app.farhop.ui.theme.farhop
import app.farhop.util.ShareApp

/** Plain-language guide. No protocol words; every step is something to do. */
@Composable
fun HelpScreen(onBack: () -> Unit) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenBar(title = "How to use Farhop", onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Farhop lets phones talk to each other directly — no SIM, no Wi-Fi network, no internet. Here's everything you need, in order.",
                style = MaterialTheme.typography.bodyLarge,
                color = m.textMuted,
                modifier = Modifier.padding(vertical = 6.dp),
            )

            Step(1, Icons.Rounded.Download, "Get Farhop on both phones",
                "Install it once from the file you were given. If your friend doesn't have it, tap Share the Farhop app (below, or under Add friend) and send it over Bluetooth or Quick Share. On their phone they open the file and tap Install; Android may ask them to allow installs from this source — that's normal for apps outside the store.")
            Step(2, Icons.Rounded.Radar, "Turn the mesh on",
                "Keep Bluetooth and Wi-Fi switched on (you don't need to be connected to anything). The green capsule at the top says Listening when Farhop is looking for phones. Tap it to pause or resume.")
            Step(3, Icons.Rounded.PersonAdd, "Add a friend — both must agree",
                "Tap Add friend. One of you shows a code, the other scans it: scanning sends a friend request, and the chat opens the moment the other person accepts (or scans your code back). You're called by your name plus a short code like #7K3P so two Ashas are never mixed up. Nobody can message you without this mutual yes — strangers can only send a request. Want people nearby to see your name and request you? People tab → Let new people find me (both phones).")
            Step(4, Icons.Rounded.ChatBubble, "Message",
                "Open the chat and type. If your friend is nearby it arrives at once. If they're not, the message waits on your phone and quietly rides along on other Farhop phones until it reaches them — it can take minutes or hours. Only a ✓✓ Delivered means it was really received.")
            Step(5, Icons.Rounded.ChatBubble, "Groups and status",
                "Add friend → Create a group: pick friends, they get an invite to join, and every group message is sealed separately for each member. Tap your name on the Chats screen to set a status (Available, Busy, your own words) that friends see nearby and through the mesh.")
            Step(6, Icons.Rounded.Mic, "Talk",
                "When a friend is linked (green dot), go to Talk, hold the big button and speak, let go to listen. If they're out of range, Farhop turns what you said into a text message instead.")
            Step(7, Icons.Rounded.Radio, "Walkie mode",
                "Settings → Voice → Walkie mode turns the phone into a walkie-talkie: hold the volume-down key to talk, even with the screen off or from a headset button. Tap the key once to keep talking, tap again to stop. " +
                    "Talk → Full-screen walkie shows the big button, the channel name (tap it to pick a friend or a group — a group reaches everyone in range at once), battery, link bars, Replay for the last 20 seconds you heard, and Speaker / Earpiece / Loud for noisy places. " +
                    "Hands-free? Turn on Voice-activated (VOX) in the same settings and it transmits whenever you speak while the Walkie screen is open.")
            Step(8, Icons.Rounded.BatteryChargingFull, "Battery",
                "Leave Battery on Auto. Farhop listens continuously only while you're using it or charging, and in short bursts the rest of the time. Waiting for someone? Tap Search harder for 10 min on the People tab.")
            Step(9, Icons.Rounded.Lock, "Privacy",
                "Strangers cannot see your name unless you turn on Let new people find me. Messages are locked so that only your friend can open them — phones that carry them along can't read them, and neither could anyone who records the radio.")

            SectionLabel("If it isn't working", Modifier.padding(top = 10.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Fix("We can't see each other", "Both phones need Farhop open or running in the background, Bluetooth and Wi-Fi on, within about 10–30 metres. On Android 10–12, Location must also be on (Android needs it for Bluetooth scanning; Farhop never reads where you are).")
                    Fix("The top says \"1 relaying\" or People shows a hidden phone, but no name appears", "Your phones are linked but neither knows the other. Either scan each other's codes (Add friend), or turn on Let new people find me on BOTH phones — then names appear and you can send a friend request.")
                    Fix("It stops working when I close the app", "Settings → Advanced → Keep running in the background, and allow Farhop to run in the background when Android asks. Some phones (Xiaomi, Oppo, Vivo, OnePlus) also need Farhop set to \"No restrictions\" in the phone's own battery settings.")
                    Fix("A message says Queued for a long time", "Nobody carrying it has met your friend yet. It keeps trying for 3 days (changeable in Settings → Advanced), then expires.")
                    Fix("Someone I don't know messaged me", "That's a message request. Accept to chat, or Block. Turn Let new people find me off to stop strangers introducing themselves at all.")
                    Fix("Talk doesn't work", "Live voice needs a direct link (green dot on the friend). Through other phones only text travels — use the Send as message option after speaking.")
                    Fix("The volume key doesn't talk", "Turn on Settings → Voice → Walkie mode and open Farhop once after turning it on. The key you chose there talks; the other one still changes the volume. From the lock screen use the Talk button on the Farhop notification or your headset button.")
                    Fix("It says Busy", "Someone else is talking on that channel. Wait for the chime to end, then hold the key again — only one person talks at a time, like a real radio.")
                    Fix("VOX keeps transmitting on its own", "Lower the VOX sensitivity in Settings → Voice, or turn VOX off — the key and the big button always work.")
                }
            }

            TextButton(onClick = { ShareApp.share(context) }, modifier = Modifier.padding(top = 6.dp)) {
                Icon(Icons.Rounded.Share, contentDescription = null, tint = m.signal, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Share the Farhop app with a friend", color = m.signal, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Step(n: Int, icon: ImageVector, title: String, body: String) {
    val m = MaterialTheme.farhop
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.size(40.dp).background(m.signal.copy(alpha = 0.16f), CircleShape).border(1.dp, m.signal.copy(alpha = 0.4f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = m.signal, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("$n · $title", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = m.textMuted)
            }
        }
    }
}

@Composable
private fun Fix(q: String, a: String) {
    val m = MaterialTheme.farhop
    Column {
        Text(q, style = MaterialTheme.typography.titleSmall)
        Text(a, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
    }
}
