# Goal

- Build 墨笺 (Mojian) as a persistent native Windows/Android note app with editable handwriting,
  one canonical folder format and safe local-first synchronization across Windows, Android and macOS.
- iOS/iPadOS is excluded from development, fixes, tests and releases by explicit user direction on
  2026-11-13. Existing ios/ is historical. macOS uses the independent shared/swift package.
- Preserve existing Notein/OneNote data. Notein research is clean-room behavioral interoperability;
  never publish proprietary application code, models, keys or private notes.

# Current State

- **macOS 0.4.2/code13（2026-12-31，已原位更新）**：打开已启用同步的笔记库时按服务器、工作区和设备 ID 自动同步。路径只用于查找私有连接配置，不把路径、磁盘或 inode 绑定到同步身份。见 macos-sync.md 和十二月日志。

- **Android 0.9.17/code68（2026-12-29，仅 liuqin 原位升级）**：缩放条仅由缩放意图触发，平移和页面绑定不显示。同步探测仅记日志。普通笔迹编辑保留文字和对象索引。见 material-expressive.md、writing-performance-and-durability.md 及十二月日志。锁屏下未验收前台和实体笔。

- **Android 0.9.16/code67（2026-12-29，已原位安装至 liuqin）**：图形和选区操作复用书写防抖保存，手势完成时不要等待写入队列。重绘只对当前区域的笔迹排序。见 writing-performance-and-durability.md 和十二月日志。

- **Android 0.9.15/code66（2026-12-29，仅 liuqin）**：书写自动扩页随笔迹在后台一次写入。落笔完成回调不得调用整库保存。见 writing-performance-and-durability.md 和十二月日志。

- **2026-12-27 macOS 0.4.1/code12、sync-server 0.4.3**：打开的库每 30 秒检查，后台及最小化继续，十分钟内优先复用已验证线路，最多三个并发下载。独立页可先发布，部分检查点仍需完整复核。ROG 可用同一监听端口提供额外 DNS 证书，保留 IP 指纹。见 macos-sync.md 与 native-sync.md。

- **全平台综合修复与升级（2026-12-26）：Windows 0.9.14、Android 0.9.14/code65、macOS 0.4.0/code11、sync-server 0.4.1（file-sync-core 0.4.1）**：
  - 根除单人单设备高频保存/同步误冲突：修复后台备份持锁与 503 重试、Windows 文件锁共享重试、Android/macOS 时间戳漂移与只读加载误推 epoch、未发布 `waitingForIdle` 延迟队列恢复为三方合并、macOS `.DS_Store` preflight 误报及三方 JSON 合并、保存后自动触发防抖同步。
  - 修复全端内联标题编辑体验：收紧标题点击热区至实际测量文本边界，禁止触控笔/拖动误触，编辑时隐藏底层静态绘制并使用与普通画布文本框一致的透明无边框输入框。
  - macOS 0.4.0 全面对齐 Windows Material 3 新 UI 与编辑体验：左侧 34 pt `文件/设置` 导轨 + 196 pt 单树浮层文件面板、全页浮动工具条、底部浮动缩放条、画布直接原位透明文本框编辑（替代弹窗）及内联标题编辑。

- **macOS 0.3.4/code10（2026-12-25，Mac 已原位部署）**：只读 `--export-page-pdf` 复用原生渲染及物理分页，供 Shale 的现有 `view_document` 模型工具读取；Swift core 38、Mac 40 项全通过，签名、隔离库 smoke/新进程重开及 CLI PDF 核验通过。经用户明确授权，真实库已激活双向同步，检查点从 rev2561 到 rev3118，手动同步显示笔记已同步，无待处理事务或冲突；验证未在真实库制造测试写入。见 macos-client.md、macos-sync.md 与十二月日志。

- **Android 0.9.13/code64** installed in place on liuqin. Single-device online writing across A4
  sheet additions and page creation must produce zero editor and sync conflicts. Keep the saved
  content fingerprint through verified local head rewrites. See folder-library.md and December log.
  K70 and Windows remain on 0.9.12.

- **Android 0.9.11/code62** installed in place on liuqin and K70. The three-second shared
  library check and resume probe run off the UI thread. Keep the idle and session checks before
  applying results. Whole-stroke erasing retains unaffected bounds and brush widths. The tablet
  saved and synced after reopen without the periodic long-frame warnings during observation.
  Physical cold-start erasing still needs confirmation. See writing-performance-and-durability.md.

