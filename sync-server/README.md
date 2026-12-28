# Mojian native HTTPS sync

An independent Node 22+ service for the existing Mojian folder
format. Exact Android/Windows wire contract and integration requirements are in
[PROTOCOL.md](PROTOCOL.md). No credentials are shipped in source or client binaries.

## Standalone server release

The `sync-server-v*` release line is independent of the Windows/Android/iOS applications.
Download `Mojian-Sync-Server-<server-version>.zip` and extract it into the server's own
program directory. The ZIP includes its pinned `@alexbeatsz/file-sync-core` dependency,
licenses, operator examples and `BUILD-INFO.json`; only an existing Node 22+ runtime is
required. No npm install, .NET SDK, desktop app, Android project or build step is needed.

Keep the private configuration and data root outside the extracted program directory.
Use absolute paths in production. Copy `server.example.json` to that private location,
set a private token of at least 32 bytes, then run:

```text
node run-configured.mjs C:/private/MojianSync/server.json
node run-configured.mjs --version
```

Existing configurations using `port`, `dataRoot`, `token` and optional `directTls`
continue to work. A `directTls` object accepts `port`, optional `host`, `keyFile` and
`certificateFile`; it forwards to the same backend and data root. Preserve the existing
certificate and client pins during upgrades. SIGINT/SIGTERM drain the listeners and
pending operations before releasing the writer lock. A Windows scheduled-task stop can
terminate Node abruptly; do not treat it as proof of graceful shutdown.

For devices with different leaf lifetime policies, optional `directTls.namedCertificate`
takes an exact DNS `hostname`, `keyFile` and `certificateFile` relative to the private config.
Use a DNS SAN matching the hostname, including the exact single-label name for a private host. Only clients sending that SNI name get the extra leaf.
IP and other clients retain the original certificate on the same listener. Verify the new
leaf and provision its per-address pin independently before use. Renew the leaf and update
its paired pin before expiry. Keep both private keys outside the package.

Upgrade one writer at a time: retain the private config/data, stop the old instance,
take a consistent backup, switch the task's program/working directory, start the new
package and check the existing workspace identity/revision and authenticated routes.
Do not start a second instance against the same root. Keep the shared gateway's route
module references valid if relocating code; its other application routes are independent.
`ops/install-rog.ps1` describes the original checkout-based installation and must not be
blindly rerun against a newer composed gateway.

### Source development and reproducible packaging

From `sync-server`, run `npm ci`, `npm test`, `npm run test:integration`, then
`npm run package:server`. The lockfile pins the exact public core release with integrity;
the resulting ZIP carries that tested core, with no cross-checkout imports. Packaging a
release requires committed server source. `--allow-dirty` is for isolated package tests.
Artifacts stay under the ignored `sync-server/artifacts` directory. The packaging-only
`fflate` dependency is excluded from the runtime.

Mojian owns allowed notebook paths, its URL namespace and credential/config rules.
The shared core owns blobs, atomic persistence, CAS and durable operation replay.
Neither service shares its process, token, storage root or workspace identity with
WebObsidian. Updating the public core does not silently change an installed package.

## Existing Sakura Web endpoint

Windows and Android prefill `https://cdn.u3146344.nyat.app:63573/mojian-sync/v1/`;
sync is still opt-in and requires a separately provisioned secret and dedicated copy.
Prefilling this address does not deploy a backend or enable the live notes.

ROG currently shares Web ingress between Dayweave and subscription distribution.
`gateway-route.mjs` streams only exact Mojian v1 routes to loopback 18742;
`shared-gateway.mjs` wraps the existing Dayweave gateway without changing other handlers.
It preserves Authorization, blocks browser-origin requests and enforces backend upload limits.

On the ROG checkout run `powershell -NoProfile -File sync-server/ops/install-rog.ps1`
to inspect the plan without writing or restarting anything. **Only after user confirmation**,
add `-Apply` to create the dedicated startup task/private token and restart the shared gateway.
The gateway task must still match the inspected module or the installer refuses to change it.
Private config/data and gateway-task recovery XML live in ignored `.local/native-sync/`.
The token is never printed, passed on a command line or committed. Keep the entire data root
backed up; clients require the same secret entered in their local sync settings.

Verify real public HTTPS authentication, upload/commit/download between disposable clients,
and preservation of existing Dayweave/subscription routes before connecting notes. The installer
does not enable clients or copy/seed the user's library. See `../docs/design/native-sync.md`.

## Run a separately configured service

