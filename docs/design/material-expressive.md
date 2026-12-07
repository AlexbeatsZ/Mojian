# Material 3 Expressive experiment

Last verified: 2026-12-03. Branch: `codex/material-3-expressive`.
Status: preview accepted by the user on 2026-12-03. The user explicitly chose to finish
Android/Windows native implementation and verification before merging into master.
Native Android/Windows implementation, runtime verification and both 0.9.0 deliverables are
complete. The accepted design branch is integrated into master; release publication is tracked
in the December project log.

## User requirements and design boundary

The 2026-12-02 clarification takes precedence over the first Material proposal and
the older two-pane workspace specification where explicitly changed below.

- The document editor prioritizes writing space and the user's existing operation habits.
  Do not enlarge its chrome merely to resemble a Google example. Previously specified
  behavior must survive a style change; new editor layout or interaction choices should
  be shown concretely and discussed with the user before implementation.
- Files, appearance, sync configuration and other independent application pages may use
  the fuller Material layout, typography, labeled controls and expressive motion.
- The editor has one compact file tree. There is no separate page pane or wide rail.
  All directories are **folders**; there is no notebook/section distinction in the UI.
  Pages appear directly beneath their containing folder, mixed with nested folders.
  Preserve folder nesting, manual ordering, expansion and the selected page on mode changes.
  The production folder-library v3 owns persistence; this proposal does not migrate data.
- Editor baseline: 34 px tab row, 50 px regular toolbar, approximately 196 px file sidebar.
  These are the custom dense editor's preview dimensions, not claims about Google's stock
  mobile component dimensions. The sidebar can be hidden without losing its restore action.
- 2026-12-07 user correction: the file-tree toggle stays in a 32 px/dp workspace rail (not the tab row),
  the tree has no visible scroll bar, and full-page quick tools reuse the regular ribbon icons exactly.
- No extra app-brand/title row, pane headings, decorative folder footer, labeled bottom
  navigation, permanent tool captions, breadcrumb card in the editor. The 2026-12-06 user request explicitly adds a compact bottom-center
  floating zoom strip (minus/value/plus/lock), available in normal and full-page mode.
  Keep file/page names, top-level category tabs and functional values such as font/zoom.
  All Start/Insert/Draw/View command ribbons are icon-first with tooltips/accessibility names.
  Parameter labels belong in the selected tool's second-click flyout.
- Preview icons embed the checked-in official Material Symbols SVG assets as data-URI masks.
  Never depend on a network icon font or put ligature names into visible elements: the inline
  conversation renderer did not load that font and exposed clipped English names on 2026-12-03.
  Use platform system text fonts in the self-contained preview; no external fonts are required.
- Full-page mode hides the tab row, regular ribbon and file tree, handing the view to the
  canvas and content-sized floating quick toolbar. Existing small floating restore/search/
  toolbar-toggle/exit actions remain. Reopening the tree is transient and does not restore
  the normal chrome. Leaving full-page restores normal tree state. The quick toolbar measures
  only its configured buttons and preserves their selected order.
- Preserve the first-click-select / second-click-parameters tool contract, save barriers,
  conflict review, viewport, undo and platform pointer routing during native implementation.

## Color and appearance

- Color sources are independent from light/dark mode: system dynamic palette, custom seed,
  and the default purple seed. Each source supports system/light/dark appearance.
- The preview bundles Google's `@material/material-color-utilities@0.3.0` with its Apache-2.0
  notices and uses `SchemeTonalSpot` + `MaterialDynamicColors` to generate semantic roles.
  Do not substitute a single CSS hue rotation for a complete, contrasting Material palette.
- Custom colors can be selected with a picker, presets or a validated six-digit hex value.
  Switching system/default sources must retain the user's custom seed for later selection.
- The preview cannot read a native wallpaper or OS dynamic palette. System-source choices
  are explicitly labeled example palettes. Do not report them as actual device detection.
- Android: use the official `DynamicColors` availability check / dynamic theme when supported;
  Android version alone or a Pixel brand check is insufficient. Unsupported devices use a
  documented default fallback; custom seeds remain available. Runtime device acceptance is pending.
- Windows: use the native accent color API (`UISettings.GetColorValue(UIColorType.Accent)`)
  as the seed for the matching Material scheme. This is an accent-derived scheme, not an
  Android wallpaper palette. Observe relevant system color/appearance changes at runtime.
- Persist appearance per device. The theme seed changes application chrome, surfaces, controls
  and the native loading indicator. It must not recolor paper, stored ink, document text,
  assets or PDFs. Existing light/dark document presentation remains governed by settings-memory.md.

## Required loading animation

The user explicitly requires **Google Material 3 Expressive Loading Indicator**:
continuous rotation with smoothly morphing irregular geometric shapes. A generic circular
spinner, static star, progress line or hand-made approximate shape cycle is not an equivalent.

