# Insert Objects and Export Containers

Last verified: 2026-11-08

Old Notein/OneNote pages additionally use the read-only paper/image/ink contrast compatibility
in `imported-page-presentation.md`. Original files and persisted inversion flags remain unchanged;
output/print image choices must use the effective display state rather than the flag alone.

Read this document before changing insert commands, embedded assets, note links, sticker presets,
spreadsheet/PDF previews, or export formats.

## Scope

The Insert ribbon implements tables, file attachments, PDF printouts, spreadsheet previews,
multi-image insertion, stickers, and links to another note. `插入空间` remains owned by the Draw
ribbon. `屏幕剪辑` and `页面模板` are intentionally omitted.

## Selection clipboard

- Both clients expose `复制（原格式）`, `复制为 SVG`, and `复制为 PNG` in the Home copy
  dropdown and selection/object context menus. The ordinary copy button and `Ctrl+C` use native
  editable content. Native text editing continues to copy the selected characters normally.
- Native selection copy captures independent strokes, rich text, tags, inserted objects, and their
  asset bytes. Paste creates new identities and page-owned assets, preserving point pressure, time,
  tilt, brush parameters, vector contours, and relative placement. Windows source-scene selection
  preserves interleaving in a new visible paste layer; Android generated shapes get new persisted IDs.
- A private OS clipboard marker identifies the current in-process native snapshot. It contains no
  public text/image fallback and is intended only for the current Mojian client session. An external
  clipboard change or SVG/PNG copy invalidates that snapshot for paste. Restart/cross-device clipboard
  transfer is not a native interchange mechanism; `.mjn` remains the durable interchange format.
- Windows pairs the private marker with the Win32 clipboard sequence number from the successful
  copy. Custom OLE payloads were observed returning empty streams instead of their original string
  or byte data, so native ownership must not depend on managed deserialization. An external copy
  or clipboard-history restoration changes the generation and cannot revive an old native snapshot.
  Android continues to compare its private token.
- Paste checks current native ownership before system image/text content, through the same route
  for `Ctrl+V`, Home, and context menus. It never falls back to an older native/image-object snapshot
  after a new external clipboard value replaced it.
- Native selection and system-image paste use the current insertion caret in the destination
  canvas. The copied selection's top-left aligns to that document point, translating X/Y independently
  while retaining all internal offsets and native vector transforms. Capture the anchor before
  removing a blank temporary editor or transferring focus to the ribbon/menu. A remembered caret
  is local to the current page; with no caret, use a visible viewport insertion point. Never add a
  constant offset to the source coordinates. Repeated paste follows the same current caret.
  The explicit Duplicate command keeps its separate 24-unit offset behavior.
- Ctrl direct-selection movement has a display-only original-position preview and commits only
  on pointer release; see `input-gestures.md`. It does not modify the OS clipboard.
- SVG/PNG contain only the chosen content on a transparent cropped surface, without paper patterns,
  selection frames, hover marks, or a viewport screenshot. They preserve current displayed content
  colors, image inversion and opacity; the independent print conversion is not applied. PNG renders
  at up to 2x document resolution, bounded to 8192 pixels per
  side and 16 million pixels. SVG ink/shape paths use actual native contours with no resolution cap.
  Windows also writes glyph/vector geometry and embeds actual images. Android embeds the selected
  inserted-content and tag/rich-text layers as PNGs around the native ink paths; it does not rasterize ink.
- Windows writes `image/svg+xml` plus UTF-8 text for SVG, and standard PNG/bitmap clipboard formats
  for PNG. Android shares MIME-typed read-only FileProvider URIs under `cache/clipboard/`, retaining
  the active export until the next successful export. External SVG paste depends on the receiving
  app accepting SVG; PNG is the ordinary image option.
- `home:copy-svg` and `home:copy-png` are settings-owned shortcut actions, unbound by default.
  Existing `home:copy` remains `Ctrl+C`. Both new actions are also available in quick-toolbar settings.

## Object and asset boundary

- Every imported file is copied immediately into the application's private notebook asset store.
  A page object never depends on the picker URI remaining available.
- A file attachment is a compact link object backed by an embedded asset. Tapping it opens the
  embedded copy through a read-only `FileProvider` URI.