Use the existing Node runtime. No npm install or global tool is required.
Configure `MOJIAN_SYNC_DATA` to a private, dedicated persistent data directory,
`MOJIAN_SYNC_TOKEN` to a secret of at least 32 bytes, and optionally
`MOJIAN_SYNC_PORT` (default 18742), then run `node server.mjs`.
The listener binds only to `127.0.0.1`. Expose `/mojian-sync/v1/` using a separately
configured HTTPS reverse proxy, preserving Authorization and allowing streaming
uploads. Disable access-log recording of authorization credentials. Public
ingress, TLS, service installation and credentials are operator configuration;
the code does not configure them or contact any existing server.

One process owns each data root. `state.json` atomically stores the current
manifest and every operation receipt/request digest. `history/` retains previous
manifests; `blobs/` contains immutable content. Back up the complete root while
stopped or using a filesystem-consistent snapshot. Do not reset workspaceId or
delete receipt history while clients retain checkpoints. A restart recovers a
lock owned by an exited process; a live or invalid lock is conservatively refused.
If a PID has been reused, inspect ownership before manually removing a stale lock.
After a state-write failure the running server refuses further requests until
restart, rather than serving potentially stale memory after an uncertain write.

Tombstones, receipts, history and blobs have no garbage collection in v1. Monitor
capacity and back up before any future retention/migration work. There is no
multi-user tenancy, end-to-end encryption, collaborative merge, account service,
or automatic conflict resolver in this version.

## Windows host integration

The client, models and local persistence helpers are in
`mojian/src/Notein-win/Services/NativeSync*.cs`; they have no WPF or WorkspaceStore
dependency. The application owns configuration, successful local save barriers,
foreground scheduling, cancellation, UI dispatch and repository reload.

1. Save the existing workspace, then explicitly clone it with
   `CloneWorkspace(source,target)` into a new path outside Syncthing. The original
   remains untouched; a failed copy has no usable marker and must not be activated.
2. Load/save `NativeSyncConfiguration`. `Enabled` is false by default. Set an
   HTTPS endpoint ending `/mojian-sync/v1/` and the operator-provided token only
   after the user selects the dedicated copy. Never log the token.
3. Before constructing/loading a WorkspaceStore, check for
   `.mojian-sync/incoming.json`. Construct the client and call
   `RecoverPendingIncoming()` or `RecoverPendingIncomingAsync(applyOnIdle)`.
   These never perform network requests. Async incoming preparation explicitly runs
   on a worker, even when called from a UI context; the synchronous convenience
   still blocks its caller and is only for startup before opening the repository.
   False, or a remaining incoming journal,
   means that workspace must remain unavailable for editing until recovered.
4. After local saves succeed, call `SyncAsync(applyOnIdle, cancellationToken)` on
   foreground/resume and periodically while foreground. Return false from the
   callback while input, unsaved changes or persistence work is active. Otherwise
   hold the same workspace mutation gate as edits/deletion, execute Action and
   reload the repository before releasing it. The client applies all files with
   library.json last. Hashing, backups, replacement copies and checkpoint serialization
   finish on a worker before the callback. Action only validates final metadata and
   atomically publishes the prepared files/checkpoint; existing files use `File.Replace`
   so delete-shared readers do not prevent Windows replacement. The callback owns
   dispatch to the UI thread and must not claim success without executing Action.
   Cancellation is checked when a queued Action starts, before any publication;
   once publication begins, cancellation does not interrupt the batch midway.
   A changed local precondition throws rather than silently returning from Action;
   propagate that failure so the host cannot mistake it for a successful reload.
   If publication fails and `HasPendingIncoming` remains true, pause editing of
   that workspace until local recovery succeeds; the same rule applies during an
   existing session, not just at startup. A callback/repository-reload exception after
   Action completed can leave a fully acknowledged batch with no journal; the host
   must still finish reloading before allowing edits, not blindly reapply that batch.
5. Bind `Snapshot`/`SnapshotChanged` for separate pending, offline, conflict,
   synced, paused, waiting-for-idle and error states. Events may be on a worker;
   dispatch to UI. `Status`/`StatusChanged` remain compatible text APIs.
6. Cancel and await the active call before disposing or switching workspace.
   There is no requirement for a final exit-time upload. The next foreground
   scans durable local files and replays any submitted outbox with its original ID.

Incoming backups and both sides of conflicts live under `.mojian-sync/`.
`RecoveryDirectory` and `Snapshot.ConflictDirectory` expose recovery locations.
A conflict pauses synchronization across restart. Preserve the entire workspace
and this directory for reviewed recovery; deleting state to "resolve" a conflict
can discard version knowledge and resurrect deleted notes. V1 intentionally does
not activate a last-writer-wins resolution.

