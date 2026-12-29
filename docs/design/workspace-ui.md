# Workspace Navigation and Drawing UI

Last verified: 2026-12-11

Read this document before changing folder/page navigation, drawing-tool configuration, or
the dark workspace chrome.

Android explicit folder opening/creation and first-run selection follow `android-folder-selection.md`.

## Current navigation and appearance (2026-12-20)

In normal mode the category row and ribbon span the window. A persistent left rail starts
immediately below them and runs to the bottom of the editor. It contains only 文件 and 设置.
文件 toggles the left file panel or returns from Settings with the page, tab, expansion and
scroll position intact. 设置 opens Backstage directly even with the panel closed.

The opaque 196 px/dp tree opens against the left edge of the canvas, immediately beside the
still-visible rail. It overlays the canvas with a thin inner border
and no visible scroll bar. Opening/closing it leaves the canvas dimensions and viewport unchanged.
The native tree, manual ordering, context menus and save/loading/conflict barriers remain the owners
of all file operations. Read `material-expressive.md` for the accepted continuation and Shale reuse
boundary.

The normal category row is 34 DIP on Windows and 48 dp on Android. The ribbon is 50 DIP/dp.
Entering full-page hides both rows, the left rail and the normal file panel. A floating 文件
button at upper left toggles the temporary panel. The configurable floating quick toolbar
stays visible at the top, and the exit button remains at upper right. The two corners belong
to the whole editor even in split view. The temporary panel opens at the left edge below the tools, with the rail still hidden. Leaving
full-page restores the regular layout and normal tree preference.

On Android, the four command ribbons, category tabs, rail, tree toolbar, corner
actions and both floating strips use independent touch targets at least 48 × 48 dp. The icon and selection
frame sizes stay compact. The floating quick toolbar moves below the upper-right actions on a
narrow page, using the active split pane's width when split view is on. The floating quick toolbar
and zoom strip scroll when their controls exceed the available width. Toolbar-originating touches
reach the controls during reading view and other canvas tools. Existing two-finger takeover still
cancels a toolbar touch when it becomes a canvas navigation gesture.

复用其他项目代码时须重新审查相关 `docs/design/`，不能直接复制。

Native-sync status is a compact canvas bottom-right overlay on both clients, rather than a
left-corner badge or a full-width Android row. Windows save errors stack above it. Browsing
does not publish note changes; see `native-sync.md` for local viewport persistence and polling.
The overlay is display-only (2026-11-07): touches and pen contact pass through to the canvas and
it opens nothing. Sync configuration is an explicit settings item (Android `选项 → 常规 → 同步`,
Windows Backstage); never reintroduce an overlay click/tooltip entry.

The shared Shapes tool, its seven primitives, and the hold-to-straighten toggle/delay live in the
drawing-tool flyout. Read `shapes-and-straightening.md` before modifying this tool or its parameters.

Boundless paper dimensions, content-only right/down growth, and smart-cropped PDF output follow
`docs/design/boundless-canvas.md`; viewport browsing never expands this paper mode.

Page rules, grids, dots, margin/divider lines, colors and A4 gaps use the single packaged
`shared/page-backgrounds.json` contract in 96-DPI document units. Read `page-backgrounds.md` before
changing these; Android display density must never change their position relative to ink.

## Product intent

墨笺 uses one recursively nestable directory hierarchy shared by Windows, Android and macOS. Folder and page names come from their on-disk names. See `folder-library.md` for structure,
manual ordering and identity. Native input, clipboard and system pickers retain their platform roles.

## Visual evidence and asset boundary

The user's local OneNote desktop window was observed through Windows window capture on 2026-08-22.
Only chrome and layout were used for comparison; note content was not copied into the project.

The observed dark theme uses:

- near-black title, tab, and notebook chrome rather than a full-width purple title bar;
- a dark-gray drawing ribbon and page list;
- small 2–3 dp corner radii, thin separators, muted selection blocks, and narrow section color bars;
- purple as a restrained accent rather than a dominant surface color;
- tool-specific flyouts opened from a pen/highlighter/eraser item.

The project includes only the regular 24 px vectors it actually uses from Microsoft's open-source
Fluent UI System Icons. They are MIT-licensed and recorded in `THIRD_PARTY_NOTICES.md`. Do not copy
the OneNote logo, brand illustrations, application screenshots, or proprietary Office assets.

