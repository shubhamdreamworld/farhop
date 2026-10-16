# Releasing a new Farhop version

Everything runs from a Terminal-panel tab (where `gh` is signed in as shubhamdreamworld and `netlify` as shubh971797@gmail.com).

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, commit.
2. Build the signed APK and copy it:
   ```
   $env:JAVA_HOME='D:\tools\jdk17'; .\gradlew :app:assembleRelease
   copy app\build\outputs\apk\release\app-release.apk dist\Farhop.apk
   copy dist\Farhop.apk C:\Users\shubh\Documents\Farhop-signing-backup\Farhop.apk
   ```
3. Write `docs/release-notes-X.Y.Z.md` (a short "what changed" list), commit, push:
   ```
   git push origin main
   ```
4. Publish the APK twice — once with the private source repo, once in the public downloads repo the website reads:
   ```
   gh release create vX.Y.Z dist/Farhop.apk --title "Farhop X.Y.Z" --notes-file docs/release-notes-X.Y.Z.md
   gh release create vX.Y.Z dist/Farhop.apk --repo shubhamdreamworld/farhop-releases --title "Farhop X.Y.Z" --notes-file docs/release-notes-X.Y.Z.md
   ```
   The website picks the new version up by itself (it reads the public releases list on every visit).
5. Only when the site itself changed (files under `site/`):
   ```
   npx --yes netlify-cli@latest deploy --prod --dir site --site dd7b3024-2197-4a4c-80e6-d1102da79536
   ```

Links: site https://farhop.netlify.app · downloads https://github.com/shubhamdreamworld/farhop-releases/releases · source https://github.com/shubhamdreamworld/farhop (private) · Netlify admin https://app.netlify.com/projects/farhop