- **Windows/Android 0.9.12 (Android code63)** installed in place on OMEN, liuqin and K70.
  Top rows span the window above the persistent left 文件/设置 rail. The tree overlays the left
  side beside the visible rail. Full-page hides the rail even with the tree open and keeps floating
  文件 at upper left, quick tools visible and exit at upper right. The temporary tree opens on the
  left below those controls. Read workspace-ui.md and material-expressive.md.

- **Android 0.9.9/code60**: category tabs, tool ribbons, Notes/Settings rail, tree toolbar, canvas
  actions, floating tools and zoom use 48 dp targets. The ribbon is 50 dp and the overlay tree 196 dp.
  The floating strips scroll within the active page, including split view. The slider thumb and tracks
  follow the active palette. Xiaomi Pad 6 Pro and Redmi K70 both passed the in-place upgrade from
  0.9.8 and launcher-entry checks. See material-expressive.md, workspace-ui.md and the December log.
- **Windows 0.9.7 on OMEN** passed 370/370 in the interactive desktop session on the same source
  and original thresholds. The previous noninteractive SSH run showed the HandPan pixel baseline
  divergence (1.870/4.546) and WebView2 invalid window handle `0x80070578`. On the desktop, HandPan
  measured .555 mid-pan, .605 after recenter and 0 on release. See the December log.

- **Android 0.9.8/code59**: the Material palette covers the startup, first receive and load failure
  screens, sync/conflict feedback, and page loading and pagination feedback. The compact file tree
  and editor keep their existing navigation and save model. See material-expressive.md and the
  December log for Android verification and delivery.

- **Windows 0.9.7, Android 0.9.7/code58 baseline, macOS 0.3.3/code9**: folder selection is independent
  of the canvas and disclosure. Create/paste honors the selected or explicit folder, cross-top-level
  moves preserve IDs, and deleting the last folder leaves an empty library. Windows and Android
  share dialog/page/action type roles and keep the compact editor. Android retains ordinary folder
  selection/reload/permissions and `.stfolder` protection after removing retired Syncthing actions.
  AppKit supports writable v3 folder management and explicit two-way sync on a dedicated Mac
  copy. Existing read-only connections remain pending and receive no updates before confirmation.
  The signed Mac release is installed, with smoke and fresh-process reopen verified on an isolated
  library. OMEN 0.9.7 was installed in place and retained its saved preferences. Read
  folder-library.md, workspace-ui.md, material-expressive.md and macos-sync.md.

- **2026-12-10 0.9.6/code57**: persistent Notes/Settings rail, Shale-style overlay multi-level tree,
  unchanged canvas width, native tree/context/menu/save models reused; no Search/upper-left duplicate.
  Zoom lock uses open/closed Material icons; all74 registered aliases have native Material resources.
  Windows31 targeted regressions and Android357 JVM (0fail/1skip), both lints and two native emulator
  sizes pass. OMEN in-place delivery and GitHub release receipts are in December log. Physical Android
  devices are offline; do not claim installation there. Read material-expressive.md/workspace-ui.md.

- **2026-12-09 Windows 0.9.5 / macOS 0.3.2 (code8)**: desktop scroll/two-finger pan follows camera
  direction (down shows lower content) while pen Hand/middle drag and Android tablet two-finger pan
  manipulate the page directly (down shows upper content). macOS fixes inverted `scrollWheel` sign,
  scales non-precise wheel deltas, fixes `Cmd+wheel` zoom direction and adds `Shift+wheel` horizontal
  pan; Windows adds `WM_MOUSEHWHEEL` and device-local `TwoFingerPanFollowsCamera` (default `true`,
  Backstage `选项 → 双指滑动方向`). Read `docs/design/input-gestures.md`.

