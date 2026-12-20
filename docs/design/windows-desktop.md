# 墨笺 Windows Desktop Product Contract

Last verified: 2026-12-11 for workspace and folder navigation

Read this document before changing `Notein-win` storage, navigation, canvas input, desktop chrome,
import/export, or release packaging.

Geometric strokes, the explicit Shapes tool, and pen hold-to-straighten follow
`shapes-and-straightening.md`; shape rendering must bypass fountain-pen smoothing.

## Product boundary

This is the Windows edition of our own Android application, `墨笺` (`com.meta.inklab`, Android
v0.5.0). It is not a Notein Windows client and does not depend on Notein backup compatibility. Both
platforms own the same product concepts: recursively nested folders, pages, view
settings, inserted objects/assets, logical ink colors, and the `mojian-notebook` / `mojian-section`
`.mjn` exchange boundary. Notein remains only a clean-room handwriting and interaction reference.

The desktop product includes folders, pages, ink, text, tags, inserted assets, export and restart
persistence. A successful build or a static OneNote-like window is not acceptance.

## Workspace and persistence

The user selects a local folder library in canonical v3. Folder and page names are file-system
names. Descriptors and page headers carry their stable IDs and order keys. Page-owned assets
stay at `.mojian/assets/<page-id>/` on rename or move. See `folder-library.md` and `native-sync.md`
for transactions, recovery, native synchronization and empty-library handling.

Document snapshots are autosaved by the serial background writer. Navigation and closing flush
pending edits. Failed closing keeps the window open. Same-page split slots share the canonical
document. Read `writing-performance-and-durability.md` before changing these paths.

## Desktop information architecture

- The persistent left rail sits below the ribbon. 文件 opens the left tree beside the rail and 设置 opens Backstage.
  `workspace-ui.md` owns selection, expansion, management menus and creation destinations.
- Each split slot retains its own selected folder and bound page. Clicking a folder leaves both
  canvases alone. Leaving split view keeps the right slot.
- `开始`, `插入`, `绘图` and `视图` retain separate ribbon panels. Full-page replaces the rail and ribbon
  with floating 文件 at top left, quick tools at top center and exit at top right. The 34 px canvas actions preserve the Android 24 × 24 icon viewport
  without clipping its geometry.
- File-tree and rail controls in the native caption region opt into hit testing with
  `WindowChrome.IsHitTestVisibleInChrome` and stay clear of the app-drawn caption buttons.
- The Settings rail opens Backstage with workspace, export, print, sync and options. Its 160 px
  navigation column keeps the Chinese command labels readable. The shortcut panel follows ribbon
  order and lists immediate leaf actions.

## Visual system

Port the current Android `墨笺` interface rather than designing a Windows-only skin. Preserve its
layout, compact icon-only ribbon, 34 DIP rail, 196 DIP tree, small radii, and exact core
palette from `MainActivity`: title `#141414`, ribbon `#111111`, toolbar `#232323`, section navigation
`#0F0F0F`, page list `#2A2A2A`, workspace `#0A0A0A`, border `#3D3D3D`, selected lavender-gray
`#374048`, accent `#DAB2E9`, primary text `#F4F4F4`, and secondary text `#B9B9B9`.

Windows adaptations are limited to native title-bar behavior, keyboard focus, mouse hover/context
menus, scrollbars, pointer cursors, and accessibility. These adaptations must not reorder the
Android product's navigation or replace its established visual language.

### Caption buttons

DWM-owned caption buttons (`UseAeroCaptionButtons=True` with a 34 px glass frame) still answered
`WM_NCHITTEST`, but on this Windows 11 host they were invisible: the opaque WPF top row is composited
over them. The window therefore draws its own minimize/maximize/close buttons in the 34 px top row:

- `WindowChrome` uses `UseAeroCaptionButtons=False` and `GlassFrameThickness=0,0,0,1`; no DWM
  caption region remains to intercept clicks behind the app buttons, while the frame keeps its shadow.
- `CaptionButtons` is one root-level 3 x 46 x 34 px overlay at the top-right, so it is present in
  the normal ribbon row and Backstage. Full-page hides it to leave the exit button reachable. Glyphs are the OS caption codepoints from `Segoe Fluent Icons` / `Segoe MDL2 Assets`
  (`E921`, `E922`/`E923`, `E8BB`); close hover is `#C42B1C`.
- The maximize button returns `HTMAXBUTTON` from a `WM_NCHITTEST` hook so Windows 11 Snap Layouts
  appear on hover. Because Windows then routes that button as non-client input, the same hook owns its
  hover/pressed visuals and toggles on `WM_NCLBUTTONUP` after a matching `WM_NCLBUTTONDOWN`.
  Minimize and close stay ordinary `HTCLIENT` WPF buttons.