## Navigation contract

- Each folder level can hold pages and subfolders directly. A top-level folder uses the same row
  and management concepts as a nested one. The library root is a container for top-level folders.
  Internal direct-page adapters stay hidden.
- Clicking a folder name selects that folder without loading its first page. The current canvas
  keeps its document, local viewport, selection and editing session. The disclosure arrow changes
  only expansion. On Windows and Android, opening a page explicitly also selects its owning folder.
  A successfully created page opens in the editor.
- Folder selection is the destination for contextual new-page, PDF import and page paste commands
  on Windows and Android. An explicit row menu target takes precedence. The tree toolbar can create
  a top-level folder even when the library is empty. Creating a folder selects it and retains the
  current canvas.
- Right-click or long-press opens the command menu for the row under the pointer without selecting
  another page. The common folder menu supports rename, export, delete, cut, copy, paste, move/copy,
  merge, copying the folder link, new child folder and new page. Pasting a folder can target the
  library root. Pasting a page requires a folder, and a page-row paste may anchor beside that page.
  Folder export includes only that folder's subtree.
- Move/copy can cross top-level folders. A folder may move to the library root or into a folder
  outside its own subtree. Moving retains identity and page-owned assets. Copying
  creates independent identities and assets. Merge moves source pages and children to the destination
  before removing the source folder. A page always goes inside a folder.
- Confirmed folder deletion includes its descendant folders, pages and page-owned assets. Deleting
  a folder outside the current canvas leaves that canvas bound. Deleting the last top-level folder
  leaves an empty workspace. Save, reload, recovery and late-autosave barriers remain in force.
- On Android, long-press and drag use the existing mutually exclusive gesture. A drop uses the
  actual row under the pointer, with page insertion before/after a page row and placement into a
  folder row, including an empty folder. A folder drop at a row's center nests into that folder;
  its upper and lower edges place it beside that row. Both types of drag support cross-top-level
  destinations. Windows exposes structure moves in the command menu.

macOS retains its separate AppKit folder and page panes. Clicking a folder selects the page-pane
root. `本层` shows direct pages and `递归` shows direct pages followed by descendant groups. Clicking
a page shown recursively retains the browsed folder. Browsing, export and print are available
in either workspace mode. A writable v3 workspace also offers folder and page management
commands. See `macos-client.md` and `macos-sync.md`.

## Drawing-tool contract

Each toolbar item is a `ToolPreset`, not a global mode plus unrelated settings. Adding a tool creates
a new preset. Tool presets are add-only: neither the ribbon nor a tool flyout may expose a delete-tool
button, and persisted presets are never silently discarded.

Pen mark styles are a named library within that existing ToolShelf. A separate saved-preset dropdown
chooses the current pen style; the configuration button at the right of the color row opens JSON
text/file import. Selecting a file only fills the editor; Import validates and saves. Color/nominal
width stay per tool. Files define functions and visible parameter controls; Notein风格 preserves the
existing pressure, ink flow and stability controls. It is the only preinstalled style.
Read `pen-style-presets.md` for snapshot ownership, import and history compatibility.

Required working tools:

- fountain pen with logical black, blue, or red color plus independent width, pressure response,
  and ink-flow/speed response;
- highlighter with the same restricted black/blue/red palette, width, and opacity;
- whole-stroke eraser with its own 0.25–40 mm radius and the sole pressure-erase switch, threshold,
  and dwell settings. Any pen/highlighter may spring-load this eraser; lasso and panorama hand may not;
- pen lasso with per-preset `自由圈选` and `矩形` shapes. Either shape uses complete containment for
  stroke geometry, page tags, text boxes, and non-background inserted objects such as images. Mixed
  content shares one selection frame, can be deleted together, moves
  by dragging inside the frame, and scales from any corner handle.

The drawing ribbon is icon-only. A first tap on an unselected tool selects it without interruption;
tapping the already selected tool opens its own flyout. The flyout shows only parameters meaningful
to that tool. It does not contain delete-tool or delete-selection actions; a mixed content selection
is deleted by `Backspace` / `Delete` or its context surface. Pixel erasing remains a labeled shell;
it must not masquerade as a completed function.