- **2026-12-07 0.9.3/code56**: file-tree toggle back in a 32 px/dp workspace rail, no tree scroll bar,
  full-page tools reuse ribbon icons/tints. Windows sync fix: deletion recovery never restores v2
  paths; v2-only conflicts/deferred receipts are dropped after retirement (native-sync.md "Retired v2
  records"). OMEN 0.9.2 had resurrected 101 deleted v2 files into `Documents/Mojian/notebooks` and
  published 50 `.mojian-folder.json` (rev2561); its 11-22 v2 conflict is obsolete (local kept as
  `Chemistry/未归档页面/冲突副本 20261122 26c2577c.mojian`). MD3 gap list: material-expressive.md.
  OMEN now runs 0.9.3; resurrected files and v2 settings are under `.mojian/legacy-v2/*-resurrected`
  and `*-settings`; 50 descriptors deleted at rev2562; first complete sync since 11-21 recorded.
  Windows 0.9.4 also retires the v2 root `settings.json` automatically.

- **2026-12-06 0.9.2/code55**: Windows/Android default to omitting writing guides (rules/grid/dots)
  when printing; old print preferences migrate once, later explicit choices persist. OMEN was still
  using 0.8.1 from the checkout: 0.9.2 is now installed at
  `%LOCALAPPDATA%/Programs/Mojian/Mojian.exe` with `墨笺 Mojian.lnk` in Start Menu Programs only.
  Keep future updates at this installed path; use `tools/install-windows.ps1`. Notes/settings remain
  under their existing paths. Windows50 targeted regressions and Android357/0fail/1skip plus
  Release/lint/native-test APK compilation pass; CI47722128159 passes all three platforms.
  Release/cleanup receipts are in the December log.

- **2026-12-06 editor 0.9.1/code54**: Android/Windows remember the complete last successful page
  template, inline title rename, additive25-point zoom and a transient canvas zoom/lock strip, zero-margin
  printing, and offline Markdown/KaTeX+mhchem/Mermaid text previews (native source while focused).
  Busy-editor incoming batches that have published nothing defer independently; other saved pages
  keep uploading. Partial publication still requires complete recovery. Android creation saves the old
  page off-main and publishes its folder entry before binding. Device preferences remain local.
  Android356 JVM/0fail/1skip, lint/Release/testAPK and emulator6 native checks pass. Windows343
  non-HandPan tests and final7 targeted pass; sync43 native scenarios pass. Final CI47679198095
  passes all three platforms; v0.9.1 EXE/APK are published. Tablet liuqin upgraded in place from0.8.2
  to0.9.1 with signer, first-install record and workspace/selection/template prefs preserved; process starts. Tablet bedtime doze prevents physical
  input/foreground-sync acceptance; do not disable its sleep settings. K70 live install unchanged.
  Read native-sync.md, settings-memory.md, document-history.md and insert-and-export.md before edits.

- Material0.9.0 baseline is integrated on master: compact34/50/196 editor, official Android
  loading indicator, Windows official-frame renderer, device-local dynamic/custom/default chrome.
  Top folders directly hold pages via hidden in-memory adapters.
  Earlier release/CI/platform receipts are in December log; physical pen/system-color checks remain open.

- Folder-library v3 is live. Do not reintroduce pre-v3 clients or the 90 rejected pages.
  Earlier migration and deployment receipts are in the November and December logs.
- User authorized Mojian deployment and future routine updates on 2026-11-25 without repeated
  approval. Preserve notes/settings/signers/sync. Require explicit user direction to activate
  two-way sync on a real Mac library. Validate installed Mac builds with isolated fixtures.

- Windows/Android admit file-manager copies with their page-owned assets. Missing assets defer the
  copy as one failed path during sync. Windows/Android resolve page and folder IDs across the library;
  legacy path fields are hints. Read folder-library.md and insert-and-export.md.

- One chronological per-page history covers ink/objects/text/appearance, one entry per gesture;
  undo retains viewport/assets/unknown metadata. Read document-history.md before changing it.
- liuqin PixelOS17 needs the existing app-scoped physical-DPI correction; case magnets caused pen
  dropout below app routing. Preserve palm/two-finger behavior and native pen recovery setup.
  Device recovery: ~/.agents/liuqin--stylus-input/AGENTS.md; source ~/Developer/liuqin-pen-charge-bypass.
- Windows physical undo shortcut double-press timing is 150–800ms/default300; toolbar undo is
  immediate. Android keeps its existing button policy. Read workspace-ui.md before undo-input changes.
- Never deploy clients older than Windows/Android0.7.36/code41 or macOS0.2.3 against this library:
  pointsCoded is already in use. Stored outline size caused Android OOM; retain compact outlines,
  streaming reads and original unknown fields. Read ink-storage-format.md/handwriting-engine.md.
- Android product is non-debuggable Release with legacy package com.meta.inklab.debug and OMEN's
  original signer. Never uninstall/clear data; the suffix does not imply a debug product.
- ROG backend is `MojianNativeSync` in Programs/MojianSyncServer, private data/config under
  `%LOCALAPPDATA%/MojianServices/.local/native-sync`. Preserve gateway paths/processes/config/data.
  Product and server release tags are separate. Actual server version receipts are in November log;
  package0.4.0 supports folder entries. Verify live version before changing the backend.
- Native libraries are Documents/Mojian on OMEN/K70/liuqin. ROG is backend-only. Mac connections
  have separate credentials, checkpoints and identities. Keep native workspaces out of Syncthing.
  Preserve existing identities, checkpoints, journals, conflicts and private connections. Windows and Android routes
  stay in configured order and pins are per route. Read native-sync.md and macos-sync.md.
- ROG sync uses loopback 18742 and HTTPS 18743, composed Dayweave gateway 18781; subscription 18782,
  Dayweave 49732. Do not restart SakuraFrpService or overwrite the original gateway module.
- User selected restored/tablet659 and declined 90 old editable pages and the phone's divergent
  version. Do not reintroduce them or generated `page-notein-summary-*` PDF backup pages (removed
  with the native deletion transaction). Keep actual annotated PDF backgrounds and original assets.
- Windows selected root is `C:\Users\Meta\Documents\Mojian`; Android clients select
  `/storage/emulated/0/Documents/Mojian`. Missing remembered libraries must be refused,
  never silently recreated. Old migration-path recovery and historical counts are in monthly logs.
- Incoming partial sync locks editing until journal replay AND repository reload complete.
  Preserve recovery/conflict files and source PDFs; never clear a journal to silence an error.
- v3 folder moves and deletions use each client's local reversible journal. Recover it before
  incoming replay, scanning or opening the editor. Read folder-library.md for the commit boundary.
- Device theme/default template/print settings are local; imported presentation never rewrites source.

# Active Work

- v3 遗留验收包括实际设备导航和冲突审阅。隔离库可以验证本地恢复、写入和回环传输。
  Mac 真实库已于 2026-12-25 经用户明确授权启用双向同步；实际跨设备新增/编辑/删除往返未注入测试，安装及同步验收见月度日志。

- Material 0.9.0 and all-level direct pages are integrated and released. Physical pen feel and
  real-device wallpaper/accent changes remain separate acceptance work. Client installation receipts
  are in the release logs.
  Read `docs/design/material-expressive.md` before changing the accepted editor constraints.

- 0.7.28 PDF import/inversion awaits physical device acceptance; Android native fixture is compile-only.
- Real-device acceptance remains separate: Windows physical pen/eraser, Android physical pen,
  folder-picker/export/print and wallpaper/system-accent changes. Emulator tests do not prove these.
- 2026-12-06 verification: 343 other WPF tests pass; Android356/0fail/1skip and emulator6 native checks.
- Not done from the review: splitting NoteCanvas/MainViewModel further, a WPF-free core assembly,
  unified sync state layout, recovery/conflict directory retention policy.

# Build / Run / Test

- Windows: `dotnet test mojian/Notein-win.slnx -c Release` on OMEN. Run full WPF verification in the
  interactive desktop session for pixel-rendering and WebView2 coverage. Use isolated task output with
  `--artifacts-path` if DLLs are locked; successful tests can leave testhosts, so verify before cleanup.
  Do not kill unrelated processes. The common WPF executor owns one live Application/Dispatcher.
- Publish: `dotnet publish mojian/src/Notein-win/Notein-win.csproj -c Release -r win-x64
  --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true
  -o mojian/artifacts/release`. Check no real Mojian process runs before replacement; never force-close.
  Keep one current output and clean project-local bin/obj after delivery; retain dependency caches.
- Android (Java17/SDK36/Gradle8.13), from `android`: product packaging uses
  `gradlew --no-daemon --console=plain :app:assembleRelease :app:lintRelease`.
  Copy `app/build/outputs/apk/release/app-release.apk` to `artifacts/current/Mojian.apk` before clean.
  Use `:app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug` for contract checks only;
  do not install a debug artifact as the user's product. Check merged manifest `debuggable=false`,
  version and signer before deployment. CI's generated debug keystore is not OMEN's product signer.
  On Mac set JDK17/ANDROID_HOME and `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=<real nonsymlink path>`;
  run `npm ci` in sync-server first for `NativeSyncWireContractTest`.
- Preserve `com.meta.inklab.debug` and OMEN's `~/.android/debug.keystore` signer. Mac builds need
  re-signing before `adb install -r --user current <app.apk>`. Keep the installed package and its
  data if signing fails. The Release product disables `run-as`. Check ADB discovery and ports freshly.
- Never run `connectedDebugAndroidTest` or install a test APK on the only installed product: UTP
  can uninstall it and `allowBackup=false` would lose private notes. Native APK compilation is not
  device acceptance. Injected pen tests use temporary pages and must keep every sample in canvas;
  see `~/.agents/knowledge/android-device-ops.md`.
- Sync server: `npm ci && npm test && npm run test:integration && npm run package:server` from
  sync-server (Node22+). The .NET harness tests loopback HTTP, not public TLS or production notes.
- Migration: `uv run --project tools/data-migration python -m unittest discover -s tools/data-migration/tests`.
- macOS/Swift core: `bash macos/tools/build.sh test` (shared/swift + macos); `build.sh` packages the app.
- CI `.github/workflows/clients.yml` runs Windows contract tests, Android full JVM/lint and macOS tests.

# Durable Lessons

- A cached Android `RenderNode` can outlive its display list after HWUI resource/tree cleanup.
  Check `hasDisplayList()` before reuse (including prefetch); map membership alone can retain blank
  ink until a zoom/edit. Window visibility and native display-list eviction need rendering regressions.
- AndroidX `EasingFunction.Linear` always returns its implicit (1,1) at x=1 and CLAMP pins every
  out-of-range source there. Any compiled response must equal 1 at x=1; check equivalence over and
  beyond the source range against google/ink's Linear semantics, not only inside it.
- Stored-format size is a correctness property: a per-sample outline that "only" costs 45 KB/stroke
  made dense pages exceed Android's 512 MB heap. Check bytes per stroke on a real dense page whenever
  an outline/serialization changes, and never parse whole pages via `readText()` on Android.
- Before rewriting library files on one device, compare each file's hash with every other device and
  its `.mojian-sync/state.json` base; a device with sync paused may hold unsynced edits.

- WPF cost hides on its render thread: measure per-thread CPU in a real window at the user's stored
  viewport, never only UI-thread timings at 100%. RDP/disconnected sessions invalidate timings.
  Windowed WPF testhosts can survive as unkillable one-core spinners; check before measuring.
- Frozen DrawingGroups in one page-sized Visual still make small edits dirty a whole scene.
  Retain per-content Visuals and unchanged paper/image nodes; measure contact allocations and
  rendered frames as well as geometry-recording cost. Undo history must release gesture indexes.
- Never ship the Android product debuggable: ART then disables nterp/AOT and uses generic JNI, which
  made Ink rendering and scene composition several times slower on the tablet than Notein.
- A host "scene revision" that is bumped for every edit must not be part of a render cache key that
  is meant to survive ink edits; profile on device (`simpleperf --app`, `gfxinfo framestats`) because
  unit tests cannot see these integration paths.
- Never wait unboundedly for the page write queue on the UI thread in lifecycle callbacks: dense
  pages take seconds per save and an unmerged queue backlogs during continuous writing (bg ANR kill).
- Page/sync change detection assumes every writer publishes by temp file + rename (new inode).
  An in-place, same-length rewrite of a canonical page by another program would not be detected.
- Do not re-check mtime around hashing either: on HyperOS it can change mid-hash with no write.
  Use size + inode for "file replaced while reading"; Mojian publishes by rename.
- Android shared storage mtime is not a change detector: on HyperOS 3.0 a renamed-over file
  first reports the new mtime, then minutes later the replaced file's old one (reproduced with
  plain `mv`). Use size/mtime only as a hint and confirm with content hashes before refusing writes.
