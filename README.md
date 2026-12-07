# neon Notes

Native Android notes app (Java, framework APIs only, no AndroidX). Source only; no APK is included.

## Build
Open in Android Studio (Ladybug or newer) and run, or: `gradle assembleDebug` (JDK 17, Android SDK 35, Gradle 8.9).
minSdk 26, targetSdk 35. Everything is processed on-device.

## Layout
- `app/src/com/neon/notes/core/` - pure-Java logic (JSON, model, .neon, math evaluator, typed math, handwriting recognizer, DOCX/TXT export). Tests: `tests/CoreTest.java`.
- `app/src/com/neon/notes/` - Android UI (home, editor, settings, drawing, auth, export/import).
- `app/assets/` - Fredoka fonts and the digit recognizer data.

## Notes
- Predictive back (Android 13+) is implemented for the editor and settings; the system back-to-home animation is kept on the home screen.
- Liquid glass: glass buttons lean toward the finger with a moving specular highlight; the EliteAI button plays a light sweep. Real backdrop blur is not used.
- Notes open by growing out of their card and close by shrinking back into it (also driven by the predictive back swipe).
- Search bar and New note button are frosted glass (soft blur of the list behind). Search icon is the supplied glass magnifier. Notes have a font picker (Fredoka, Sans, Serif, Monospace, Handwriting, Casual, Condensed, Rounded, Typewriter).
- The EliteAI button shows the supplied logo and opens a "coming soon" sheet; no AI features yet.
- The Android layer was compile-checked but not run on a device, so expect some first-run fixes.

## v5-v7 changes
- Fixed crash on launch (Window.getInsetsController before decor exists) and blank page area on open (pages are now built after layout).
- Editable title in the editor top bar ("Unnamed note", "Unnamed note 2", ... when left empty).
- Favourite / Lock / Save as moved into the hamburger menu.
- Pages use nearly the full screen width and sit closer to the top and bottom bars.
- EliteAI emblem sits inside the bottom bar, without a disc.
- More space between the category tabs and the note grid; search bar and compose button restyled after the prototype (compose icon: filled square with pen).
- v7: fixed icons that were missing (compact path strings are tokenised again), lines disappearing when pressing Enter (editor is wrap-content again), removed the big first-launch circle button; kept the v4 home-screen fixes.

## Final
- App icon: adaptive icon (light), night variant (`mipmap-night-anydpi-v26`), and a single monochrome layer for themed/tinted icons (system palette, light and dark). Version name 1.0.0.
- Glass: on Android 12+ the blur behind the search bar, compose button, editor menu and drawer is a real GPU blur (RenderEffect, blur + saturation) of the live view behind; Android 8-11 keep the CPU blur. Tint and edge follow the neon Clock (palette-tinted fill, hairline edge bright at the corners).
- Icon glyph scaled down about 20%.
- Tablet: removed the third editor pane; notes open full screen, list fills the space next to the navigation.