- On Windows and Android, a page link or page clipboard resolves its stable page ID across the
  open library. Folder addresses and folder clipboard resolve the stable folder ID across all top-level
  folders. A folder link selects the folder without rebinding the canvas. A page link opens that page.
  Existing addresses use the `mojian://open/notebook/<id>/section/<id>[/page/<id>]` shape, and both
  clients also parse `mojian://notebook/<id>/section/<id>[/page/<id>]`. The notebook component is
  a location hint. A page address's section component is also a hint to where the page used to live.
  Android handles URI activation through its manifest. Windows accepts the URI as a launch
  argument and forwards it to the open editor in a running instance. Windows shell activation
  requires a separate protocol registration.
- A PDF printout keeps the original PDF asset and creates one PNG-backed image object per rendered
  page. It therefore behaves like a batch image insertion while preserving the source PDF in the
  private package.
- PDF import from the gray page-pane `+` is a different operation from an Insert-ribbon printout.
  It creates exactly one `NotePage` for the entire PDF, titled with the filename without `.pdf`.
  All physical PDF pages are immutable background objects stacked vertically, left-aligned at
  their original document dimensions, with no inter-sheet gap. The note width is the widest
  source page and its height is the sum of all source-page heights. Normal insert objects, ink,
  text and tags remain editable above these backgrounds; source pages cannot be moved/deleted
  as ordinary objects. Only one original PDF is copied into this note's own asset directory.
- Both import entries use the PDF display policy (original / invert / ask), with the existing
  light-theme policy. One answer applies to the entire document and persists on every background's
  `ViewInverted` / `viewInverted`; source PDF and preview PNG bytes are never inverted in storage.
  Android's page-pane import previously skipped this policy; 0.7.28 connects it.
- The existing canonical v2 format carries the continuous note's total dimensions and each
  background's own coordinates, size, source asset and source page number. No schema migration
  or automatic consolidation of older split imports occurs. Singular PDF metadata describes
  the first sheet; physical export uses the ordered immutable PDF backgrounds when there are
  multiple sheets, retaining their individual page sizes and annotation offsets.
- Both clients prepare the complete new page/assets before publishing a candidate library entry,
  leaving the previous selection/index unchanged if import or publication fails. Android renders
  one source page at a time and recycles each bitmap. Its local mutation epoch spans staging,
  index publication and cleanup, and a switched/destroyed workspace rejects stale completion.
- A spreadsheet keeps the original workbook and a bounded first-sheet cell preview. Tapping it
  delegates editing to an installed spreadsheet application. Spreadsheet previews and inserted
  tables automatically use dark cells/light text on the canvas and white cells/dark text in export;
  this is theme adaptation, not a user-selectable image filter.
- Normal images support batch import. Stickers use the same image object and asset pipeline;
  built-in presets are rendered into page-owned PNG assets, while user presets are first copied to
  the sticker library and then copied into the target page.
- After checking the matching native selection token, `开始 -> 粘贴` and `Ctrl+V` reuse the same normal-image pipeline when the system clipboard contains
  an image. Windows accepts clipboard bitmaps and copied image-file drop lists; Android accepts
  foreground-readable `ClipData` image URIs. The pasted image is copied immediately into page-owned
  assets, keeps its source aspect ratio, uses the configured normal-image display policy, persists,
  and remains independent of the clipboard after insertion.
- Image inversion is a view-only property chosen at import time. Its color transform follows the
  vault's `invert(...) hue-rotate(180deg)` method rather than a plain channel invert. The invert
  percentage is recalculated for this application's `#1b1b1b` paper: `invert(89.4118%)` maps source
  white exactly to RGB `27,27,27`, while the hue rotation restores color identity as far as this
  CSS-style transform permits. Options provide separate policies for normal images and PDF
  printouts; each offers `导入时询问`, `自动反色`, and `保持原图`, defaults to automatic inversion,
  and is visible only when the focused page has a dark background. Light-page insertion always
  keeps original pixels and never asks, regardless of the saved dark-page policy. Ask mode applies
  one answer to the selected image batch or entire PDF. The one-time policy upgrade changes old
  `Ask` defaults to `Invert`, preserves `Original`, and then honors later explicit `Ask` choices.
  The original source bytes are retained in workspace/package assets; visual exports and package
  previews preserve the current image display flag. Image menus expose checked `反色` in either
  page theme; toggling it persists the flag and never modifies the original asset.
- Tables are page objects with an explicit row/column count and cell strings. The size picker adds
  a table and tapping that table opens its cell editor.
