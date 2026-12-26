# Native macOS client

## Scope and platform boundary

Native AppKit desktop client, source version 0.3.4 (installed 0.3.3), Apple Silicon arm64, deployment target macOS 13.
Reuse `MojianCore` JSON/geometry/InkPath/archive/output algorithms. Native menus, NSWindow,
NSToolbar, NSTableView, NSPopover/NSMenu and NSView event routing remain macOS-owned.
Do not use the simulator, Catalyst or old iOS output as a desktop deliverable.
The supplied `shared/branding/Mojian_macOS.icns` is packaged unchanged.

Desktop uses the portable document geometry and current shared 32-unit A4 spacing. It loads
the same `shared/page-backgrounds.json` resource as the other current clients.

## Canonical storage and workspace access

`CanonicalStore` uses v3 folder descriptors, title-named `.mojian` pages and page-owned assets.
`AppearanceBridge` derives a display copy without writing the display theme back. New pages
include canonical appearance and unknown JSON fields survive reading and saving. A missing
indexed page is an error. A corrupt file can read a valid `.previous`. Reads do not repair
source bytes, and a later write never rotates corrupt bytes over valid recovery.

First launch requires an explicit empty-folder create or existing-folder open. Mac-created
libraries are locally writable. An external v3 library opens for browsing unless the user has
explicitly activated two-way synchronization for that Mac copy. Keep the dedicated Mac copy,
and preserve its checkpoint, connection and device identity on upgrade. A formerly receive-only
configuration awaits confirmation in 0.3.3. See `macos-sync.md` for activation and refusal rules.
Ordinary read-only viewing leaves the library files untouched.

Writable libraries use an advisory OS lock. Safe relative paths and symlink checks protect
page and asset paths. Observed file changes refuse stale writes. A serial worker saves immutable
JSON snapshots with explicit generations. Close and navigation flush pending work, retaining
the current binding and dirty snapshot if saving fails. A completed old save cannot clear a
newer dirty document. Page writes increase revisions monotonically. Assets publish before the
page that references them. Folder mutations use a reversible local structure journal. Recover it
before incoming replay and repository binding. See `folder-library.md` for the format.

## Desktop chrome (0.2) and macOS adaptation

The AppKit window retains the original desktop palette and two independently collapsible navigation
panes. Ribbon tabs sit above the 50 pt icon-only ribbon (`#232323`). A 32 pt rail controls the
196 pt black folder pane and the 196 pt gray page pane beside the `#0A0A0A` workspace. Top-level
and nested folders share the color bar and disclosure arrow. Indentation shows nesting depth.
Pages show title, time/date and a muted `PDF` suffix. Selected folder rows use `#374048` with
lavender `#DAB2E9` text. Panes have no header titles.

Icons are generated mechanically from `android/app/src/main/res/drawable` by
`macos/tools/generate-icons.py` into `Resources/fluent-icons.json` (absolute M/L/C/Z, arcs converted,
group transforms applied, literal non-white colors kept). Do not substitute SF Symbols or redraw them.
Rerun the generator when Android vectors change.

macOS adaptations, modelled on how OneNote for Mac adapts the Windows client:

- Ribbon tabs `开始/插入/绘图/视图` sit in the unified title bar beside the traffic lights (an
  NSToolbar item), so no vertical space is spent on a separate tab row. There is no `文件` tab:
  file, export, print and library commands stay in the menu bar; device options are a Settings
  window (⌘,) instead of Backstage.
- Tool flyouts are transient NSPopovers; the add menus, background/paper/zoom dropdowns and pane
  context menus are native NSMenus; prompts and confirmations are window sheets.
- Mouse/trackpad routing follows OneNote for Mac: the Draw tab's pointer (`cursor`) returns the
  mouse to direct selection; choosing any tool preset makes the mouse use that tool. A tablet always
  uses the active preset. The choice is persisted per device. Windows keeps its own mouse contract.
- `整页视图` (⌘⇧F) hides tabs/ribbon/rail and panes, keeping transient floating pane buttons; native
  full screen (⌃⌘F) is separate.
