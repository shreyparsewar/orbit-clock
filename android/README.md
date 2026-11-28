# Orbit Clock — Android

A clock of sixty second-markers on a ring, each tethered to the centre by a
damped-spring thread, drawn on Android `Canvas`.

## What's in the APK

| Component | Animated? | Why |
|---|---|---|
| **Live wallpaper** (`OrbitWallpaper`) | Yes, 60fps, touch-reactive | A `WallpaperService` owns a real surface and can draw every frame |
| **Home-screen widget** (`OrbitWidget`) | No — still frame, ~1 min refresh | App widgets are `RemoteViews` rendered by the launcher; `WebView` and `SurfaceView` are not allowed, so a widget can only ever be a bitmap |
| **App screen** (`MainActivity`) | Yes | Live preview plus the wallpaper and theme controls |

The widget limitation is the Android framework, not this code. No app on the
Play Store has an animated home-screen widget, which is why the live wallpaper
is the component that does the real work here.

### Widget notes

- **Transparent background.** The widget draws onto a transparent bitmap so it
  sits on the wallpaper. Ink colour follows the *system* light/dark theme, not
  the wallpaper, so a dark wallpaper with a light system theme gives dark
  markers on a dark background — the Theme button in the app forces either.
- **Bitmap is capped at 360px** on its longest side. A `RemoteViews` tree
  crosses a Binder transaction capped near 1MB and the bitmap travels inside
  it; a 3x3 widget at density 3 is ~250dp → 750px → 2.1MB, which fails to
  apply and leaves the widget blank. The render density is scaled by the same
  factor so the geometry stays proportional, and the `ImageView` scales it up.
- **Refresh is a one-shot alarm aimed at the next `:00`**, re-armed each tick
  and cancelled when no widget is placed. `setInexactRepeating` batches hard
  enough to drift most of a minute off the boundary.

## Build

Needs the Android SDK (platform 34) and a JDK 17+.

```
gradlew.bat assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`

Release signing reads `keystore.properties` at the project root (gitignored,
alongside the `.jks`). Without that file the release build stays **unsigned**
rather than falling back to the debug key — losing the keystore means you can
no longer ship updates that install over an existing copy, so back it up.

`assembleDebug` still works for development. Debug builds carry the
`.debug` application-id suffix, so they install side by side with the release
one and can't be confused for it.

## Install

Sideload the APK (`adb install -r app-release.apk`, or copy it to the phone and
tap it — you'll need "Install unknown apps" enabled for your file manager).

Then:

- **Wallpaper:** open Orbit Clock → *Set as live wallpaper*
- **Widget:** long-press the home screen → Widgets → Orbit Clock

Self-signed, so Play Protect may warn on first launch. If you installed an
earlier debug-signed build, uninstall it first — Android refuses an update
whose signing key changed.

## Security posture

Audited against the built APK, not just the source:

- **No permissions.** No `INTERNET`, so the app cannot make a network request
  of any kind. The only entry is AGP's own signature-level
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
- **Not debuggable.** `isDebuggable = false` on release, so no `run-as` and no
  debugger attach.
- **No backup.** `allowBackup="false"`; there is nothing worth extracting.
- **Exported surface is three components.** `MainActivity` (launcher),
  `OrbitWallpaper` (guarded by `BIND_WALLPAPER`, required by the platform) and
  `OrbitWidget` (needs export to receive `APPWIDGET_UPDATE` from the system).
  The widget receiver's filter deliberately omits the private `TICK` action —
  the refresh alarm uses an explicit `PendingIntent`, which needs no filter —
  so no other app can drive redraws. `onReceive` reads no extras.
- **All `PendingIntent`s are `FLAG_IMMUTABLE`** and name an explicit component.
- **Widget bitmap size is clamped** to 80–480dp before allocation, so an odd
  size from the launcher cannot cause a huge allocation.

R8 is intentionally off: there is no network, auth or secret for shrinking to
protect, and `OrbitPreview` is instantiated by name from XML, so enabling it
unverified risks a crash for no security benefit.

## Settings

- **Theme** — System / Light / Dark, applies to both wallpaper and widget
- **60fps** — uncheck for 30fps, noticeably kinder to the battery

## Structure

```
app/src/main/java/com/shreyash/orbitclock/
  OrbitRenderer.kt    the port — geometry, springs, sweep, centre roll
  OrbitWallpaper.kt   WallpaperService, the animated path
  OrbitWidget.kt      AppWidgetProvider, the still path
  MainActivity.kt     live preview + controls
  Prefs.kt            theme and frame-rate settings
```

`OrbitRenderer` is the whole clock and has no Android UI dependencies beyond
`Canvas`, so both the wallpaper and the widget draw through the same code.

### Notes on the port

- `quadraticCurveTo` → `Path.quadTo`; the strand gradient → `LinearGradient`
  with seven stops, so the travelling pulse is a direct map rather than an
  approximation.
- The marker blur during sweeps uses `BlurMaskFilter`, which needs a software
  canvas — the wallpaper uses `lockCanvas()` rather than `lockHardwareCanvas()`
  for that reason.
- The seeded PRNG and the shuffle are ported verbatim, so each marker keeps the
  same wind phase and each minute sweeps off in a stable order.
- The widget builds a fresh `OrbitRenderer` per frame, so no spring state
  carries over and every strand sits at its resting bend for that moment.