- On Android and Windows, one ordinary finger/primary-mouse click selects any non-background
  inserted object, including an image, PDF printout, sticker, table, attachment, spreadsheet, or
  note link. Only an already selected object can be dragged by its body or resized from eight compact
  square handles on the shared light dotted frame. Handles use a maximum 24 dp touch radius
  (12 px/dp for mouse). Inside the content bounds, the body inset is capped at a quarter of each
  dimension, leaving at least the central half of both dimensions available for body movement
  even on a tiny or narrow image. This body target takes priority over invisible handle targets.
  Corner handles preserve the starting aspect ratio around the opposite corner; edge handles
  change only their corresponding axis. Holding reaches the context menu before release.
  Immutable PDF page-background objects never participate in this direct selection path.
- Overlapping handle hit regions resolve to the nearest handle, not the first handle in drawing
  order. Body move and resize commit only after platform touch slop. Canvas pan/pinch keeps the
  object selected; a confirmed single tap elsewhere is the sole deselection gesture.
- Resize uses pointer displacement from the original down position, applied to the original
  content handle. It does not snap content to an off-center hit or Android's padded frame.
  Corner displacement projects onto the starting diagonal; crossing the fixed anchor clamps
  without flipping. The frame minimum is 24 screen units, capped by the starting shorter side
  so an already smaller image does not jump larger. Clamp once at the shared frame, never
  independently at each image's width/height, which would distort small items in a mixed selection.
- The stylus lasso's rectangle/freeform variants and the direct-input rectangular marquee select
  every non-background inserted object whose complete document bounds are contained by the completed
  region; partial overlap is not enough. Images can therefore join ink, tags, and text
  boxes in one shared move/scale/delete selection; immutable PDF page backgrounds remain excluded.
- Image context commands are app-owned and include cut/copy/paste, save-as, a page-link action,
  four stacking operations (`上移一层`, `置于顶层`, `下移一层`, `置于底层`), clockwise/counterclockwise
  90-degree rotation, horizontal/vertical flip, restore original pixel size, and set-as-background.
  Order and rotation are right-side submenus; unavailable link/move commands remain visibly
  disabled instead of silently disappearing. Rotation quarter-turns, both flip flags, size, position,
  and background state are persisted in page JSON with backward-compatible defaults.
- Windows mirrors this object contract with ordinary-click selection, the same dotted eight-handle
  frame, mixed pen-lasso/direct-marquee containment selection, pointer-positioned dark context menus, asset-aware
  clipboard copies, persisted image transforms, and immutable PDF page backgrounds. The platform's
  light menu template and icon gutter are not used.
- Windows `.mjn` output serializes PDF page view settings as Android `PaperSize.PDF`, includes the
  source asset/document, page number/count, source point dimensions, and custom document dimensions
  in the manifest, and writes image objects with Android's `PDF_PAGE`, background, rotation, and flip
  fields. Do not substitute the desktop-only `PdfPrintout` enum name into the shared container.

## Direct image cropping

- On both clients, `裁剪` enters a canvas mode for one editable image, PDF printout or sticker.
  The existing eight-handle frame initially encloses the whole currently visible image, without
  Android's normal selection padding. There is no crop dialog, confirm/reset button or toolbar.
- Drag any edge or corner inward to trim that part of the image. Corners change both axes freely;
  they do not perform aspect-preserving object scaling. Dragging outward clamps at the starting
  bounds. The retained image pixels keep their document position and scale.
- A drag clips only the screen preview. The canonical object, exports and outgoing save snapshots
  retain the last committed crop until normal pointer release. One release commits one edit,
  saves through the existing page owner and adds one Ctrl+Z undo step. Unchanged drags add none.
  Mouse, single-finger and pen use the same crop geometry; pan/pinch takeover or capture loss
  discards the pending preview. Click away or press Escape to leave crop mode.
- `cropLeft`, `cropTop`, `cropRight`, `cropBottom` are normalized original-source bounds before
  clockwise quarter-turn rotation and display-axis flips. Missing/invalid bounds mean the full
  source. Windows canonical JSON, Android shared/private JSON, native clipboard and `.mjn` retain
  the same fields. Neither client rewrites or replaces the original image/PDF asset.
- Screen, PNG/SVG copies and PDF/print all crop through the existing image renderer, before image
  rotation/flipping. `还原原始大小` uses the cropped source's pixel dimensions; it does not undo the
  crop. `另存为` continues to save the original embedded file. Immutable page backgrounds and
  non-image objects remain ineligible.
- Windows uses its existing page snapshot undo. Android's ink undo owner keeps one chronological
  reversible stream for authored strokes and crop edits, including Ctrl+Z/redo and pen bindings.
  Crop restoration finds the current stable image identity and retains later non-crop properties;
  page rebind clears history, as it already did for ink.
