# 墨笺 macOS

Native AppKit client for Apple Silicon, macOS 13+, using the portable
`shared/swift/Sources/MojianCore` library. iOS/iPadOS is retired from development and verification.

## Build

```sh
bash macos/tools/build.sh test
bash macos/tools/build.sh build
open macos/artifacts/current/Mojian.app
```

`MOJIAN_MAC_OUT=/tmp/.agents/<dir> bash macos/tools/build.sh build` stages a QA bundle without replacing
the delivered app. Visual QA: `open -n -W <app> --args --ui-snapshots /tmp/.agents/<new-dir>` writes
whole-window PNGs of every ribbon tab and pane mode from a generated library (add `--library <path>`
to view an existing library strictly read-only).

Open `macos/Package.swift` in Xcode for native debugging. The scripts use existing Xcode/Swift
and project-local ZIPFoundation 0.9.19; they do not install or switch system tools.
Build intermediates go to `/tmp/.agents/mojian-macos-client/build`. The sole current `.app`
and distributable ZIP are in `macos/artifacts/current`. The original supplied ICNS is copied unchanged.
The bundle uses the fixed `Local Development Code Signing` certificate and identifier
`com.meta.mojian.macos`; packaging checks that its designated requirement contains `certificate leaf`.
It has no Developer ID notarization or Intel build. The build script reexecutes as arm64 when the
calling terminal runs under Rosetta, so XCTest loads the correct architecture.

## First launch and data

The welcome window creates a local v3 library in an explicitly chosen empty folder, or opens an
existing library. A Mac-created library has a local marker and an advisory writer lock.
External v3 libraries open for browsing until the Mac copy has its own confirmed two-way
connection. In 0.3.3, choose File → 连接同步服务…, select a connection JSON, and confirm
启用双向同步. Existing receive-only connections require the same explicit activation.
A valid prior Mac checkpoint or a verified fresh baseline is required. Use a dedicated Mac copy,
separate from other devices' synchronized workspaces and Syncthing. File → 立即同步 requests
a pass, while File → 暂停同步 pauses network requests and keeps local editing available.
Recovery replays interrupted publication offline before notes load. The connection and device
records remain private per library. See [macOS synchronization](../docs/design/macos-sync.md).

The v3 layout uses nested folders with `.mojian-folder.json`, title-named `.mojian` page files
and `.mojian/assets/<page-id>/` for page-owned assets. Save operations retain unknown JSON fields
and preserve valid `.previous` copies. A stale or failed write retains the dirty editor and blocks
navigation or close until the save succeeds. Viewports, page theme, default paper and drawing
choices stay in local preferences. Browsing does not rewrite canonical files.

To exercise the package without opening a real library, run its executable with
`--smoke-test /tmp/.agents/<new-dir>` and then `--verify-reopen` with the same directory.
The separate `--mac-sync-once` entry point requires a generated fixture library and explicit
connection file under `/tmp/.agents`, plus a loopback server.

## Interface and controls

The window follows the Windows/Android layout: ribbon tabs `开始 / 插入 / 绘图 / 视图` in the title bar,
an icon-only ribbon, a rail with folder and page pane toggles, the black folder pane and the gray
page pane, then the paper. AppKit icons are generated from tracked Android vectors by
`uv run --with svgelements python macos/tools/generate-icons.py`.

- Menu bar holds file, library, export and print commands; `墨笺 → 设置…` (⌘,) holds page-list mode
  (本层/递归), default background, global page theme, mouse routing and pinch-zoom lock.
- In a writable library, use the File menu or pane `+` buttons to create a top-level folder,
  child folder or page. The context menus provide rename, delete, cut, copy, paste and explicit
  move/copy destinations, plus folder merge. Selecting a folder leaves the canvas page open.
  The disclosure arrow only changes expansion.
- Draw tab: Undo/Redo, the pointer (mouse/trackpad selects), add-only tool presets (lasso, eraser,
  highlighters, pens, `+`, shape, hand), background format and clear page. Click a preset to use it;
  click the selected preset again for its color/width/opacity/shape popover.
- Home tab formats selected text boxes (size, bold, italic, underline, strikethrough, alignment).
  View tab: full-page view (⌘⇧F), zoom lock, zoom presets/in/out/100%/page width, baseline, paper size,
  title visibility and the global dark mode. Native full screen is ⌃⌘F.
- Mouse selects, drags/resizes selected content, or draws a containment marquee. Double-click text
  opens the native editor. Option-drag or middle-button drag pans; trackpad scroll pans; pinch or
  Command-scroll zooms (50–6400%). Tablet events carry pressure/tilt. Right-drag temporarily lassos;
  Escape cancels gestures. Delete removes the mixed selection. Command-C/V/X preserves editable content.
- `.mjn` import creates a coexisting top-level folder; export keeps native page data and original assets.
  PDF export uses native vector ink/text/source PDFs; printing opens the macOS print panel.

## Remaining parity

Independent split slots; manual folder/page ordering; tags; advanced rich-text, table,
attachment and link UI;
PDF page import, PNG/SVG/selection output; complete print scope/range/image controls and restored choices;
source-layer controls; imported screenshot contrast heuristics; pen hold recognition/pressure eraser
and physical tablet latency. Existing imported images render from their source rather than claiming
Windows/Android screenshot recoloring parity. See `../docs/design/macos-client.md`.
