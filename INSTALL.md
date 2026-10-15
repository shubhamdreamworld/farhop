# Farhop — install & use in 5 minutes

Farhop lets phones talk and message each other **with no SIM, no Wi-Fi network
and no internet**. Everything below is written for someone who has never
installed an app outside the Play Store.

## 1. Install (Android 10 or newer)

You need the file **`Farhop.apk`**. Get it one of three ways:

| How | What to do |
|---|---|
| From a friend who already has Farhop | Ask them to tap **Add friend → Share the Farhop app** (or Settings → Share the Farhop app). It arrives over Bluetooth / Quick Share — no internet. |
| From a file you were sent | Open it from WhatsApp, email, Files, etc. |
| Build it yourself | See "For the developer" at the bottom. |

Then:

1. Tap the file. Android says *"For your security, your phone is not allowed to install unknown apps from this source."* Tap **Settings**, switch on **Allow from this source**, go back.
2. Tap **Install**. If Play Protect asks, tap **Install anyway** (Farhop is not in the store, that's all this means).
3. Open **Farhop**.

## 2. First run (one minute)

1. **Choose a 6-digit passcode** and type it twice. It locks everything Farhop keeps on the phone. **Write it down somewhere safe — it cannot be recovered**, and five wrong tries in a row erase the app.
2. Type the name friends should see. Tap **Create my identity**. Farhop makes your private keys on the phone — nothing is sent anywhere.
3. Choose who can see you nearby (friends only, or anyone with Farhop), then **Continue**.
4. Tap **Allow** on each card: *Nearby devices*, *Microphone*, *Notifications*, *Run in the background*. Then **Start the mesh**.

Farhop asks for the passcode again after 5 minutes away (change it in Settings → Security) and after every phone restart.

That's it. The green capsule at the top says **Listening**.

## 3. Add a friend (both must say yes)

Both of you open Farhop and stand together.

1. Tap the green **+ person** button (Chats or Nearby screen) → **Add a friend**.
2. One of you taps **Show my code**; the other taps **Scan their code** and points the camera at it. Scanning sends a **friend request**.
3. The other person taps **Accept** (or simply scans your code back — then it's instant). Now the chat is open on both phones.

Everyone is shown as a name plus a short code, e.g. **Asha #7K3P**, so two people
with the same name are never confused. **Nobody can message you until you have
both agreed** — a stranger can only send a request, which you accept or ignore.

**"1 relaying" at the top but nobody listed?** Your phones are linked but don't
know each other yet. Scan codes, or turn on **Settings → Discoverable to new
people** on **both** phones — then names appear and you can send a request.

Groups: **Add friend → Create a group**, pick friends, they accept an invite.
Status: tap your name on the Chats screen (Available / Busy / your own words).

## 4. Message

Open the chat, type, send.

- **Friend nearby** → arrives at once.
- **Friend out of range** → the message waits on your phone and rides along on other Farhop phones until it reaches them. Can take minutes or hours.
- ✓ *Sent*, *Carried by relay* = on its way. ✓✓ **Delivered** = your friend's phone really received it.

## 5. Talk (walkie-talkie)

When a friend shows a **green dot**, open **Talk**, pick them, **hold** the big
button and speak, **let go** to listen. Out of range? Hold the button anyway —
Farhop turns what you said into a text message (Android 13+ phones).

## 6. Battery

Leave **Settings → Battery** on **Auto**. Farhop scans continuously only while
you're looking at it or charging; otherwise in short bursts. Expecting
someone? **Nearby → Scan continuously for 10 min**.

## If something doesn't work

| Problem | Try |
|---|---|
| We can't see each other | Both phones: Farhop open, Bluetooth **and** Wi-Fi on (no network needed), within ~10–30 m. Android 10–12 also need Location on. Walk closer. |
| Stops when I close the app | Settings → *Keep mesh running* on. Xiaomi/Oppo/Vivo/OnePlus: phone Settings → Battery → Farhop → *No restrictions*. |
| Message stuck on *Queued* | No carrier has met your friend yet. It keeps trying for 3 days. |
| Unknown person messaged me | It's a *message request*. Accept or Block. Turn *Discoverable* off to stop this. |
| Talk doesn't work | Live voice needs the green dot (direct link). |

Tap **Settings → How to use Farhop** any time for this guide inside the app.

## Removing Farhop

Uninstalling (or Settings → Apps → Farhop → Clear storage) deletes everything:
the encrypted database, your keys, settings and the shared-app copy. Farhop
keeps nothing outside its own private folder, never backs up to the cloud, and
there is no "keep app data" option. For the cleanest exit, tap **Settings →
Security → Erase everything** first, then uninstall.

---

## For the developer

Build a signed release APK (this is the file you share):

```bash
./gradlew :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk` → rename to `Farhop.apk`.
Needs `keystore/farhop-release.jks` and `keystore.properties` (both git-ignored,
created once). **Back those two files up** — without them a future version
cannot install over the old one. Debug builds (`assembleDebug`) install as a
separate app (`app.farhop.debug`) and never clash with the release.