- Windows native tests exercise the real direct-pointer crop path, cancellation, one-step undo/
  redo, canonical save/reload, 16 rotation/flip combinations, actual PNG/SVG pixels and a PDF
  rendered by the independent Windows PDF reader. Android JVM tests cover metadata/geometry/
  history; native gesture/pixel/reload instrumentation is compiled separately. Compilation does
  not establish physical Android gesture acceptance.

## Placement and persistence

Inserted objects use document coordinates and flow downward from the first visible insertion
position. A batch preserves picker order. Insert-space operations shift objects whose top edge is
at or below the insertion baseline.

Page object JSON lives under `files/notebooks/<notebook-id>/pages/<page-id>.json`. Assets live under
`files/notebooks/<notebook-id>/assets/<page-id>/`. Mutations are persisted immediately. This store
is product-owned and is not Notein's proprietary backup format.

## Export

### Layered PDF

Physical output follows `docs/design/export-and-print.md`: current mixed-content bounds are
paginated into fixed paper sizes independently of saved boundless size and viewport. Automatic
paper preserves imported PDF MediaBoxes; A4 continuous notes output separate sheets and omit
historically grown trailing blank paper by default. Export, printing and physical page ranges
share the same planner.

Visual export preserves the current page appearance: paper color, ink/text colors, patterns and
image inversion. It never applies print-only appearance settings. The 2026-10-08 user correction
explicitly requires **vector output**.

Printing and print preview own `OutputAppearance`, separately from export. A dark page's white
and logical near-white ink/text become black; intentional red/blue/other colors remain unchanged.
Only exact white and the product's `#EFEFEF` / `#F4F4F4` logical whites are mapped, preserving
other neutral gray shades and opacity. Neutral black paper (`0..32` RGB) becomes white; intentional
colored paper retains its color. Light pages retain their colors and do not show dark-mode
conversion/image-inversion controls. System printing includes Windows PDF printers and Android's
native Save as PDF route.

Each dark-page image has a print-only checkbox that toggles its displayed inversion. Already
inverted images are checked by default, recovering the original pixels when printed; unchecking
retains their current displayed filter. A previously original image can be checked to invert it.
The renderer resolves this as `ViewInverted XOR chosenForPrint`, using retained source pixels,
not applying the approximate color filter twice. Image IDs and owning page/theme are kept per page
so a section/notebook output cannot apply the focused page's appearance to other pages.

Printing also offers `隐藏背景格式`, default unchecked, in both page themes. It removes only
rule lines, margin rules, grids and dots from that print/preview; page color, image/PDF backgrounds
and notes remain. Export ignores this setting, and no output action mutates the source page's
background format, image flag, ink color, live editor, or assets. Selection SVG/PNG copies likewise
use the displayed appearance.

Windows now records `DrawingGroup` export scenes and writes filled native ink contours, shape
outlines, paper patterns, and glyph outlines as PDF path operators. Cubic/quadratic curves are
preserved; elliptical arcs are converted to cubic segments, rather than flattened into a page
bitmap. Group transforms, clipping and uniform opacity are retained. Actual inserted images remain
image XObjects with their own source pixels and soft masks. The handwriting and text layer must
never become a screenshot, regardless of viewport/zoom or page dimensions. Unsupported drawing or
brush types fail explicitly instead of silently rasterizing the page. Glyph outlines retain the
font's appearance but are not searchable/OCR text. The old bitmap writer remains only for legacy
fixtures, while `.mjn` PNG previews remain intentional snapshots.

Ordinary Windows pages retain the `页面背景`, `插入内容`, and `墨迹与文字` Optional Content Groups.
Imported scenes with source-layer interleaving use one vector composite group in canonical source
order; separating all images below all ink would incorrectly expose covered source strokes.
The Windows writer uses valid `/OC /OC0 BDC` syntax, UTF-16BE layer names and invariant PDF numbers.
The earlier bitmap writer's invalid one-operand BDC was a separate file-syntax defect, not the
cause of the user's reported low-resolution appearance. A correct canvas bitmap is insufficient
proof: inspect and render the actual final PDF with an independent interpreter.

Android now uses native `PdfDocument` and draws AndroidX Ink 1.0.0 `PartitionedMesh` boundary
outlines with `Canvas.drawPath`, rather than exporting GPU ink or a bitmap screenshot. Paper,
tags, native text layouts and inserted-object geometry are recorded on the PDF canvas. Text colors,
including foreground spans, are preserved for export and converted only for dark-page printing on
a copied layout, without mutating live editors. Bitmap assets remain native images. This native Android format has no
Optional Content Group toggle; preserving vector ink takes priority over the former raster-layer
format. Native page dimensions are integer PDF points, so fractional source PDF dimensions are
rounded to the nearest point on this client. Both clients keep document coordinates independent
of viewport position and scale. Physical export and printing now follow `export-and-print.md`:
A4 sheets and boundless content are paginated into real output pages through the product entry points.

