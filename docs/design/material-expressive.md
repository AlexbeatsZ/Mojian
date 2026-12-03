# Material 3 Expressive experiment

Last verified: 2026-12-03. Branch: `codex/material-3-expressive`.
Status: revised interactive proposal awaiting user review. Preview first; no native build,
release or deployment is authorized by this design review.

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
- No extra app-brand/title row, pane headings, decorative folder footer, labeled bottom
  navigation, permanent tool captions, breadcrumb card or floating zoom card in the editor.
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

## Continuation boundary

This branch contains the earlier native Material experiment archived in its history, which
predates the production folder-library work. Those native changes do not match this revised
proposal and must not be shipped or merged as accepted editor behavior. The initial native
Android build had 14 lint errors; Windows tests were stopped at the user's preview-first request.
This revision changes the proposal only and does not build/install any client.

After review, reconcile native changes against the current production folder-library source,
preserve all later save/sync fixes and use a new Android version code. Re-read the relevant
workspace/input/storage design documents instead of copying another project's implementation
or assuming the old branch is current. Build, render and verify the accepted native design only
after the review direction is settled.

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