- Directory names such as `_migration` do not imply disposable backups: check app preferences and
  sync configuration references before cleanup or writable startup against a remembered path.
- Shared product concepts require Windows/Android trace, tests and refreshed outputs together;
  native input/render adapters should remain platform-specific. Read the relevant design first.
- A save attempt is not a successful save. Preserve dirty state, propagate failure and block
  destructive follow-up operations. Incoming partial application must lock editing/saving until
  offline replay **and repository reload** both complete. Never clear a journal to silence errors.
- Outgoing sync snapshots need a mutation epoch spanning multi-file save/deletion publication.
  Per-file hashes or an incoming-only UI gate cannot prevent old-library/new-tombstone batches.
  Never hold a lock across large hashing, network awaits or UI dispatch; invalidate/retry instead.
- Syncthing's Windows handles can transiently deny rename/replace. Retry atomic writes; retain
  `.previous` recovery and conflict copies. Its local ignore rules do not propagate to other devices.
- Dense imported pages exceed 400k points. Cache bounds/cull by viewport, never serialize on
  viewport-only motion, and release the saved outgoing Android graph before parsing another page.
  A WeakHashMap may retain dead-key values until another access; actively drain a reference queue.
- Coalesced saves need explicit submission sequence; dictionary remove/reinsert is not queue order.
  Preserve the library snapshot when retrying a failed page+library job.