- Deletion first records the paths in the local structure transaction. The operation takes
  effect at the journal's commit point. Committed staged files are eligible for Trash cleanup,
  with recovery retained when cleanup cannot finish safely.

Ribbon content is limited to commands that work on macOS: clipboard, font size/bold/italic/
underline/strikethrough/alignment on selected text boxes, text and image insertion, Undo/Redo,
pointer, add-only tool presets (lasso, eraser, highlighters, pens, shape, hand), background format,
clear page, full page, zoom lock/presets/in/out/100%/page width, baseline, paper size, title
visibility and the global dark mode. Presets follow the two-click contract; a click that dismissed a
transient popover must not reopen it. Presets, pane visibility, expansion and mouse routing are
device-local preferences and never rewrite canonical files. Folder-name clicks select the browse
target independently of the canvas. Disclosure arrows only change expansion. The page pane can
show direct or recursive pages. Its basic actions open, export to PDF and print. Folder context
menus and the File menu export the selected subtree as `.mjn`. Writable libraries additionally
offer create, rename, delete, cut, copy, paste and explicit move/copy destinations for folders
and pages, plus folder merge. An explicit row target takes precedence over the selected folder.
Folder moves may cross top-level folders while retaining stable IDs and page-owned assets.

## Native interaction and rendering

Native mouse selects/marquee by default; explicit mouse writing enables the pen tools. Tablet
point events carry pressure/tilt. Option/middle/Hand drag pans the paper directly (dragging down
reveals upper content); `scrollWheel` applies AppKit `scrollingDeltaX/Y` additively in flipped
coordinates (scaling line-based discrete mouse wheel deltas and supporting `Shift` horizontal
scroll) so wheel and two-finger downward scrolling follow system scroll direction (camera-down
when Natural Scrolling is off); pinch and Command-scroll anchor zoom (wheel up zooms in). Selection uses the existing body-first eight handles and ratio-preserving corners.
Temporary right lasso and Escape cancellation do not change the active tool. Native NSTextView
editor supports input methods and multiline text; text responders retain ordinary editing shortcuts.

Renderer binds/caches scene order, ink paths and bounds once on content binding; viewport frames
cull by visible rectangles and never serialize data. Shared nonzero/F0 fill and legacy opaque pen
rules apply. Paper patterns remain below images/PDF/ink. Legacy imported pages include negative
content extent without moving source geometry. Fixed PDFs retain MediaBox bounds. Screenshot
background recoloring/complete source color adaptation remains an explicit gap.

## Output and limitations

Editable archive import stages validation in a disposable folder before publishing a coexisting
top-level folder with remapped IDs. Export maps the chosen subtree into the existing exchange
manifest and retains canonical native page content and assets. Native PDF output renders physical sheets;
A4 uses current 32-unit gaps, boundless/legacy output includes negative coordinates. System printing
uses PDFKit. Full export scopes/ranges, layer UI, split slots, advanced rich
text/table/attachment/PDF authoring and physical stylus validation remain parity work.

## Read-only external page rendering

The signed application binary accepts `--export-page-pdf <absolute .mojian path>`;
it emits the PDF bytes on stdout and reports failures on stderr. It resolves the
exact canonical library page in read-only mode, including page-owned images and
PDF backgrounds, with the same MacRenderer/ExportPlan as the editor. It does not
open windows, change settings, save pages, or connect to synchronization. Consumers
must enforce their own file access permissions before invoking it. Physical output
sheets use the existing PDF pagination rules.

## Verification

Storage/session regressions and the portable Swift core suite must pass. Native bundle acceptance
runs `Mojian.app/Contents/MacOS/Mojian --smoke-test /tmp/.agents/<new-folder>` only against generated
notes. It dispatches real NSEvent mouse messages through NSWindow, checks Undo/Redo, disk readback,
view-only byte invariance, PDF output, and captures the actual native view tree. This is a scripted
native fixture, not manual physical mouse/pen acceptance or live-library sync adoption.
Current results are recorded in the monthly log after execution.