- A maximized `WindowChrome` client overhangs the monitor by the sizing frame plus padded border.
  `RootLayout` is inset by `SM_CXSIZEFRAME/SM_CYSIZEFRAME + SM_CXPADDEDBORDER` for the window DPI
  whenever the state or DPI changes, so the top row and caption buttons stay on screen.
- `UiRenderTests` checks position, rasterized glyphs and `HTMAXBUTTON`/`HTCLIENT` hit testing in
  normal and Backstage modes, and checks the floating actions in full-page mode.

The Page/PDF creation window is an opaque WPF window with layout rounding, device-pixel snapping,
Display text formatting, and ClearType text. Do not restore `AllowsTransparency` or a window-level
blurred shadow: a layered transparent window disables subpixel text rendering and makes the complete
dialog appear soft at desktop DPI scaling.

Icon resources are generated mechanically from `android/app/src/main/res/drawable` rather than
redrawn from memory. Every source path keeps its full geometry; literal per-path colors remain a
multi-layer `DrawingImage`, while tintable single-color assets continue to inherit the WPF control
foreground. ADB screenshots of the installed Android build are the visual comparison baseline.

## Canvas and input

Boundless page growth and content-cropped PDF export follow `docs/design/boundless-canvas.md`.
Persisted dimensions are independent of A4/PDF dimensions and only grow right/down from origin;
viewport navigation never grows boundless paper.

The normative device/state mapping is `docs/design/input-gestures.md`; this section records only
Windows-specific realization. Pen Hand/Lasso never changes mouse-left or touch-single semantics.

- Interactive rendering caches each stroke's document-space bounds, culls strokes and inserted
  objects outside the visible viewport, and draws only visible A4 sheets. The complete document is
  still used for export. A point mutation must invalidate its stroke's cached bounds.
- Completed authored strokes also retain frozen document-space drawings; hovering updates a
  separate pen-feedback visual, without invalidating the document. New strokes use append undo
  entries rather than serializing the whole page at pen-down. Complex edits retain snapshots.
- Fountain strokes fill one pressure-sized vector outline rather than thousands of individually
  stroked segments. Ordinary wet ink has its own visual, so each sample reuses the completed
  scene; imported layers or tags keep their canonical painter order. Render-performance evidence
  must include rasterization and low-zoom visibility, not only command-recording CPU time.
- Viewport pan/zoom stays local in `settings.json` per notebook/page; it does not rewrite page
  JSON, increment content revisions or grow A4 sheets. Legacy serialized viewport values remain
  preserved for compatibility. Navigation and shutdown flush pending content and local settings;
  clean pages and unchanged libraries are not rewritten. Content mutations retain the debounced
  atomic page save.
- Page documents are saved as compact UTF-8 JSON. This preserves the shared schema while avoiding
  indentation overhead on imported pages containing hundreds of thousands of input points.

- Persist all completed ink in document coordinates with position, elapsed time, normalized pressure,
  tilt, tool type, logical color, width, opacity, and brush profile version.
- `开始 -> 粘贴` and `Ctrl+V` first recognize the current private native selection clipboard token,
  preserving editable strokes, text, tags and asset-owned objects. Otherwise they recognize a system clipboard bitmap or copied image-file list and
  insert it through the normal page-owned image/asset pipeline. Pasted images keep their aspect ratio,
  follow the normal image display policy, and remain available after the clipboard changes. Plain text
  continues to target an active text editor. An external clipboard change invalidates older native
  snapshots. Ordinary Copy/Ctrl+C use native content; the copy dropdown and content menus additionally
  expose SVG and PNG exports with unbound configurable shortcuts. See `insert-and-export.md`.
- A4 pages are a continuous stack. Completed content grows the persisted sheet count before
  reaching the final sheet bottom. Browsing does not append sheets or create sync changes.
  Page gaps remain workspace-colored and are never covered by paper patterns; deleting content
  does not automatically remove existing sheets.
- WPF stylus input uses real `StylusPoint.PressureFactor`; promoted mouse events must not duplicate a
  stylus stroke. Only a real stylus authors/erases ink. Mouse and touch use direct content handling:
  click/tap selects, a second click/tap on selected text edits, dragging selected content transforms
  it, and every other primary drag creates a containment marquee even when it starts over an object.