Tool flyout dismissal is part of that same two-click contract. If a tool flyout is already open,
clicking its selected tool closes it, while clicking a different tool closes the old flyout and
selects the new tool without opening the new flyout. Only a later second click on that now-selected
tool may open its flyout. Windows must preserve the popup state observed at pointer-down; WPF's
outside-click dismissal must not clear `IsOpen` first and make the following `Click` look like a
second click.

Windows tool selection rebuilds the ribbon/full-page tool collections (tool colors do not notify),
so the button a flyout was opened from is detached afterwards. The flyout must be re-anchored to the
selected tool's current button (`RepairToolFlyoutAnchor`) after selection and before pen-style
controls change its height; otherwise WPF repositions the popup against a detached target and it
jumps to an unrelated screen position (0.7.37 fix).

`双击撤销重做` (device-local, default on) exists for the user's **graphics tablet express key**, which
sends the undo shortcut (default Ctrl+Z). Windows 0.7.38+: two presses of the `draw:undo` shortcut
within `双击判定时间` (settings.json `UndoDoubleTapIntervalMillis`, 150–800 ms, default 300) redo
once; a single press undoes after that interval; key auto-repeat (held key) keeps undoing
immediately. Modifier-only key-downs (the Ctrl of the second Ctrl+Z) must not flush the pending
press; any other key, pointer, pen or touch input applies the pending undo first. Windows on-screen
undo buttons are immediate again (the user explicitly did not want the button variant, 2026-11-21).
Android 0.7.37 still applies the 300 ms rule to its toolbar undo buttons (prefs
`undo-double-tap-redo`); the user said other surfaces do not matter, so it was left unchanged.

Follow the desktop OneNote grouping rhythm: undo/redo, a hairline divider, lasso,
another hairline divider, eraser and ink tools, add-tool, a divider, stylus panorama hand, a divider,
insert space and background format (rule lines/grid styles), then low-frequency page clearing
after a final divider. Dividers are one physical pixel on the tested tablet rather than one
density-independent pixel. Keep icons and selected frames compact and do not restore permanent
tool labels.

There is no cursor/text tool. Finger and primary-mouse input always use the direct-content contract
in `input-gestures.md`: an ordinary click selects content, a later ordinary click on selected text
enters editing, and a blank click creates a temporary caret without immediately opening Android's
keyboard. The first valid character commits the text box to page content; an empty temporary box is
discarded when focus or operation changes and does not create an undo record. This behavior remains
independent from the selected stylus tool.

The Fluent palm icon after add-tool is a working stylus panorama hand, not a shell. It changes only
stylus contact into panning, so the pen cannot leave ink in this mode. Finger and mouse behavior do
not inherit this state: one direct pointer still selects/edits/marquees content and two fingers always
pan/zoom. Choosing a drawing tool exits the stylus panorama state. Its second-tap flyout persists
25–300% movement sensitivity. Middle-button navigation spring-loads the same visible Hand state and
restores the prior drawing/insert-space state on release instead of running a hidden duplicate mode.

The insert space and background format group directly to the right of panorama hand provides:
- an insert-space exception supporting finger or stylus drag displacement and downward content
  shifting. Stylus and mouse hover show the dashed insertion preview, but mouse-left keeps direct-content routing;
- a background format tool that opens a flyout menu offering ruled lines (narrow, standard, wide, clean), grid styles (standard, dense, wide), dot matrix styles (standard, dense, wide), and blank page formatting, instantly updating and persisting on the underlying canvas. The user's original Windows background appearance is the cross-platform reference; do not add mobile-only margin/major lines to it.

The dark canvas displays logical black ink as light ink, mirroring the readability behavior of a
dark note theme. A future persisted document must store the logical palette value and theme-map it
at render time rather than serializing the temporary display color.

The optional page title sits near the paper's top edge. The View ribbon can hide it. The file tree
marks the open page, and the second-tap flyout shows the selected tool's details. Keep the canvas
clear of permanent breadcrumb and tool cards.
On Android, position the title input immediately after assigning it, using the same document
origin, font size and viewport as the foreground title. Test with a typed finger or mouse event
inside the measured title. A stylus or an unidentified input source must not open the editor.

## View ribbon and page surface