- The preview embeds Google's official uncontained demonstration GIF and decodes its 140 frames
  locally with `omggif@1.0.10`. Composite delta frames, retain original timing and derive coverage
  from the reference foreground/background. Render the shape alone on a transparent 48 px canvas
  in the generated Material primary color. Do not display the demo's brown/white palette or add
  a white circle. The replay action runs for eight seconds so a full shape cycle is visible.
  This is a theme-aware reference rendering, not a native component implementation.
- Android must use Google's `com.google.android.material.loadingindicator.LoadingIndicator`.
- Windows should reuse/port the official shapes and interpolation/motion behavior, then receive
  visual acceptance against the reference. Do not call the WPF port an official Google component.
- Preserve delayed reveal, loading/edit locks, failure recovery and reduced-motion behavior.
  Do not add artificial waits to real page loading merely to show the animation.

## Preview and validation

`docs/previews/mojian-material-expressive.html` contains invented notes, an expandable single
folder tree, temporary writing/undo, icon ribbons, normal/full-page modes, configurable floating
tools, independent Material pages and dynamic/custom color exploration. Several commands are
illustrative; it is not the native app or a feature-completeness claim. No real notes, system
configuration or sync endpoints are accessed.

2026-12-02 browser inspection covered desktop compact dimensions (34/50/196), icon-only Insert
and View commands, Start's functional font/size values, desktop/phone full-page visibility,
the official animated loading reference, second-click pen parameters and custom/system example
color source controls. A green-to-blue seed change altered chrome primary while paper and ink
stayed byte-for-byte the same CSS values. Five seeds generated valid light/dark role colors with
the official utility. Native touch/pen behavior and OS palette adoption remain unverified.

The preceding browser checks missed the conversation renderer's icon-font failure and the
demo GIF's visible background. The user's 2026-12-03 screenshots are the failure evidence.
The correction removes external runtime resources entirely. Reinspection uses a sandboxed
iframe with external styles/fonts/connections forbidden, checks all four command ribbons and
the folder tree, and visually checks dark/default and light/custom-color loading frames.
Desktop dimensions remain 34/50/196; full-page hides all three regular chrome areas, and the
390 px phone view and 320 px container have no horizontal app overflow. Browser inspection is distinct from
acceptance of the final conversation embed and the native implementation.

## Native implementation and current verification

- Implementation starts from `feature/folder-library` including 0.8.2 save fixes, merged into
  the design branch. The earlier unaccepted native experiment was replaced with that baseline.
- Android uses MDC 1.14.0, native Material Symbols, one 196 dp folder/page tree, 34/50 dp rows,
  compact overlay navigation and a content-sized full-page toolbar. `LoadingIndicator` replaces
  the delayed thin line, retaining the existing `PageLoadingFeedback` lock/reveal/failure lifecycle.
  The first-receive screen also uses the same component. Animator-scale zero uses Google's
  reduced-motion fallback; normal motion must be checked with animator scale 1 on the test clone.
- Device-local `material-appearance` preferences hold source/seed/mode. Chrome rebuilds without
  rebuilding canvas/ink state. The pinned MDC color-utilities library-group API is used only in
  `ChromePalette.create` with a local documented lint suppression; global lint is not disabled.
- Windows uses the pinned C# port `Bdziam.DynamicColor` 0.0.11 for Google's TonalSpot algorithm,
  `UISettings` accent/appearance observation and per-device `AppPreferences.ChromeAppearance`.
  Theme brushes are dynamic resources; paper and stored ink remain independent. The unified tree
  retains existing navigation/context operations, resolving inactive-page actions by their owner
  without switching the editor. Both clients focus the owning folder before selecting a page. Full-page transient tree overlays the canvas.
- `MaterialLoadingIndicator` renders the official reference's transparent frames, with original
  timing and theme primary color. WPF checks verify all 140 frames, 4670 ms and transparent corners.
  Windows page reads remain synchronous as before; this UI change does not add artificial loading.
- Android JVM: 354 total, zero failures, one opt-in skipped; Release/APK-test packaging and lint
  passed during implementation. Native emulator instrumentation covers real page selection/loading in MainActivity, 34/50 layout,
  tree labels, full-page controls, custom palette and independent light/dark system palette,
  official indicator and distinct motion frames. Both debug/release lint variants pass.
- Windows: final functional suite 340 total, 339 passed. Material/layout/navigation, inactive-page
  management and original-loader decoding checks pass; the only failure is the known HandPan
  pixel comparison. Final standalone-page style/Material checks pass (8 tests); self-contained packaging passes. The baseline
  HandPan pixel test retains its original failure/threshold. One fixture failure was isolated to
  Windows tar decoding UTF-8 Chinese names as CP936; correcting only the temporary test copy made
  all four ink-codec tests pass, without changing product or test assertions.
