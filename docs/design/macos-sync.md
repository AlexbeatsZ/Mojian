# macOS native HTTPS synchronization

The Mac 0.2.4 receiver implemented the read-only synchronization requested on 2026-11-26.
Version 0.3.0 added v3 folder-library reception. The 2026-12-11 request adds explicit two-way
activation and writable v3 libraries in 0.3.3. Mac continues to own its per-library credentials,
checkpoint, recovery records and device identity.

## Configuration and activation

The File menu imports a connection JSON through `连接同步服务…` and asks the user to confirm
`启用双向同步`. Import treats the configuration as pending and disabled until activation succeeds.
An existing connection without a `mode` is also pending. Upgrading or opening a library with an
existing receive-only configuration does not resume network checks or authorize writes. The
pending connection has its own `启用双向同步…` action. Existing activated connections require
their own verified `device.json` and checkpoint, bound to the canonical root, endpoint and workspace.

Activation accepts a dedicated v3 Mac library. It refuses paths through symlinks, Syncthing-managed
trees, copies carrying another client's native workspace or sync state, archive staging libraries
and retired `library.json` roots. Activating an existing Mac checkpoint requires the local
identities to match it exactly and validates the server before applying newer remote changes.
A fresh installation can activate an empty, recognized v3 library or a complete copy that
matches the server. A divergent copy requires review before activation. The first confirmed
baseline and validated folder tree precede creation of the Mac device ID and writable access.
Pausing an activated connection stops automatic network passes while local editing and saves
continue. Any pending local publication must still recover before an editable model loads.

The private connection stays at
`~/Library/Application Support/Mojian/readonly-sync/<SHA256 of canonical root>.json`, mode 0600.
The fields are `endpoint`, optional ordered `addresses`, `token`, optional `certificatePins`,
`workspaceId`, `enabled` and `mode`. The historic directory name keeps existing connection
references intact. Never include real credentials or diagnostic copies of this file in releases.

## Transport, publication and recovery

Use the existing v1 manifest and immutable blob GET, blob PUT and commit POST endpoints.
Each pass tries routes in configured order for connection or service failures and uses one
validated workspace for the pass. Content errors, an unexpected workspace or revision rollback
stop the operation. Redirects are refused. HTTPS uses system trust or the exact configured leaf
certificate pin for that route. Loopback HTTP is reserved for isolated tests.

Keep the checkpoint, device identity, lock, verified transfers, incoming journal, outbox and
recovery/conflict copies under `.mojian-sync/macos-readonly`. Preserve that location during upgrades.
Outgoing changes use the last acknowledged path versions, tombstones and immutable staged
blobs. Persist a stable operation ID before commit and retry that same operation when a response
is uncertain. A receipt only acknowledges its covered paths. The next manifest pass still checks
independent changes. A folder rename synchronizes its old and new paths together with affected
descendants, retaining folder and page IDs.

Downloads stream to disk and verify every required blob before publication. Prepare recovery and
replacement files on the worker executor. The AppKit publication gate flushes pending saves and
checks the editor and local mutation epoch. Publish the verified files, retain replaced or
removed bytes in private recovery storage, then advance the checkpoint and retire the journal.
Already matching targets count as complete during offline replay. Unexpected local bytes stop
the operation. A partial failure locks editing until local recovery and repository reload both
complete. An established copy may receive the final folder deletion only against valid v3 history
with a visible top-level tombstone and no remaining live visible paths. A blank manifest or
unproven first receive cannot initialize an empty copy. See `folder-library.md` for the local marker.

Where both devices change the same files, keep copies of the affected paths and directory/deletion
records. Conflict review lets the user keep this Mac's version or receive the server's version and
retains captured backups. Review resolution must recheck the recorded local and remote versions.
Clean browsing never saves canonical page content. Reload resolves the browsed folder and open page
independently by stable ID and keeps the viewport for the same page. Opening or activating the app,
the 30-second foreground timer and File → 立即同步 request one serialized active pass. An inactive
or closed window cancels network work and preserves its journals and checkpoint.

## Verification

Run `bash macos/tools/build.sh test` and exercise the signed bundle with a fixture server and independent
v3 libraries under `/tmp/.agents`. The packaged `--mac-sync-once` fixture requires an explicit
`--configuration` within that directory, accepts only loopback routes and uses `--activate-two-way`
for the activation step. Use generated data to verify that pending configuration cannot sync,
then verify download, upload, receipt handling, remote edits and rename propagation. Test results
belong in the monthly log. Enabling a real Mac library and checking live cross-device convergence
are separate user-directed actions.
