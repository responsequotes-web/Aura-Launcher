AURA LAUNCHER - ANDROID PROJECT
================================
1. Open this folder in Android Studio (File > Open) and let Gradle sync.
2. Build > Build APK(s)  (or Run it on your phone).
3. Install it, press Home, and choose "Aura" > "Always" as the default home app.

The launcher UI is app/src/main/assets/index.html (your HTML). Replace that file
with a newer version any time and rebuild - nothing else needs to change.

How the real apps work
- MainActivity exposes window.AuraNative to the page:
    getApps()   -> JSON list of installed apps (name, package, icon)
    launch(pkg) -> opens the real app
    uninstall(pkg)
- The page detects AuraNative. Without it (normal browser) it shows the demo apps.
- Long-press an app: Pin / Unpin / Uninstall.

BUILD WITHOUT ANDROID STUDIO (GitHub)
1. Create a free GitHub account and a new repository.
2. Upload ALL files from this folder (including the hidden .github folder).
3. Open the repo's Actions tab > "Build APK" > wait ~3 min.
4. Open the finished run, download "aura-launcher-apk", unzip, install app-debug.apk.
   (allow "install unknown apps" for your browser/file manager if asked)
