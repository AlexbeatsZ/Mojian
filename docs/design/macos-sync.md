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
a matching `device.json` and checkpoint. From 0.4.2, sync identity consists of the configured
endpoint, workspace ID and device ID. Opening an enabled library starts synchronization automatically.
Ignore legacy root paths, mount device numbers and directory inodes without rewriting the receipt.
A copy may use the same identity when configured for the same service and workspace. Users choose
the connection for each copy. Connection credentials remain outside the library and are looked up
by canonical path. The lock still excludes simultaneous writers to the same folder.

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
Each open library initially tries the configured order. A route with a validated manifest
is tried first for ten minutes, then the original order is retried. Failover still checks the
remaining routes in order on connection or service failure, validating the workspace every pass.
Content errors, an unexpected workspace or revision rollback
stop the operation. Redirects are refused. HTTPS uses system trust or the exact configured leaf
certificate pin for that route. Loopback HTTP is reserved for isolated tests.

A standalone command-line TLS probe can accept a private anchor while the signed application
rejects a public-style DNS name under App Transport Security. For a private host use its
existing local name resolving to the peer, with matching DNS SAN, SNI and per-address pin.
Confirm the chosen route in the signed application's Sync log. Keep system trust and
App Transport Security unchanged.

Keep the checkpoint, device identity, lock, verified transfers, incoming journal, outbox and
recovery/conflict copies under `.mojian-sync/macos-readonly`. Preserve that location during upgrades.
Outgoing changes use the last acknowledged path versions, tombstones and immutable staged
blobs. Persist a stable operation ID before commit and retry that same operation when a response
is uncertain. A receipt only acknowledges its covered paths. The next manifest pass still checks
independent changes. A folder rename synchronizes its old and new paths together with affected
descendants, retaining folder and page IDs.

Download up to three distinct hashes concurrently into the verified cache. Publish only
verified bytes. In a clean, ordinary receive of independent page files, the first completed
page can publish separately if its remote version is unique among changes. Existing pages
must retain their ID. Initial reception, pending receipts, assets, deletes, folder changes,
and conflict resolution skip this optimization. A separate incoming journal covers that
page. A partial checkpoint keeps the old entries for unreceived paths and sets receiptOnly.
Keep other in-flight blobs, rescan and check identities before applying the remainder. If
interrupted, recover any journal offline and resume from the partial checkpoint. A complete
pass clears receiptOnly. Never use the revision alone to skip the local scan or assume success.

Prepare recovery and replacement files on the worker executor. The AppKit publication gate flushes pending saves and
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
File → 立即同步, local saves (two-second debounce) and the 30-second timer request a
serialized pass. An open library keeps polling when inactive, hidden or minimized. Switching
apps leaves work running. Pause or close stops network work and preserves recovery records.
The status badge reports route, verification, transfers and publication. Unified log category
Sync records route index, foreground/background and pending count without names or credentials.

## Verification

Run `bash macos/tools/build.sh test` and exercise the signed bundle with a fixture server and independent
v3 libraries under `/tmp/.agents`. The packaged `--mac-sync-once` fixture requires an explicit
`--configuration` within that directory, accepts only loopback routes and uses `--activate-two-way`
for the activation step. Use generated data to verify that pending configuration cannot sync,
then verify download, upload, receipt handling, remote edits and rename propagation. Test results
belong in the monthly log. Enabling a real Mac library and checking live cross-device convergence
are separate user-directed actions.