- WPF STA threads do not imply an active owning Dispatcher. Dispatch/freeze async PDF assets;
  tests must not reuse an Application whose STA has exited. Measure raster work at low zoom,
  not only command-recording cost; bitmap caches can change wet/dry edge pixels.
- Android parent gesture takeover must send child ACTION_CANCEL, including long-press timers.
  Nested PopupWindows must anchor to the host window, not a row inside a dismissed root popup.
- Keep mixed-selection chrome above semantic content layers. Page patterns stay below inserted
  images/PDFs; their rules must not paint over opaque images. A4 is a monotonic multi-sheet policy.
- Focusable Android routing containers need defaultFocusHighlightEnabled=false when they have no
  visual focus state. On PixelOS17, a hardware key otherwise highlights the full root after leaving
  touch mode. Compare focus/touch mode with screenshots before attributing washed colors to display HAL.
- Pen/mouse promoted streams require ownership-aware deduplication. Xiaomi pen keys are exact-device
  PageUp/PageDown; HyperOS intercepts long presses, so essential functions cannot depend on them.
  Evaluate physical pen noise unplugged; don't confuse charger effects with prediction quality.
- Preserve imported outlines/unknown fields and original source PDFs. Import counts or successful
  compilation do not establish editability, interoperability, native output or physical latency.

