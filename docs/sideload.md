# Giving Farhop to a phone with no internet

Settings → **Give Farhop to a phone nearby**.

1. Your phone opens a local-only hotspot (Android's own feature; it does not use mobile data and does not share your Wi-Fi).
2. The screen shows a Wi-Fi join code, the network name and password, and an address like `http://192.168.43.1:8787/`.
3. On the other phone: join the hotspot (scan the code with the camera or type the password), open the address in any browser, tap **Download Farhop.apk**, open the file, allow installs from the browser, tap **Install**.
4. Leave the screen on your phone to close the hotspot.

The page and the APK come from a tiny server inside Farhop that answers only those two paths. The APK is the exact copy installed on your phone (same version, same signature), so updates install over it later.