The `视图` tab is working and follows the same compact, icon-only ribbon language as drawing. It
does not add explanatory captions; only functional values such as the current zoom percentage and
paper-size menu names are visible. Accessibility descriptions and hover tooltips remain present.

- `整页视图` and `普通视图` use the mode switch in the upper-right corner. Only full-page
  mode exposes the upper-left floating 文件 shortcut.
- Zoom uses the shared `ViewportState`: the preset menu contains 50/75/100/125/150/200/400/800/1600/3200/6400%,
  with discrete zoom in/out, 100% reset, and page-width fit. A lock icon directly to the left of
  the percentage disables only finger-pinch scale changes while continuing to allow two-finger
  translation; presets and ribbon buttons still change the locked scale, and the lock state
  persists. The accepted range is 50–6400%, and every scale change preserves wet/dry
  document-coordinate parity.
- The View-ribbon baseline icon directly reuses the drawing ribbon's background-format menu instead
  of creating a second grid/rule implementation. The selected baseline is stored per page.
- Both baseline menus and the new-page chooser offer `标准双栏横线`, `窄双栏横线`, and
  `宽双栏横线`. Each keeps its existing ruled spacing and adds one full-height vertical rule at
  half the current paper width. Its document coordinate is independent of viewport, zoom, split
  slots and export crop. Boundless paper growth updates the center; each A4 sheet has its own
  clipped divider with no rule in the page gap. It is background formatting, never selectable ink.
  Page settings and `.mjn` preserve the choice; export retains it and print's `隐藏背景格式`
  hides both the horizontal rules and the divider. Windows appends new enum values to preserve
  legacy numeric page settings; shared package names are `RULE_TWO_COLUMN_STANDARD`,
  `RULE_TWO_COLUMN_NARROW`, and `RULE_TWO_COLUMN_WIDE`.
- Page color, paper size, baseline, and page-title visibility are stored per page. Light/dark mode
  is a device-wide persisted preference applied to all pages, including both split slots. Read
  `settings-memory.md` before changing this override or new-page defaults.
  Paper options are only unbounded and A4. A4 is a paginated document policy, not a
  fixed single sheet: it renders consecutive A4 sheets with visible gaps and appends sheets before
  edited content or the downward-moving viewport reaches the final sheet's bottom. It must therefore
  remain continuously browsable like Word even before new content is placed. Automatic editing and
  browsing never shrink the sheet count. Rule, grid, and dot backgrounds are clipped separately to
  every sheet so the workspace-colored inter-sheet gap remains visually empty.
- Switching all pages between light and dark backgrounds remaps logical black ink and default text
  editor colors for readability without changing blue/red ink.
- Finite paper is a surface, not a clipping mask. Changing paper size never hides text, ink, tags,
  or inserted objects outside the new edge; those objects stay visible and movable over the
  `#0A0A0A` workspace until the user moves them back onto paper.

On Windows and Android, the new-page command in the file tree header or folder menu opens a
compact template dialog for the selected or explicit destination folder. It offers unbounded/A4
paper, the shared baseline selector and page colors. Only successful creation updates the last
template. See `settings-memory.md` for the complete settings contract.

The creation dialog's `页` tab shows the template controls. The `PDF` tab opens the system file
picker and imports one note per source PDF. Its source sheets keep their physical dimensions,
order and original asset. See `insert-and-export.md` for the import and rendering contract.
PDF-derived notes display their `PDF` marker on the file row.

## Split view

Split view is an independent View-ribbon state, not a variant of full-page mode. It divides the
canvas into left and right page slots with a one-physical-pixel center rule inside a narrow gray
gutter. A restrained lavender focus border pulses for 500 ms when focus changes, then disappears;
there is no permanent accent frame, pane title, or instruction.

- Each Windows slot retains its own browsed folder, bound page, viewport and session ink/tag/text
  state. Folder selection and page binding affect only the focused slot.
- Tapping the other page focuses its slot and restores that slot's folder selection and page context.
- Full-page mode may be entered while split view is active. It hides normal chrome but preserves
  both slots and their focus; leaving full-page mode restores the same split state.
- Leaving split view always keeps the right slot as the single visible page, regardless of which
  slot was focused immediately before exit.

## Start ribbon and page tags

