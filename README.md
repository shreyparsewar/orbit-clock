# Orbit Clock — Android live wallpaper

A clock made of sixty second-markers on a ring, each tethered to the centre by a
thread. The threads are damped springs: they sway on a wind curve, get plucked
when a second lands, and bend away from your finger. At `:59` the whole minute
sweeps back into the centre and the ring starts again.

![Orbit Clock live wallpaper](orbit-clock-preview.gif)

*Ten seconds, crossing a minute boundary — the per-second tick, the sweep, and
the digit roll.*

## Install

Grab `OrbitClock.apk` from the
[latest release](https://github.com/shreyparsewar/orbit-clock/releases/latest)
and tap it on your phone — you'll need "Install unknown apps" enabled for
whichever file manager or browser you use.

Then open **Orbit Clock → Set as live wallpaper**.

Android 8.0 or later. The APK is self-signed, so Play Protect may warn on first
launch.

## Settings

- **Theme** — System / Light / Dark
- **60fps** — on by default; turn it off for 30fps, which is noticeably kinder
  to the battery

A live wallpaper redrawing at 60fps costs real power. If battery matters more
than smoothness, 30fps still looks right.

## How it works

Everything is drawn in `OrbitRenderer.kt`, which has no dependency beyond
`Canvas`:

- **Position.** Each marker sits at `180° − 6°·(hand − second)`, where `hand`
  is real time eased and running 0.6s ahead, so the motion anticipates the tick.
- **Threads.** Each is a quadratic Bézier from the centre to its marker. The
  control point is offset along the curve's normal by `bend`, a damped spring:
  `accel = −140·(bend − wind) − 14·velocity`. Wind is a sine with a per-thread
  phase and period, seeded from the marker's absolute second so each thread keeps
  its own character.
- **Touch.** A finger within range pushes threads perpendicular to themselves,
  with falloff by distance and a kick scaled to how fast you moved.
- **Arrival.** A landing second overshoots the ring by 25.4%, fades in, and
  shifts from `#ff5610` to the body colour. Its thread gets a one-time pluck.
- **Departure.** From `:59.1` the minute sweeps back into the centre in a seeded
  random order, each marker blurring as it accelerates.

A `WallpaperService` owns a real surface, so this runs as a genuine render loop
rather than a sequence of snapshots.

## Build

Needs the Android SDK (platform 34) and a JDK 17+.

```
cd android
./gradlew assembleRelease
```

Release signing reads `keystore.properties` at the project root, which is **not
in this repository**. Without it the release build stays unsigned rather than
silently falling back to the debug key. If you fork this and want to ship
updates, generate your own key.

## Security

Audited against the built APK, not just the source:

- **No permissions at all.** No `INTERNET`, so the app cannot make a network
  request of any kind.
- **Not debuggable.** No `run-as`, no debugger attach.
- **No backup.** `allowBackup="false"`.
- **Minimal exported surface.** All `PendingIntent`s are `FLAG_IMMUTABLE` and
  name an explicit component.

## Licence

Provided as-is, for reference.