PDF printout backgrounds are still drawn from the existing original-source raster renderer; the
new guarantee covers authored/imported ink paths, text/glyphs and native geometry, not a claim that
embedded source-PDF pages have been copied as original PDF operators. Original PDF/image assets
remain preserved in `.mjn` and the workspace.

The user's `Chemistry / Chemical Kinetics / 作业 1`, edited at 09:09 on 2026-10-08 (SGT), was
re-exported after rejecting the first raster result. The final two-A4-page vector PDF retains all
1,110 strokes / 26,821 points and omits the trailing blank third sheet in this one-off delivery.
Independent PDF parsing finds zero image XObjects on both pages; ordinary and 600-DPI detail
renders were visually checked with no interpreter errors. The native source workspace is unchanged.
Windows 132/132 tests include independent PDF rendering of vector ink/glyphs, transparency, image
orientation and light-theme color adaptation. Android's existing 134 unit tests and build/lint pass (0 errors, 110 warnings); the new native vector integration test is built separately, not run against the sole installed
session-bound tablet product. Tablet runtime acceptance remains pending.

### Private notebook package

The `.mjn` format is a ZIP container owned by this project. It contains `manifest.json`, page JSON,
all embedded page assets, and rendered layer snapshots for the currently open page. The manifest
records format/version and notebook hierarchy. Future importers must reject unsupported major
versions rather than guessing.

PDF is for visual sharing and cannot expose embedded attachments for download. `.mjn` is the
portable editable/archive boundary that carries those original files.

For a PDF-backed notebook page, export uses the imported page's original PDF point dimensions for
the output MediaBox rather than the current screen or split-pane pixel size. The rendered source
page remains in `插入内容`, while annotations remain in `墨迹与文字`; export retains its current
image inversion. This preserves writing-over-PDF behavior without flattening the source and annotations
into one inseparable raster layer.

## UI contract

The Insert ribbon follows the existing compact dark desktop rhythm. Each command is a Fluent-style
line icon with no visible name or explanatory copy; the screenshot-reference semantics are table,
attachment, PDF printout, spreadsheet, image, sticker, and link. Image and sticker are adjacent.
Accessibility descriptions remain invisible, and mouse/stylus hover uses an app-owned delayed
tooltip with a `#3A3A3A` background and white text instead of the platform light tooltip. Dialogs
use the same dark surfaces, 2--3 dp corners, thin borders, and restrained purple accent.
All object context menus and command drop-downs use the shared app-owned command surface with Fluent
icons; Android/OEM popup styling is not accepted for these interaction surfaces.

## Offline rendered text boxes (2026-12-06)

The user approved Markdown headings/lists/tables/code, LaTeX math and chemistry, and Mermaid. A focused native text
box shows the original source; focus loss renders once. The source remains in existing canonical text fields and
continues through save/undo/copy/sync. Existing rich text and imported metadata are preserved. Shale plugins,
JavaScript execution, vault lookups and cross-file references are outside scope. Reusing another project's renderer
requires rereading/reviewing Mojian's design documents rather than copying its plugin or persistence assumptions.

`tools/text-renderer` pins markdown-it, KaTeX+mhchem, Mermaid, highlight.js, DOMPurify and html2canvas; the reproducible
build emits one self-contained offline HTML asset plus license notices under `shared/text-renderer`. Both clients
embed that exact asset. Markdown HTML is disabled, diagram SVG is sanitized, external images display their alt text,
and the renderer cannot access notes or initiate network requests. Native platform views expose only the render
result callback, with no file or application scripting bridge.

One renderer queue per process bounds WebView costs (Android24MiB, Windows64MiB preview cache). Transparent previews cache only display output; no rendered
bitmap becomes note content. Android rejects stale source/theme/width callbacks. Limits: source100k characters,
width2048 CSS px, height8192 CSS px, 16 million output pixels; over-limit output fails visibly. Markdown previews
are rasterized, including in print/PDF, while handwriting keeps its existing vector path. Native preview failures
retain readable source. Renderer changes must run browser light/dark/diagram-label/security checks plus native
source→preview→source and output integration checks on disposable fixtures, never instrumentation over real notes.