# Docs Index

Read the owning design document before changing its module. Full completed history: docs/log/2026-10.md,
docs/log/2026-11.md and docs/log/2026-12.md.

- Layout/themes: docs/design/material-expressive.md, workspace-ui.md, windows-desktop.md.
- Cross-client completion: docs/design/cross-platform-parity.md.
- Template/theme/print prefs: docs/design/settings-memory.md.
- Undo/zoom: docs/design/document-history.md; input: docs/design/input-gestures.md.
- Folder/storage/editor conflicts: docs/design/folder-library.md.
- Native sync/recovery: docs/design/native-sync.md and sync-server/PROTOCOL.md.
- Android picker/navigation: docs/design/android-folder-selection.md, android-page-navigation.md.
- Mac activation/recovery: docs/design/macos-sync.md. AppKit: docs/design/macos-client.md.
- Export/print/text rendering: docs/design/export-and-print.md, insert-and-export.md.
- Rendering/performance: docs/design/writing-performance-and-durability.md, handwriting-engine.md.
- Ink/schema/appearance: docs/design/ink-storage-format.md, stored-ink-appearance.md,
  imported-page-presentation.md.
- Pen presets: docs/design/pen-style-presets.md; shapes: docs/design/shapes-and-straightening.md.
- Paper: docs/design/page-backgrounds.md, boundless-canvas.md.
- Branding: docs/design/app-branding.md; migration: docs/design/data-migration.md.
- Backend lifecycle: docs/design/server-data-lifecycle.md; normal upgrades never duplicate note data.
- Historical: docs/design/sync-architecture.md, live-note-sync.md, ios-client.md (retired).
