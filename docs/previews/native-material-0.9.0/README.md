# Native Material 0.9.0 verification

Captured 2026-12-03 from native clients using fictional notes. These are runtime captures,
not the HTML proposal. Android uses a disposable read-only Pixel API 36 emulator clone;
Windows uses the isolated OMEN test build. The fixed 1440 x 900 Windows capture canvas
contains unused black space beyond the actual window; it is not an application panel.

- `android-fullpage.png`: normal chrome hidden, compact floating tools and visible file restore.
- `android-file-tree.png`: the same full-page mode with a transient 196 dp single file tree.
- `windows-editor.png`: custom green/light application chrome with the original dark document.
- `windows-appearance.png`: native appearance page with source/seed/mode controls.

Android instrumentation also selected and loaded the page, checked 34/50 rows, independent
light/dark system palettes when available, and two distinct frames of the official indicator. The root-page follow-up additionally clicks
a page directly inside the top folder, checks that no duplicate folder row is shown, and uses
the real new-page dialog to create another direct page.
Windows tests checked palette contrast, persistence without document recoloring, inactive-page
operations, layout and the 140-frame/4670 ms transparent loading reference. Physical pen feel
and real-device wallpaper/accent changes remain separate acceptance work.