- Windows OMEN's existing dirty checkout is untouched. Verification uses only
  `%LOCALAPPDATA%/Temp/.agents/mojian-material/source`; remove this duplicate when delivered.
  Android runtime tests use a read-only emulator clone and fictional notes, not the physical K70.
- User confirmed on 2026-12-03 that **all folder levels can contain pages directly**. Top folders
  now follow the same visible rule as child folders. Root pages must appear directly in the single
  tree, not below a synthetic adapter row. Read/write, native creation/navigation and receive-only compatibility are verified on
  `codex/folder-root-pages`; see folder-library.md before modifying the storage mapping.

## Continuation boundary

Keep both current deliverables aligned with the completed native implementation. The Android
Release retains the production signer/identity and both clients retain the production save/sync fixes. Re-read relevant
workspace/input/storage design documents instead of copying another project's implementation.
Native physical pen and actual system-palette acceptance remain separate from compilation.

## Proposed file panel: single-level drill-down (2026-12-07, not implemented)

User-discussed idea, recorded for a later preview; the accepted multi-level tree stays in force until
the user approves a preview. It follows the compact form of M3's list-detail layout (one pane at a
time, like a phone file manager), so it is within the design system.

- One panel of the same width (about 196 px/dp) inside the existing 32 px/dp rail layout; no second pane.
- The panel lists only the current folder: subfolders (trailing `›`) and pages mixed in manual order.
  Tapping a folder replaces the list with that folder; tapping a page opens it.
- A small title bar: back arrow plus the current folder name; at the library root, no back arrow.
  Clickable breadcrumb segments are allowed by M3 but not the default: the user has few levels and
  small segments invite mis-taps on phones.
- Remember each folder's last scroll position, so returning to a parent lands where the user left it.
- Entering/leaving a folder uses M3 shared-axis X motion (forward slides in from the right).
- New folder/page are created in the folder being shown. Trade-offs to show in the preview: no
  whole-library overview, more taps across folders, and cross-folder moves via a "move to" menu
  instead of tree drag-and-drop.

## MD3 review (2026-12-07)

Gaps found against Material 3 / M3 Expressive; items in brackets conflict with an explicit user
requirement, which wins. Not yet implemented unless stated.

- Loading: Android page loading and first receive use the official `LoadingIndicator`. Windows page
  switching shows no indicator at all (synchronous read on the UI thread), so the required morphing
  indicator never appears for slow pages. Long Android operations (PDF/image/sticker import, export,
  spreadsheet preview) only show a Toast; the sync-settings save dialog has text without an indicator.
  Windows export/print/import show no indicator.
- Motion: no M3 motion outside the page-loading fade (Android 180/140 ms, default interpolator rather
  than emphasized easing/spring). File tree show/hide, compact drawer, full-page enter/exit, ribbon tab
  switch, settings/backstage navigation and menus switch instantly. Windows has no animation at all.
- Components: Android uses platform `android.app.AlertDialog` and Toast (about 80) instead of
  `MaterialAlertDialogBuilder`/Snackbar; Windows uses Win32 `MessageBox` (about 30) that ignores the
  theme. The full-page strip is custom rather than MDC's floating toolbar.
- Color: about 50 literal colors remain in Windows XAML (canvas surround, split divider, conflict
  title, combo popup border, PDF badge); Android status/conflict chips are fixed `#EE232323` and
  insert icons use fixed RGB tints, so light/custom themes are inconsistent.
- Shape/type: corner radii 2/10/13/16 dp mix outside the M3 shape scale; labels use fixed 11 sp/px
  instead of type-scale roles. [Compact 34/50/196 chrome and 28–34 dp controls below the 48 dp touch
  target are the user's explicit editor requirement.] [Single file tree instead of a navigation
  drawer/rail; icon-only ribbons without labels.] [Windows indicator is a replay of the official
  reference, not a native component, as accepted.]

## Official references

- https://m3.material.io/
- https://developer.android.com/guide/topics/ui/accessibility/apps
- https://developer.android.com/develop/ui/compose/accessibility/api-defaults
- https://developer.android.com/develop/ui/views/theming/dynamic-colors
- https://developer.android.com/reference/com/google/android/material/color/DynamicColors
- https://github.com/material-foundation/material-color-utilities
- https://github.com/material-foundation/material-color-utilities/blob/main/dev_guide/creating_color_scheme.md
- https://learn.microsoft.com/uwp/api/windows.ui.viewmanagement.uisettings.getcolorvalue
- https://github.com/material-components/material-components-android/blob/1.14.0/docs/components/LoadingIndicator.md
- https://github.com/material-components/material-components-android/blob/1.14.0/lib/java/com/google/android/material/loadingindicator/LoadingIndicatorAnimatorDelegate.java
- https://github.com/google/material-design-icons
