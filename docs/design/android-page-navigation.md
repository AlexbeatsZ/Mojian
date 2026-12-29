# Android 页面加载与视图恢复

Last verified: 2026-12-03

## Save and mutation safety (2026-10-28)

Save boundaries return success/failure. A failed flush blocks workspace switching, destructive
navigation and copy operations rather than allowing unsaved UI state to be discarded. Copies
save the source first and stage its assets before publishing the target page; missing source
PDFs are errors rather than silently broken references. Required assets (including an owned source
PDF) are checked before copying any target file, and duplicate references copy once. Navigation to
an empty target still waits for the worker save barrier; it must not clear the outgoing layers
while an asynchronous save can fail.

Copy preflight must derive required names from attachment, spreadsheet and image objects,
including an image's original source asset. Enumerating files already present in the source
folder cannot detect a referenced file that has not arrived yet. Refuse the copy before creating
target content when any of these referenced names is missing.

`NavigationMutation` publishes the library before its post-commit cleanup. The v3 folder writer
moves affected page files and assets into the local structural journal and retains them until the commit
point. Before commit, both file data and navigation state can be restored. If rollback is still pending,
the editor switches to the workspace recovery screen and the retry reloads the repository before
opening the notes. Cleanup rechecks references and generation and skips assets still owned by surviving
pages. See [local structure transactions](folder-library.md#local-structure-transactions-windows-and-android)
for the shared Windows and Android disk contract.

Clear-page follows the same save-before-cleanup order: first flush current content, then persist
the cleared document, and only after success delete assets not retained by immutable page
backgrounds. A refused save must never leave the old durable page referencing deleted files.
Local mutation epochs span the complete navigation/cleanup operation and repository writes so
native sync cannot publish an intermediate index/assets snapshot.

修改 Android 页面绑定、跨页会话、后台加载或同步刷新前阅读本文；共享存储契约见 `live-note-sync.md`。

## 用户报告和已确认路径

- 用户报告用完橡皮后过一段时间会回到 100%，而不是切换工具瞬间。
- 原同步刷新每三秒检查文件变化，收到变化后清空 `pageSessions`；重绑时 session 缺失便调用
  `viewport.reset()`，丢失当前缩放和平移。工具切换本身没有 reset。
- 用户另报告切换笔记偶尔卡死。原 `bindSelectedPageContent` 在主线程 flush 保存队列、
  读取/解析整页 JSON、构造全部 native strokes；大导入页会占住界面。
- 2026-10-19 实机另复现内存崩溃：打开 59.6 MB 导入页后切到另一张 60.2 MB 页，
  512 MiB Java heap 耗尽，主线程在 Choreographer 分配 16 bytes 时抛出 OutOfMemoryError。
  异步读取本身不足以限制峰值；读取新页时不能继续持有旧页的 JSON、native strokes 和 paths。
  仍不将所有用户报告的“卡死”都归因为同一条路径。

## 视图与内容生命周期

- `PageViewportMemory` 按 notebook/page 身份独立保存本机缩放与平移。同步使内容失效时，
  清除内容会话并保留活动页最新 viewport；不能拿较早保存的 session viewport 覆盖当前值。
- 仅真正首次打开且没有本机视图记录的页面使用 100%；删除页面时清除它自己的视图记录。
- 笔、橡皮、直接内容拖动、插入空间和导航手势尚未结束时不刷新共享内容。
  `CanvasInputHost` 记录完整 DOWN 到 UP/CANCEL；暂停时显式释放此状态。

## 异步绑定

- 在 UI 线程结束编辑、取消未完成的手势，提交当前页独立快照并保存视图；普通页面切换不在 UI
  线程 flush 保存队列。页面工人线程先等待队列完成，再读取目标页、解码笔迹并准备 vector paths。
- `LatestPageLoader` 每个请求都有递增 generation。旧请求排队、准备中或已投递到 UI，都不能绑定
  覆盖较新的选择；密集笔迹循环检查 generation，允许过期任务提前停止。
- 加载开始即拦住内容、Ribbon、键盘和滚轮操作（`PageLoadingFeedback.active`），保留笔记本/页面
  列表可点，防止在目标页标题下修改尚未卸载的旧页。失败显示错误并优先回到仍有效的旧页，不创建可编辑空页。
- 加载反馈（2026-11-21）：拦截与显示分开。覆盖层透明，纸张及页面底色保持可见，不再用导航色整块遮挡；
  读取超过 `REVEAL_DELAY_MS`（250 ms）才在画布中央淡入 48 dp 官方 Material 3 Expressive `LoadingIndicator`，使用应用主题色，
  无文字；完成后淡出（140 ms）再移除。快速切页全程不出现任何指示，连续切页沿用首个请求的延迟，不重置。
  读取失败且无旧页可回时立即显示居中“页面暂时无法读取 / 请重新选择页面”卡片并继续拦截编辑，
  再次选页时先收起卡片。Windows/macOS 在 UI 线程同步读取并一次性换页，无中间加载层，不需同样处理。
- 完成结果回到 UI 时还要核对 Activity 生命周期、repository 身份和目标 notebook/page 身份。
  View、文本编辑器和图层绑定仍只在 UI 线程执行。
- 保存屏障成功后，工作线程先投递 UI 释放旧页的图层、scene 闭包和 session 内容引用，
  完成后才分配新页 JSON。仅保留旧页身份和独立 viewport；读取失败时重新读取旧页。
  保存失败时尚未释放旧内容，继续保留待恢复数据；不能先释放再等待保存。
- 普通切换不复用 session 的 native stroke 列表，避免排队的完成闭包继续钉住旧页。
  `SharedStrokeCodec` 使用带 ReferenceQueue 消费线程的弱身份缓存；WeakHashMap 仅在下次
  get/put 时清理已回收键，其值仍可能在下一页 JSON 解析期间保留整个旧笔迹图。
  仍被剪贴板等持有的 stroke 会继续保留其轮廓和 metadata。
- 本机页面选择和栏位开合只保存导航偏好，不在每次点页面时争用共享 library/page 文件写锁。
- `SharedStrokeCodec` 的全局弱引用记录表必须支持工作线程创建笔迹与 UI 使用旧笔迹并发。

## 写盘队列合并与 onPause 限时（0.7.14）

- 2026-11-07 平板 0.7.13 在约 2 MB 的密集页连续书写后切到后台被系统以 bg ANR 杀掉：`onPause`
  在主线程无限等待保存队列，而每 300 ms 一次的整页快照在工作线程上排起长队（GC 每 0.7 s 回收约
  70 MB，被杀时还有写到一半的 `.tmp`）。0.7.12 的保存因 mtime 误判全部秒失败，所以之前没暴露。
- `PageWriteQueue` 为每次提交发显式递增票号，同页较旧的未执行快照在出队时直接跳过（每份快照都是
  整页，跳过不丢内容）；最多一份在写、一份待写。不能用 map 删除/重插表达顺序。
- `onPause` 只提交快照并最多等 `PAUSE_FLUSH_TIMEOUT_MS`（1.5 s）；超时由工作线程继续写完，失败仍
  标记未保存并提示。导航、复制、清纸等需要屏障的路径仍完整 flush（在工作线程或用户主动操作中）。
- 落盘使用 256 KiB 字节缓冲 + 64 KiB 字符缓冲，减少 FUSE 共享存储的逐次小写。

## 停笔保存与内容哈希判定（0.7.15）

- 调研（2026-11-07）：OneNote 先存本机缓存（约 30 s 或退出）、只追加修订并以文件头事务计数提交；
  Xournal++ 每 3 分钟整文件自动保存到旁路文件；Saber 停笔 10 s 后整本保存；webobsidian 以内容
  SHA-256 作版本、不看 mtime。墨笺共享 JSON 格式不改，只调整保存节奏与身份判定。
- 内容变化后等停笔 `PageSavePolicy.IDLE_DELAY_MS`（2 s）再整页保存；连续书写时距首次未保存不超过
  `MAX_DIRTY_MS`（20 s）；到期时笔仍按着则每 500 ms 重试到抬笔，超期立即保存。切页、切后台、
  导出等屏障照常保存。代价：两次保存之间进程被杀最多丢这段内容（第 2 步本机笔画日志另行设计）。
- 写入前的检查以内容哈希为准（`unchanged(verifyContent = true)`）：HyperOS 会把被替换文件报告成旧
  mtime，相同 mtime+大小不能证明字节相同。替换前的短窗口检查与 UI 端 3 s 轮询仍用 stamp 快速路径。
- 哈希期间的稳定性只比较 大小 + inode（`physical`），不比较 mtime（0.7.16）：HyperOS 会在任意时刻
  只改写 mtime，0.7.15 曾在算 6.5 MB 哈希时撞上改写而误拒保存；同步扫描 `NativeSyncHashCache`
  同理，否则整轮同步报"本地文件正在修改"。墨笺以 rename 发布，真实替换必然换 inode。

## 密集页保存提速（0.7.19）

- 每次保存都整页重写，但绝大部分是没变的笔画。笔画 JSON 一经生成即不再原地修改（变换会复制，加载的
  笔画保留解析出的对象），因此按对象身份缓存：`StrokeTextCache` 保存当前页每笔序列化后的文本，每次
  写入只保留页面上仍存在的笔画，超过 2400 万字符即停止缓存，避免导入的超大页面在内存中翻倍；输出字节
  与不缓存时完全相同。`WorkspaceJson.fingerprint` 对每笔缓存 32 字节的类型化摘要。
- 写前核对：只要大小 + inode 与本进程最后一次读/写时一致就不再重读整页算哈希。前提是墨笺、原生同步
  与 Syncthing 都以"临时文件 + rename"发布页面，外部替换必换 inode；不支持其他程序原地改写同一 inode
  且长度不变。拿不到 inode 的文件系统（如 Windows NTFS 的 Java `fileKey()`）退回每次哈希。
- logcat `MojianSync page saved in N ms (UI snapshot …; verify/encode/write/fingerprint …, strokes cached x/y)`
  分段记录耗时，便于在平板上确认收益。

## 后台冻结与残留临时文件（0.7.17）

- 2026-11-07 平板：切到其他应用约 3 s 后 HyperOS SmartPower 把墨笺置为 idle（冻结），6.5 MB 页面
  正在进行的整页写盘停在 1 MiB，之后进程被结束即留下 `<page>.json.<uuid>.tmp`；已发布页面因
  rename 原子性保持完好，只丢最后一次保存的增量。`onPause` 的 1.5 s 等待不足以写完密集页。
- 加载页面时删除该页超过 `STALE_TEMPORARY_MS`（1 h）的 `.tmp`；本进程正在写的临时文件不会这么旧。
- 每次保存在 logcat 记 `MojianSync page saved in N ms`（排队+核对+编码+写入），用于决定后续是否
  做增量序列化缓存或本机笔画日志。

## 瓦片场景缓存（0.7.12 手势，0.7.18 常驻）

`DryInkView` 把背景与组合场景按 `ViewportSceneCache.TILE_SIZE`（512 px）录制成带合成层的硬件
`RenderNode` 瓦片。0.7.12 只在平移/缩放手势期间使用；0.7.18 起静止时也使用，因为平板上每落一笔
`addStrokes()` 都会让 `onDraw` 重录全部可见笔迹（帧 99 分位 113 ms，下一笔落笔被排队）。规则：

- 录制时记下倍率 `tileScale` 与平移小数部分 `tileFraction`，瓦片内容按该亚像素锚点录制。
  手势期间允许倍率漂移（≤1.5 倍）并按比例移动/缩放瓦片；**静止帧必须倍率相同且小数平移相同**
  （`exactAtRest`），此时以 1:1、整数像素原点合成，与矢量直绘逐像素一致；否则先整体重新锚定。
  手势结束不再丢弃瓦片，下一静止帧按需重新锚定一次。
- 场景键只含 `sceneRevision`（插入对象/文本）、渲染器、背景格式、深色纸、背景是否在墨迹层、视图尺寸。
  笔迹版本由 `SceneTileContentTracker` 跟踪：从已同步版本开始的连续局部编辑（`addStrokes` 加笔、
  `eraseAtDocument` 擦除）只丢弃与其包围盒相交的瓦片（`recordBounds` 含 2 px 防接缝边距）。
  0.9.16 起笔迹移动、缩放、删除选择和插入空间也保留未变笔迹的缓存，重录新旧包围盒的并集。
  同时移动图片等对象时，额外更新场景版本，避免遗漏笔迹范围外的内容。撤销/重做和换页仍整体重录。
  单块瓦片按文档顺序筛出相交笔迹，再与对象、文本按共享图层和 zOrder 排序。
- `MainActivity.markPageContentChanged` 每次内容变化都会递增 `sceneContentRevision`（含笔迹）。
  `DryInkView` 在自己触发的加笔/擦除通知前后比较 `sceneRevision()`，只把这次笔迹引起的跳变吸收进
  `tileSceneRevision`；期间若被其他来源改动则整体重录。0.7.18 曾把它直接放进缓存键，导致每笔仍整体清空。
  缓存键含 `PageViewSettings` 快照，A4 增页/纸张尺寸变化会刷新瓦片背景。新增会改变笔迹的路径若能给出
  受影响范围，应调用 `markLocal`，否则保持整体重录，绝不能让瓦片显示过期内容。
- 无轮廓笔画的包围盒按最宽笔尖外扩：`fountain-v2` 半宽 0.85 倍笔宽（1.4 × 1.17），旧笔 0.5 倍；
  包围盒同时决定重录哪些瓦片，偏小会裁掉新笔边缘。
- 插入空间预览、非硬件画布或带斜切的矩阵走矢量直绘。预取可见区外一圈只在手势期间进行，
  每帧预算 6 ms，超出则下一帧继续；离开保留范围的瓦片丢弃显示列表并复用。
- 图片解码缓存为最大堆的 1/5（24–160 MiB），避免平移时反复同步解码大图；描边轮廓按线程复用 Paint。
- 页面读取（0.7.34）用 `StreamingJson` 从 Reader 直接构建 org.json 树，标量交给平台 `JSONTokener`，
  数值类型与 `JSONObject(String)` 一致。禁止 `readText()` 后再解析：UTF-16 StringBuilder 倍增扩容让
  130 MB 以上的页面需要 537 MB 单次分配，超过平板 512 MB largeHeap 上限（2026-11-18 作业 4 页 OOM）。
  读取失败为 OutOfMemoryError 时提示“页面数据过大”。

## 验证边界

### 瓦片绘制内容回收后的恢复（0.7.41）

2026-11-22 用户报告启动、切页或从后台切回时，偶尔已有笔画不显示，缩放或写一笔才恢复。
`sceneTiles` 中仍有 `RenderNode` 不代表其 display list 有效：HWUI 会在销毁硬件资源或移出渲染树时
回收 display list，而 Kotlin map 可以继续持有节点。原来的 `getOrPut` 直接复用这个空节点；
缩放重新锚定或笔迹编辑才会碰巧重录。这是已在平板独立进程复现的失效路径，不表示已捕获了
用户每次空白的原始现场。

- 可见瓦片和手势预取均检查 `hasDisplayList()`；无效时复用原节点并重录，完整瓦片继续复用。
- 窗口不再可见时释放瓦片；重新可见时主动请求动画帧。页面加载仍沿用原有 revision、异步绑定和
  viewport 恢复，不借助缩放或内容修改来刷新，也不引入整页常态重绘。
- `DryInkTileLifecycleIntegrationTest` 用硬件 RecordingCanvas 和真实 RenderNode 覆盖首次绘制、
  有效缓存复用、部分/全部 display list 回收、重新绑定和窗口隐藏/重现。平板 PixelOS17 的独立
  `app_process` 直接加载产品 APK 与测试 APK 执行两项回归，不安装测试包、不进入真实笔记库。
  0.7.39 在 `Discarded tile remained blank` 失败；0.7.41 全部通过。
- Android JVM 324 项（323 通过、1 opt-in 跳过），Release APK、native-test APK、lintRelease
  通过（0 errors / 136 warnings）。自然使用中的间歇性复现仍需用户反馈。

2026-10-28 最终 0.7.0 构建通过 228/228 单元测试、APK、native-test APK 和 lint
（0 errors / 136 warnings），新增覆盖空页导航保存失败、缺失源 PDF 和复制前资产预检。
本轮不连接设备，文字/导出原生测试只编译；下面的实机记录仍属于 2026-10-19。

`LatestPageLoaderTest` 检查后台准备/UI 投递边界、快速切换的过期结果、取消、读取失败，
以及保存屏障阻塞时导航调用仍返回。`PageViewportMemoryTest` 检查重绑保留缩放和平移、
页面独立和删除范围。180 项 Android 单元测试、APK、lint 和 native-test APK 构建通过
（0 lint errors / 132 warnings）。弱身份缓存另检查相等对象的独立 metadata 和替换。

2026-10-19 在 Xiaomi Pad 6 Pro / Android 15 上覆盖安装后，连续打开上述两张密集页成功，
进程保持同一 PID；此前步骤曾实际触发 OOM。加载期间可操作导航栏，快速切去大页并返回
原页后保持 400%，较早的结果未覆盖原页。选择橡皮并在 400% 下重新加载共享库后，倍率保持。
首次检查前后原页 383 strokes / 9,572 points 的笔迹内容逐项相同；后续电脑继续编辑并同步到平板，
因此不能把整个验收时段的最终文件与起始文件当作静态不变的数据比较。
未对真实笔迹执行擦除，物理笔接触后的用户验收仍需区分；native-test APK 只构建，未安装执行。

## New-page publication (2026-12-06)

The old creation dialog changed selection and bound the new blank page before publishing its file. Creation now
ends text editing, submits the outgoing snapshot without blocking main, waits for its write barrier on the I/O
worker, then publishes the new folder-library entry through NavigationMutation before binding it. A changed
navigation destination cancels the pending creation with a message. Failure restores the prior library and leaves
last-successful-template preferences unchanged. A successful structure mutation explicitly notifies native sync.
The repository mutation epoch spans library publication and cleanup, so outgoing scans cannot publish intermediate
page/index states. Existing startup recovery and dirty-save failure barriers remain required.

## Directory commands

The tree's rename, create-folder, move, merge and drag actions share the navigation publication and rollback
path. If a page snapshot is still writing, the worker waits for it while the editor and tree stay responsive.
Before executing the directory command, the activity checks that the workspace, selection, bound page and
edit revision still match. A newer edit or a changed selection cancels that pending command with a retry
message. Rejected directory saves restore the prior library and clipboard state. Moves preserve stable
page IDs, document history and viewport for pages already bound. Resolve their new owner as needed.

Folder-name clicks update the tree's management selection only. The disclosure arrow expands and
collapses. Explicit page selection opens a page and selects its owner. Page/PDF creation and paste
use the selected folder or the explicit row that owns the command. Before executing pending work,
recheck the selected folder as well as the bound page. Directory commands preserve the existing
page binding unless that page was deleted. See `workspace-ui.md` for drag, menus and root placement.
