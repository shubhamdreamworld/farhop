# Farhop 0.4.2

**Signed with a new key: uninstall the previous Farhop before installing this one.** Your
contacts and messages are on the phone only, so export anything you need first (Settings →
Research mode zip, or re-add friends by scanning codes afterwards).

**Nothing in the app reports to Google any more**
- The Google "code scanner" module is gone. Farhop now reads QR codes itself: your camera, and
  a small open-source decoder (ZXing) running on the phone. The first time you tap Scan, Android
  asks you to allow the camera. Nothing about the code leaves the phone.
- Google's built-in AI (Gemini Nano, on phones that have it) used to carry Google's usage-reporting
  transport into the APK. That transport is removed and replaced by a stub that does nothing, so
  Gemini Nano still answers but cannot phone home through Farhop. Checked in the build: no
  trace of the transport in the dependency list or in the APK.
- The README section "What touches the internet" lists what is left: the optional model download
  (only when you tap it), Android's own AICore model updates, and Play services' own updates for
  the Bluetooth/Wi-Fi radio layer.

**Safer updates**
- An app update can no longer wipe your database (the destructive-migration fallback is gone;
  every schema version is frozen and tested).

Everything except the optional model download works with no internet.
