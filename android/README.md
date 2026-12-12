# 墨笺 Android

Native notes and handwriting for Android phones and tablets. The app uses the shared v3 folder
layout and a native drawing canvas.

## Current workspace

- one expandable file tree that overlays the canvas. The persistent Notes/Settings rail switches
  destinations and toggles the tree. Every folder level can directly contain notes and child folders.
- tapping a folder name selects it without changing the document. Its arrow changes expansion.
  The tree toolbar or row menu creates folders and pages. Page creation and import use the selected
  folder or the explicit folder menu target.
- per-tool flyouts and add-only presets for black, blue, and red fountain pens, highlighter, whole-stroke
  eraser, and freeform lasso selection; tool flyouts expose no delete-tool or delete-selection button;
- an icon-only drawing ribbon where the first tap selects a tool and a second tap opens its options;
- direct finger/mouse text creation: a blank tap creates an uncommitted caret without opening the
  Android keyboard, and a second tap on the selected text box enters editing;
- a clean writing canvas without duplicate breadcrumb or current-tool status overlays;
- a canvas-right full-page control and a compact floating toolbox in full-page view;
- a working icon-only View ribbon with normal/full-page modes, preset 50–800% zoom controls, a
  persistent finger-pinch zoom lock that leaves ribbon zoom controls active, page-width fit, the shared baseline menu, page colors,
  unbounded or automatically growing paginated A4 paper, optional page title, and light/dark page backgrounds;
- a new-page dialog that remembers the last successfully created page's paper, baseline and color;
- a pen-only panorama-hand toggle; finger input remains direct-content and two fingers always pan/zoom;
- an insert-space exception that accepts finger or stylus drag and shows a dashed preview for stylus/mouse hover while leaving mouse-primary direct;
- external-keyboard Backspace/Delete removes the current mixed selection when a native text editor is not focused;
- Settings includes local appearance and pen choices, native HTTPS sync, and note-folder
  selection, reloading and storage permissions;
- preserved motion prediction, two-finger pan/zoom, stationary pressure erasing, undo, and clear.
- a working Insert ribbon with editable tables, embedded attachments, PDF-as-pages, first-sheet
  spreadsheet previews, batch images, reusable stickers, and note-only links;
- independent image/PDF-printout view-filter preferences calibrated so source white maps to the
  `#1b1b1b` canvas, while original assets and exports remain unfiltered;
- light-theme export (white background and logical black ink restored to black) as a three-layer
  PDF, or a `.mjn` ZIP container carrying page JSON, embedded assets, and layer snapshots.

Folder descriptors, pages and assets persist in the chosen local library. Open or create that
library through Android's system directory picker. Native HTTPS sync is opt-in on a dedicated
copy. See [Android folder selection](../docs/design/android-folder-selection.md) and
[native synchronization](../docs/design/native-sync.md).

## Package and storage

- Release package ID `com.meta.inklab.debug` retains the deployed identity. Use the original signer
  for updates. Verify that the Release manifest is non-debuggable.
- Local workspace access uses Android's all-files permission for the selected local volume.
  Import/export uses the Android file picker. Native synchronization uses the Internet permission.
- Stylus and eraser input can draw. Finger/palm contact on the paper does not create ink.

## Build and lint

Use the repository-local Gradle wrapper:

```powershell
cd C:\Users\Meta\Project\Workspaces\mojian\android
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

The APK is written to `app\build\outputs\apk\release\app-release.apk`. Its version name has no
`-debug` suffix. Release uses the existing OMEN signing identity so it can update both deployed
devices without uninstalling or changing their private data directory. Verify the signer before
installation; a fresh machine's generated debug keystore does not match the deployed certificate.

Before cleanup, copy the current APK to `artifacts\current\Mojian.apk`, then run
`.\gradlew.bat clean`. Do not retain an old `app\build` tree or parallel APK candidate directories.

## Install and launch

Normal Android devices can use `adb install -r --user current <app.apk>`. The tested Xiaomi HyperOS build rejects the ADB install channel with `INSTALL_FAILED_USER_RESTRICTED`; copy the APK to Downloads, open it in Xiaomi File Manager, and choose the installer's `单次安装授权`. Do not enable a persistent global unknown-source setting.

Launch component:

```text
com.meta.inklab.debug/com.meta.inklab.MainActivity
```

## Stylus test sequence

The original fountain-pen experiment used these three independent controls:

- width: 0.1–2.0 mm, default 0.4 mm;
- pressure correction: 0–400%, default 200%;
- ink-flow/speed correction: 0–200%, default 100%.

The percentage boundary follows the values persisted by Notein: the displayed percentage is
divided by 100 before it enters the brush configuration (`200% -> 2.0`, `100% -> 1.0`). The wider
lab ranges are experimental; they are not evidence that Notein's own UI exposes those maxima.

Write the same short Chinese phrase while changing one parameter at a time. Repeat once with
`预测 开` and once with `预测 关`. Judge these separately:

- nib-to-wet-ink alignment during fast curves;
- visible tail snap or double image when lifting;
- start/end taper and horizontal/vertical contrast;
- pressure controllability at slow speed;
- palm/finger rejection.

Test unplugged. This tablet has shown charging-related touch/stylus noise, which is raw input noise
rather than evidence about the brush model.

## Gesture and pressure-eraser test

- Move two fingers together to pan. Pinch around a recognizable stroke to zoom; the point between
  the fingers should stay anchored.
- One finger must neither write nor move the page.
- Write and lift one normal stroke. On the next contact, press above the displayed `压擦阈值` for
  about 140 ms. The provisional ink should disappear and a circular whole-stroke eraser should
  remain active until lift.
- After zooming, write directly beside an existing stroke and confirm wet ink, dry ink, and the nib
  stay in the same coordinate space.

The Xiaomi shortcut adapter recognizes PageUp/PageDown only from the observed
`Xiaomi Smart Pen Keyboard` device. No actions are registered yet, so those exact pen events are
consumed and intentionally do nothing; PageUp/PageDown from ordinary keyboards are not captured.

## Open-source UI assets

The app ships a small source-selected subset of Microsoft's MIT-licensed Fluent UI System Icons.
See `..\THIRD_PARTY_NOTICES.md`. It does not ship the OneNote logo, proprietary Office art, or
copied OneNote UI screenshots.
