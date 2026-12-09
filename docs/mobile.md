# Android app

`apps/mobile/` is a small native Android app (Kotlin, one activity) whose screen is a WebView that
opens the interface the server already serves. Every deploy updates what the app shows; the APK
only needs reinstalling when something native changes. The name, colors and version come from
`brand.json` and `apps/web/package.json` at build time.

## What is native

- **Server addresses.** On first launch the app asks for the server address and checks it with
  `GET /api/health` (it has to answer `ok`, `name` and `version`). Without a scheme it tries https
  and http at the same time and keeps the first that answers, https first. Several addresses of
  the same server can be saved (for example `http://<home ip>:7710`, which works without Tailscale,
  and the Tailscale name for outside): the first
  one is the preferred one. On launch, when a page fails to load and when the network changes, the
  app checks them all at once and opens the preferred one that answers, keeping the current
  screen. Nothing about the tailnet is in the APK (the repo is public). Each address is its own
  origin for the WebView, so it has its own session: you log in once per address.
- **Back button**: same as Esc in the interface (closes menus, sheets and dialogs, the readers go
  back to the detail), then the previous view; on the home view the app goes to the background.
- **System bars** take the theme's background, with light or dark icons by luminance.
- **Readers** (`FULLSCREEN` views in `router.svelte.ts`) hide the system bars (a swipe from the
  edge shows them for a moment) and keep the screen on.
- **File picker** for uploading books (any file type: Android doesn't know the MIME type of
  `.epub`, `.mobi` or `.fb2` everywhere; the server rejects what it can't read).
- Links to other sites (a manga's source, Open Library) open outside the app.
- **Updates** from GitHub Releases (see below).
- **Android 17 local network permission** (`ACCESS_LOCAL_NETWORK`, shown as "Nearby devices"):
  without it the home network is blocked. The app asks for it only when no address answers, then
  retries a few times (the permission takes a moment to apply).

## Bridge

The interface talks to the app with `LibraryApp.postMessage(json)` (`apps/web/src/lib/shell.ts`).
The object exists only for the saved addresses' origins (`WebViewCompat.addWebMessageListener`),
main frame only. In a browser it doesn't exist and `shell.ts` does nothing.

| Message | When |
|---|---|
| `{"t":"theme","bg":"#rrggbb"}` | on load and on every theme change |
| `{"t":"immersive","on":bool}` | entering or leaving a reader |
| `{"t":"server"}` | "Direcciones del server" in Settings → Account or on the login screen |
| `{"t":"update","do":"state"\|"check"\|"install"}` | on load (`state`) and on "Actualizar" (`check`, or `install` when it's ready) |

The app answers `update` by calling `window.__libraryUpdate({ current, status, version?, progress?,
error? })` every time the state changes (`status`: `off` in debug builds, `idle`, `checking`,
`downloading`, `ready`, `installing`, `latest`, `error`; see `lib/appUpdate.svelte.ts`).

The app calls `window.__libraryBack()` on the back button: `true` if the interface used it,
`false` to send the app to the background. Messages are only ever added, never changed: an old APK
ignores the ones it doesn't know, and an interface without `__libraryBack` falls back to the
WebView history. The user agent ends in `LibraryApp/<version>`.

## Updates

`Updater.kt`, based on Haze's. Release builds (not debug: another key) check
`releases/latest/download/latest-android.json` (`library.updates` in `gradle.properties`) when the
app opens or comes back, at most every six hours. If there's a newer version, they download the
APK in the background and check its sha256 against the JSON; Android checks the signature.

- If Android allows installing without asking (Android 12+, the "Install unknown apps"
  permission, and the app itself installed the current version, so not the first manual
  install), it installs when you leave the app, unless a file picker is open. The current screen
  is saved and the new version opens on it.
- "Actualizar" (in Más on the phone, and in Settings → Account), like Haze's: it shows the installed
  version, "Bajando 0.6.0… 42 %" or "0.6.0 lista · tocá para instalar" (with a dot on Más). Tapping
  checks right away or installs what's ready; Android closes the app to replace it and it reopens on
  the same screen (Android doesn't relaunch it by itself). The first time it opens the "Install
  unknown apps" setting, and while the current version was installed by hand Android asks to
  confirm.
- With an interface older than that (it never sends `update`), when you're not in a reader or on
  the server screen, a dialog offers it instead: "Actualizar" opens the permission setting the
  first time and then the system's install dialog; "Después" doesn't ask again until the app
  restarts.

## Publishing

Every version tag (`vX.Y.Z`, CLAUDE.md) runs `.github/workflows/android.yml`. It checks that the
tag matches `apps/web/package.json`, builds the signed release APK, and
`.github/scripts/android-release.sh` uploads it to that tag's Release as `<name>-X.Y.Z-android.apk`
with `latest-android.json`. The Release is marked as latest only once both are up. Pushes to `main`
and PRs that touch the app build a debug APK as an artifact (7 days). Gradle's cache is handled by
`gradle/actions/setup-gradle`; only `main` writes it.

Signing comes from three repo secrets: `ANDROID_KEYSTORE` (the `.jks` in base64),
`ANDROID_KEYSTORE_PASSWORD` and `ANDROID_KEY_ALIAS` (`tomo`); `ANDROID_KEY_PASSWORD` only if it
differs from the store's. The keystore lives outside the repo, in `~/.android-keys/tomo/` on the
PC (`LEEME.txt` there). Every version is signed with it: if it's lost, every phone has to uninstall
the app to install a new version, so keep a second copy off the PC.

## Build

Needs the Android SDK (Android Studio installs it) and JDK 17+. Point Gradle at the SDK with
`ANDROID_HOME` or `apps/mobile/local.properties` (`sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk`,
gitignored).

```powershell
cd apps/mobile; ./gradlew.bat assembleDebug     # app/build/outputs/apk/debug/<name>-<version>-debug.apk
cd apps/mobile; ./gradlew.bat assembleRelease   # signed with keystore.properties, or the debug key
adb install -r app/build/outputs/apk/debug/Tomo-0.4.0-debug.apk
```

Local release signing: `apps/mobile/keystore.properties` (gitignored) with `storeFile`,
`storePassword`, `keyAlias`, `keyPassword`, pointing at the keystore in `~/.android-keys/tomo/`.
Without it the release build uses the debug key (it won't update over a published one).

## Trying it in the emulator

The emulator reaches the PC as `10.0.2.2`. With the mock API (no backend needed):

```powershell
cd apps/web; npm run dev:mock      # then in the app: http://10.0.2.2:5173, any user, password "mock"
```

The address check is a native `GET /api/health`, outside the browser's mock: in mock mode Vite
answers it (`mockHealthPlugin` in `vite.config.ts`). Vite's dev client
reloads the page every time its websocket reconnects, which happens whenever the app comes back
from the background (the file picker, for example): to test those flows use a Vite config with
`server: { hmr: false, ws: false }`. Debug builds allow `chrome://inspect` on the WebView.