The desktop-style `主页` tab is named `开始`. It contains working clipboard, character-format,
paragraph-format, tag-search, and style controls. Paste is a single direct action with no split or
drop-down affordance. Font families use Android's available sans, serif, and monospace families;
do not claim that desktop Calibri is installed on the tablet.

The tag menu contains exactly `重要` and `问题`. Choosing one arms a one-shot placement mode; the
next tap on the paper places a minimal pure-red tag in document coordinates. The toolbar `标记` and
`查找标记` icons use the same red with no decorative frame. Tag search lists placed tags, recenters
the page on the chosen result, and briefly identifies it. A tag can also be selected by tapping it,
included in a lasso selection, moved or scaled with that selection, and removed by either the
whole-stroke eraser or selection deletion. Tags are session-only until the document storage model
is implemented.

## Insert ribbon

The working Insert ribbon contains table, embedded file attachment, PDF printout, spreadsheet,
multi-image, sticker, and note-link commands. Image and sticker remain adjacent. Screen clipping,
page template, and the Draw ribbon's insert-space command do not appear here. Detailed object,
asset, filter, and export behavior is owned by `docs/design/insert-and-export.md`.

## Preserved input behavior

- Stylus input exclusively follows the selected stylus tool: ink/highlighter/eraser, containment
  lasso, or stylus panorama hand. It does not change finger or mouse routing.
- The explicit eraser and hardware eraser erase complete intersecting strokes and page tags.
- Finger and primary-mouse drags move/resize only when they begin on selected content or a selected
  handle. Every other drag starts a rectangular containment marquee, including a drag that begins
  over unselected content. All content types share one dotted eight-handle frame.
- One finger never writes or pans the page. Two fingers always preempt the pending one-finger action
  and pan/zoom, even when the first finger began over a text editor or inserted object.
- Prediction, undo, clear-with-confirmation, eraser-owned pressure erasing, viewport transforms, Xiaomi shortcut
  filtering, and wet/dry coordinate parity remain available.

## File and options surface

The Settings command on the left rail opens the existing Backstage/options surface on Windows and Android. It reuses
the workspace, export, print and sync commands. Folder commands live in the file tree. Layered PDF
and the private `.mjn` folder package keep their existing output formats.

`选项` stays at the bottom of the Backstage navigation and opens as a full-screen settings surface,
not a floating dialog. The working general-options panel owns the
global motion-prediction toggle. The macOS page-pane mode (`本层` or `递归`) is device-local.

The shortcut panel is a peer of `常规` inside the same options shell. On Android 0.9.8 both panels
share a sidebar with `常规`, `快捷键`, `外观` and `同步`. It is 160 dp wide from 600 dp screen width
and 112 dp below that. At a screen width below 600 dp and a font scale above 1.25, settings rows
place value buttons below their text. Toggles use labeled Material switches. The Android Settings
destination exposes folder information, create/open, print, export and options.
The device section is named `触控笔`; product-facing text does not expose Xiaomi implementation
names or platform qualifiers, and the single/double/hold rows do not carry redundant descriptive
captions. The exact input-device name remains an internal filtering boundary only.

Ribbon drop-downs and sidebar/object context menus are app-owned command surfaces rather than OEM
`PopupMenu` widgets. They use the workspace's near-black panel, thin gray border, compact 40 dp
rows, Fluent icon rail, separators, disabled state, and lavender selection. Nested commands open a
second app-owned surface to the right (or left when space is constrained); context commands always
show an icon. Sidebar context menus stay near 244 dp wide and image menus near 236 dp rather than
stretching to dialog-like widths.

The full-page quick toolbar has its own full-screen settings subpage. Every implemented Start
command and every current drawing command/preset appears in one catalog and can be added or
removed. Added commands are appended in selection order. Its floating surface measures to the
actual configured buttons instead of reserving a long fixed strip; it becomes horizontally
scrollable only when that content reaches the available page width. The ordered command IDs are stored in local
workspace preferences; unsupported stale IDs are ignored when rendering.

## Adaptive behavior

The workspace does not reserve a separate application-brand/title row or a bottom debug telemetry
bar. The drawing tabs and ribbon should hand the remaining vertical area directly to navigation and
the page canvas.

Windows and Android use the compact overlay navigation and full-page behavior specified above.
The independent pane toggles for the AppKit client are in `macos-client.md`.