- Wheel/pinch zoom anchors to the pointer/centroid. The shared range is 50-6400%, with additional
  1600/3200/6400% presets. `ViewportState` owns both the limits and the preset catalog; viewport
  restoration uses the same limits. Holding the middle
  button pans; holding Ctrl with middle drag continuously zooms.
  Ctrl-drag uses a fixed screen diagonal: down-right zooms in and up-left zooms out regardless of
  canvas center or starting quadrant, with the original contact point kept as the content anchor.
  A mouse or stylus side button remapped by its driver to middle button inherits this behavior.
  Holding middle is the only trigger required: moving the stylus while it is still in-air immediately
  pans. Pressing Ctrl while middle remains held immediately switches that same in-air movement to
  diagonal zoom; releasing Ctrl returns to pan without another middle click. No nib contact or second
  click is required.
  On this Windows Ink device the promoted mouse-compatible coordinates are the sole driver for that
  in-air navigation. After nib contact, the high-resolution stylus stream takes over and consumes only
  its newest coalesced sample; the mouse-compatible copy is then ignored so it cannot execute the
  motion twice. The same coordinates continue to refresh the nib position. Stylus Hand follows the
  same direction rule. Zoom lock blocks gesture scaling only.
- Middle-button navigation spring-loads the same Hand state exposed by the toolbar, including its
  cursor and selected frame, and restores the previous drawing/insert-space state on release. Its
  persisted 25–300% sensitivity scales pan deltas only; Ctrl-middle diagonal zoom keeps its fixed rule.
- Pen Hand shows a hand cursor only while a real stylus is in range and makes that stylus pan.
  A real stylus in range uses a small screen-space nib dot for pen/highlighter authoring; ordinary
  mouse movement keeps its arrow and left-button content behavior even while Pen Hand is selected.
- Mouse right-button movement beyond the system drag threshold is a temporary freeform lasso. A
  stylus side button mapped to right-click uses no movement threshold: release inside the Windows
  system double-click time is always a context click, independent of contact jitter. Nib contact
  displays the temporary lasso path immediately; an in-window release discards that preview without
  changing selection, while holding beyond the time window makes the same path committable. An in-air
  side-button click opens the same context menu, but cannot start a lasso without nib contact. A
  completed lasso never also opens a menu. Stylus menus are deferred until the driver's promoted
  mouse stream drains so the same click cannot immediately dismiss them. Native text-editor
  right-click remains native.
  If an app-owned context menu is already open, the next barrel/right down closes it and rearms the
  same timed gesture so holding can transition directly into lasso instead of being consumed by the
  popup.
  Middle-button down also closes an app-owned context menu and immediately resumes the normal
  middle-pan or Ctrl+middle-zoom route.
  Driver-promoted right-click events may omit their stylus association, so recent stylus hover and
  barrel-button state are part of source classification; an in-air stylus-down never authors ink.
  The barrel-button state used after classification is edge-latched from WPF button down/up events;
  do not poll `StylusButtonState` on a later pen contact because this device can retain the released
  button as `Down` and incorrectly start another lasso.
  The temporary path exists only while right/barrel is physically held. Raw barrel release, promoted
  right release, lost mouse/stylus capture, focus loss, document change, and tool change share one
  idempotent cleanup path that clears the lasso overlay before releasing WPF capture.
- Pen/highlighter contact inside the current mixed-selection frame drags that selection instead of
  authoring ink. Contact outside the frame clears the selection and writes normally.
- Insert Space is the explicit exception: one-finger touch, real-stylus or primary-mouse/touchpad
  drag shifts content, while stylus and mouse hover both show its dashed position preview. A mouse
  click that stays below the system drag threshold cancels the insertion and performs the ordinary
  direct tap (Select -> Edit).
- `Shift+wheel` and `WM_MOUSEHWHEEL` pan horizontally, and ordinary wheel pans vertically in camera direction (down/right reveals lower/right content); these are fixed gestures, not
  user-configurable shortcut entries. Two-finger touch manipulation defaults to camera direction (`TwoFingerPanFollowsCamera = true` in device-local `WorkspaceSettings`, toggleable under Backstage `选项 → 双指滑动方向` for touchscreens), while pen Hand and middle-button drag always manipulate the page directly. The old cursor/text-insertion mode does not exist. A blank
  primary click/tap creates an uncommitted caret; the first valid character commits it, while focus
  loss, another operation, or page navigation removes an empty temporary box without Undo.
  Empty/whitespace temporary text also owns no visible selection frame; the frame appears only after
  the first valid character and disappears again if committed text is cleared.
- Keyboard mappings are stored per workspace, categorized as `文件`, `开始`, `插入`, `绘图`, and `视图`,
  and resolve conflicts by removing the previous owner. Standard editing, undo/redo, search,
  full-page, delete-selection, and zoom defaults are provided. Outside native text editing,
  unmodified `Backspace` and `Delete` are reserved for deleting the current mixed selection.
- Pen rendering uses pressure and speed correction with start/end taper. Logical black remaps for dark
  paper without changing the stored color. The Windows wet layer never draws a visible extrapolated
  segment ahead of the pen-tip feedback dot.