Syncthing detection rejects `.stfolder`, `.stignore` and `.stversions` in the root,
ancestors and descendants, plus filesystem links/junctions. This detects normal
Syncthing workspace layouts; an operator who removes its markers must still not
configure two engines on the same directory. Rechecks occur before every pass and
incoming publication. Native activation is never automatic.

## Isolated automated validation

`node --test test/server.test.mjs` tests the backend alone. The Windows integration
scenario is explicitly skipped unless `MOJIAN_NATIVE_SYNC_TEST_DLL` is set.

`node test-integration.mjs` builds the package-free .NET 10 harness in an isolated
temporary `.agents` directory and runs all backend and Windows scenarios against
an actual ephemeral loopback listener. It removes its build directory afterward.
It does not run the WPF app or touch existing workspaces/configuration. Tests
cover strict CAS, atomic batches, replay of original receipts after later commits
and process death, request-ID misuse, tombstones, conflict copies, offline outbox,
lost responses with newer edits, shared-hash downloads, partial incoming replay,
corrupt recovery staging, worker/prepared publication boundaries, actual partial
replacement failure and offline restart recovery, queued cancellation, callback
failure boundaries, authentication classification and migration guards.

`test/fixtures/v1-wire.json` is the shared golden UTF-8/hash/commit/receipt/
deletion/replay fixture. Both Node tests and the Windows harness consume this
same file; the latter compares the actual serialized client request and then
exercises the real Node listener. Android can consume the identical fixture;
Android producer compilation alone is not cross-language wire acceptance.

Recorded on 2026-10-28 with Node 24.14.1 / .NET SDK 10.0.400:
`MSBUILDTERMINALLOGGER=off node test-integration.mjs` completed with 11/11 Node
tests (10 backend tests plus the Windows integration wrapper), no failures/skips,
and 24/24 Windows client scenarios. The harness uses the real loopback service,
with offline journal/callback cases intentionally making zero HTTP requests.
The isolated .NET build explicitly reported zero warnings and zero errors; no
Node runtime warnings were emitted. Build outputs and test workspaces were removed.
Android execution of this golden fixture, WPF host build/runtime, public TLS
ingress, and production-size library performance are outside that evidence.

These tests do not constitute real Windows UI, Android, public HTTPS, proxy or
physical-device acceptance. No deployment is performed by test commands.


## 服务器生命周期管理

正式状态、同步历史、DR 与升级回滚分别管理，完整策略见 `docs/design/server-data-lifecycle.md`。顶层 `backup` 是灾难恢复轮换（默认 04:00、7 日/4 周/3 月、压缩验证、20 GiB）；历史最多 100 份且 30 天，GC 每 24 小时，上传宽限 24 小时。配置省略时采用默认值，保留原 dataRoot/dataDir 和 token。备份默认放在 `<正式数据根>-backups`，升级回滚放 `<正式数据根>-upgrades`；两者不可与正式数据嵌套。压缩对象独立存储，无变化不重复创建快照；超限不能清理最新/手动点时记录失败并告警。

```
node admin.mjs CONFIG status
node admin.mjs CONFIG cleanup                 # dry-run
node admin.mjs CONFIG backup                  # dry-run
node admin.mjs CONFIG backup --apply
node admin.mjs CONFIG cleanup --apply
node admin.mjs CONFIG backup-list
node admin.mjs CONFIG restore ID --destination NEW_EMPTY_DIRECTORY
node admin.mjs CONFIG upgrade-prepare --current PROGRAM_DIRECTORY
node admin.mjs CONFIG upgrade-verified UPGRADE_DIRECTORY
node admin.mjs CONFIG upgrade-prune           # dry-run；--apply 才实际删除
```

普通代码更新：先通过原任务停止并确认唯一写入者退出，再运行 upgrade-prepare（只复制旧程序和私有配置），替换代码并用原任务启动。通过 manifest 身份/当前版本、核心 API 和数据验证后标记 upgrade-verified，自动保留最近 1 份且最多 7 天；过期后最后一份也删除。只有确实迁移数据时使用 `--migration schema|format|full`，不把例行程序更新当数据迁移。回退只恢复旧程序/必要配置，保留后来已确认写入。

恢复先到新目录完成完整性验证，确认身份、数据版本和以后写入范围后再停服务并按事故恢复操作切换；不覆盖当前数据试验。清理与提交共用队列，保护活跃传输和分页快照，最近上传宽限保留。过期增量返回 410，客户端改读当前全清单；旧 CAS 不能覆盖较新数据。同步冲突和客户端正式笔记不是缓存。