- Whole-stroke eraser, pen freeform/rectangle lasso, direct-pointer rectangle marquee, mixed-content move, and eight-handle
  scaling (aspect-preserving corners and single-axis edges) are document operations and participate
  in autosave. Handle targets preserve an interior body-move region even for tiny selections; see
  `input-gestures.md`. The eraser removes ink
  and tags but never treats inserted objects as strokes; immutable PDF page backgrounds also survive
  clear-page operations.
- Pressure erasing is a spring-loaded use of the designated real eraser preset, not a second canvas
  implementation. The eraser alone owns the enable switch, 40–100% threshold, 50–500 ms dwell, and
  0.25–40 mm radius. Pen and highlighter may trigger it; Lasso and Hand may not. Toolbar selection,
  cursor radius, immediate activation erase, release restoration, persistence, and legacy migration
  must all use that same preset.
- Existing text, ink, tags, and non-background inserted objects remain directly selectable regardless
  of Pen tool state. Text follows Select -> Edit through ordinary clicks; canvas double-click is
  reserved. Right click selects the target and opens the same context surface as touch long press.
- Changing page or view state cannot leak content between pages.

## Insert and export

- Images, attachments, spreadsheets, stickers, PDF printouts, tables, and note links all use the
  page-owned asset/object model. Clicking an embedded file opens the copied asset, never the source.
  Image-like objects persist quarter-turn rotation, horizontal/vertical flip, stacking order, size,
  and background state. Cut/copy/paste reimports page-owned assets into the target page.
- The gray-pane `+` opens one dark Page/PDF dialog. Normal pages remember their last successful paper,
  baseline, and color without PDF imports overwriting that template. PDF page import uses the Windows
  PDF renderer, creates one immutable-background page per source page, retains the original PDF and
  rendered page asset, and preserves the source MediaBox dimensions in later layered export.
- PDF export preserves the current page appearance. Dark-page printing independently changes
  white ink to black and black paper to white, offers per-image inversion selection, and can hide
  paper patterns without changing saved page settings. Read `insert-and-export.md` for the shared
  output appearance contract. The private `.mjn` ZIP uses Android's existing manifest
  identifiers (`mojian-notebook` / `mojian-section`, version 1) and carries editable JSON and original
  assets. Export never substitutes for autosave.
- The PDF canvas keeps its PNG as an immediate placeholder only. When a PDF object retains its
  original source asset and page number, Windows asynchronously rerenders that vector source for the
  current zoom and monitor DPI in bounded 2048--4096 px buckets. Never stretch a single 144 DPI
  import preview across later zoom levels.

## Release acceptance

Release output is replaceable state, not an archive. Before publishing, remove every prior project-owned
release/candidate directory after confirming no delivered EXE is running. Publish only to
`mojian/artifacts/release`, then clean project-local `bin/obj`; do not retain parallel dated or
candidate copies. Reusable package caches and user workspace data are outside this cleanup boundary.

1. Start from an empty temporary workspace and create top-level folders, nested folders and pages.
2. Draw with mouse and stylus paths, add text/tag/table/image/attachment, navigate away and back.
3. Restart the release EXE and prove hierarchy, settings, content, assets, viewport, and appearance
   survived.
4. Exercise all ribbon tabs, the file tree in normal and full-page modes, split view, undo/redo,
   independent folder/page selection, directory commands and workspace switching.
5. Export a readable PDF and `.mjn`, then validate their structure.
6. `dotnet test`, Release build/publish, XAML binding-error capture, and a real window screenshot must
   pass before delivery.

### 2026-08-24 Android-parity regression acceptance

- Release tests pass 37/37, including lasso-shape persistence, eight-handle geometry, image transform
  JSON, PDF source MediaBox export, PDF-page template isolation/persistence, and Android-compatible
  PDF-page metadata/object serialization in `.mjn`.
- The self-contained `win-x64` Release EXE was exercised against an isolated workspace. Through the
  real window, a page was created, a sticker inserted, selected by rectangle lasso, moved using the
  shared frame, and recovered after a process restart with its asset and document coordinates intact.
- The real Release window exposed readable dark Page/PDF controls, the pointer-positioned object menu,
  and working rotation submenu without the platform-white icon gutter. The lasso remained Rectangle
  after restart. The acceptance workspace was removed and the application preference was restored to
  the user's original `%LOCALAPPDATA%\Mojian\Workspace`.

## Current-user installation (2026-12-06)

Run `tools/install-windows.ps1 -SourceExecutable <published Mojian.exe>` after confirming that
Mojian is closed normally. The installed executable is `%LOCALAPPDATA%\Programs\Mojian\Mojian.exe`;
the current user's Start Menu Programs contains `墨笺 Mojian.lnk` for search. No desktop shortcut is
created. Build/publish directories are delivery staging, not installed application locations.
Preferences, workspace and native-sync data remain at their existing paths. Only an explicitly
supplied obsolete Mojian executable may be removed with `-PreviousExecutable`.
