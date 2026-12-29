# Native HTTPS synchronization

Windows, Android and macOS offer opt-in native synchronization for v3 folder libraries.
macOS added two-way synchronization in version 0.3.3.
The original Windows/Android service dates to 2026-10-28. The user retired the old Syncthing
Mojian libraries on 2026-11-23. This document describes the common transport and Windows/Android
implementation. See `macos-sync.md` for the Mac activation, private checkpoint and recovery,
`sync-server/PROTOCOL.md` for the v1 wire contract, and `sync-server/README.md` for operator setup
and isolated tests. iOS/iPadOS is retired.

## Sakura shared ingress (2026-10-28)

Windows/Android now prefill `https://cdn.u3146344.nyat.app:63573/mojian-sync/v1/`.
The hostname uses the existing Sakura Web public endpoint with certificate-verifiable HTTPS;
no access token is embedded and sync remains disabled by default. Android workspace selection is explicit; see
`android-folder-selection.md`.

Read-only ROG inspection found that port 18781 is already the Dayweave shared gateway, which
delegates subscription routes to 18782 and fixed Dayweave routes to 49732. Never replace it with
the Mojian backend or restart SakuraFrpService. The prepared `shared-gateway.mjs` wrapper imports
the original gateway module and delegates every non-Mojian request to its unchanged handler.
Only exact v1 manifest/commit/blob paths are forwarded to the dedicated loopback backend on
18742, retaining Authorization and streaming uploads up to the backend limits.

`sync-server/ops/install-rog.ps1` is prepare-only unless `-Apply` is explicitly supplied. Actual
application requires user confirmation for a new startup task and restarting the shared gateway.
It creates a private token/data directory with restricted ACL, saves the old gateway task XML,
starts `MojianNativeSync`, then changes only the gateway task action. A gateway-task update
exception restores its original action. Post-start public TLS/auth/round-trip and unchanged-route
checks remain separate acceptance requirements. No current library is seeded automatically.

The user explicitly authorized deployment on 2026-10-28. `MojianNativeSync` and the gateway
wrapper are running on ROG; the Sakura service, publisher task and existing data are unchanged.
The backend/private configuration lives under the ROG Mojian checkout's `.local/native-sync/`.
Public verification first used a disposable backend under `%TEMP%/.agents/`, not the production
data root. All 24 real Windows client scenarios passed through the certificate-verified public
URL. Eight subscription responses remained byte-identical and invalid Dayweave usage requests
were rejected identically through the gateway and its loopback service. An opt-in JVM test of
the actual Android client/HTTP transport also passed upload, receive, return edit and tombstone
through the public URL. Production was restored to its untouched data root (revision 0/files 0)
after testing; temporary test backend data was not promoted. Physical Android and live-library
adoption remain separate from these transport checks.

## Native-only library names (2026-11-23)

The user requested keeping only native-sync libraries on every device and naming them `Mojian`.
OMEN now selects `C:/Users/Meta/Documents/Mojian`; K70 and liuqin select
`/storage/emulated/0/Documents/Mojian`. These are the existing native libraries renamed in place,
including `.mojian-native-workspace` and `.mojian-sync`; the abandoned Syncthing directories and
the temporary retired copies were deleted. No old pages were merged back.

Native configuration files are keyed by the full local path: Windows hashes its uppercased
full path and Android hashes its canonical path. A folder rename must also relocate that private
configuration file and update the selected-root preference (including the Windows preference
recovery copy). Windows `state.json.conflictDirectory` is absolute and must be rewritten to the
new prefix; incoming/outbox file paths are relative and their operation bodies stay unchanged.
The native marker, device/workspace IDs, endpoint, token, address order, certificate pins and
checkpoint entries were preserved. Do not reset sync state to rename a library.

K70 0.7.36 and liuqin 0.7.41 reopened from the new root. Both checkpoints match the live ROG
manifest: revision1348,1923entries, same workspace ID; neither has an active incoming/outbox/
conflict marker. K70 visually shows existing ink and native synced status. liuqin was locked
(screen-off screenshot), so post-rename visual acceptance is unverified.

OMEN 0.7.38 had an existing pending incoming journal (revision1348,7files) and one manual
conflict on `page-33b83ffa0ac643e688dcaeaf26c2577c.json`; its pre-rename checkpoint was1146.
Those records and recovery copies remain; renaming is not conflict resolution. The active
conflict-directory pointer now references the retained `Mojian` root.

At the 2026-11-26 Mac rollout, `~/Documents/Mojian` was a dedicated copy with no
Syncthing registration. The receive-only Mac client used its own checkpoint and uploaded nothing.
The newer Mac client requires explicit activation to edit or synchronize that copy in both
directions. ROG was backend-only in this rollout. Its `MojianNativeSync` configuration and data
stayed under `%LOCALAPPDATA%/MojianServices/.local/native-sync`.

## Workspace and credentials

### Ordered server addresses

Windows and Android settings accept one HTTPS address per line. Bare `IP:port` entries gain
`https://` and `/mojian-sync/v1/`. Preserve the user's exact order, including repeated addresses;
do not classify, race, rank or remember a preferred route. Each foreground pass starts at the
first address and advances after a connection/timeout/TLS/HTTP service failure. A successful route
handles the rest of that pass. Cancellation stops immediately. Conflicts, malformed content,
different workspace identity, revision rollback and local storage errors stop the pass rather
than looking for another server which might accept an unsafe write.

Addresses are routes to one backend, not independently writable replicas. The existing `endpoint`
remains the stable checkpoint binding for compatibility; optional `addresses` selects the routes.
Missing `addresses` means the original single endpoint. Reordering/editing the list does not reset
device ID, checkpoint, incoming journal or outbox. Before an uncertain commit is replayed through
another route, validate that route's manifest identity/revision. Retain the original operation ID
and body so a lost receipt cannot become a second mutation. Each connection has a five-second
connect budget; Windows manifest headers have an eight-second probe budget. No global proxy
settings are modified; these explicit server requests connect to their configured destinations.

Mac 0.4.1 can temporarily reuse a verified fallback within one open library. Windows and
Android address selection is unchanged. See macos-sync.md for the Mac retry window.

An optional `directTls` listener in the ROG backend serves the same request handler and data root
on port 18743. The existing loopback 18742 and Sakura gateway remain unchanged. User-specific
self-signed listener certificates can be trusted by an exact SHA-256 leaf fingerprint stored in
private `certificatePins` for that address; validity and hostname checks remain mandatory. No
global trust-store installation or accept-all verifier is used. Ordinary public HTTPS retains
system certificate trust. Changing/renewing a pinned certificate requires updating that private
trust entry; no key, token or user certificate is embedded in source or release artifacts.
Server 0.4.2 supports an additional exact DNS SNI identity on that same listener for Mac.
The IP certificate remains the default for existing pinned clients. See sync-server/README.md.

- The existing workspace remains authoritative until the user explicitly creates/selects a
  dedicated clone. A new `.mojian-native-workspace` marker identifies the clone. Reject existing
  destinations, source descendants, links/junctions and detected Syncthing folder boundaries.
  A failed clone is not activated. No code discovers or rewrites an existing server configuration.
- Syncthing and native sync must never operate on the same tree. The user explicitly removed
  the abandoned Syncthing libraries on 2026-11-23. Keep unrelated Syncthing folders/settings
  untouched and do not register the retained native library. Keep `.stfolder` checks during
  native clone selection and scans even after the Android Syncthing-specific controls are removed.
  Detection covers paths carrying a marker.
- Credentials are local app settings, outside the synchronized tree. Never commit, embed in
  exports or log them. HTTPS is required; loopback HTTP is permitted only for local tests.
  Redirects are disabled so Authorization cannot silently follow another endpoint.
- Seed one device first. Once it reports synchronized, configure the other dedicated copies.
  Independently initialized libraries are not automatically merged by notebook title.

## Local-first lifecycle

Viewport browsing is device-local. Pan/zoom never grows persisted A4 sheets, rewrites page
content, increments content revisions or reports a local upload. Windows keeps per-page views
in the unsynchronized workspace settings; legacy page `viewport` JSON stays unchanged during
later content saves. Android keeps its independent page viewport memory. Navigation/shutdown
flush pending content saves without manufacturing new page revisions for clean documents;
unchanged library saves do not write or emit local-save notifications. Foreground periodic
manifest checks still receive changes from other devices even when there are no local edits.
The compact status is anchored at the canvas bottom-right; save failures appear above it.
That overlay is display-only on both clients: it never consumes taps, stylus hover or other
pointer input, and never opens configuration. Windows marks it `IsHitTestVisible="False"`;
Android uses `PassiveStatusView` (no click listener, no tooltip, touch/hover dispatch returns
false). Do not add a tooltip on Android: a tooltip alone makes the view consume touches.
On Android 0.9.8 the successful canvas status is `本轮已同步`. Route choice belongs to the
transport and the ordered addresses in settings.
Android 0.9.17 keeps routine connection attempts and manifest checks in logcat during
foreground polling. Only transfers still active after 500 ms show intermediate progress.
Final results cancel pending progress. First receive retains detailed progress. Build the
conflict page index on the sync worker when the review changes. Binary assets alone mark
a page M, and the page file takes precedence. Look up the library-wide page ID after moves.
Configuration (addresses, token, enable switch, dedicated clone) lives only in settings:
Windows Backstage `原生同步设置`, Android `选项 → 常规 → 同步 → 原生 HTTPS 同步` (also the
left `同步` entry). Android keeps ordinary note-folder selection, reloading and permissions
in those settings after retiring the Syncthing-specific actions. Mac settings use the File menu
and retain their separate explicit activation. See `macos-sync.md`.

Successful page/library persistence precedes synchronization. A disconnected device remains
editable, and the next foreground pass discovers durable local changes. Windows activation
and Android resume trigger a check; foreground timers and successful-save notifications request
further passes. Only one pass runs per client. Pausing/closing cancels future network work;
there is no exit-time upload guarantee, background service or requirement for Tailscale.

Content hashes are cached using file identity, modification time and length. New/changed files
are verified while copying immutable staged blobs; the initial scan still reads the whole
library. Same-size edits that deliberately preserve every cache key are outside this shortcut's
detection contract. Mutation barriers invalidate an in-progress local snapshot instead of
publishing an inconsistent library during multi-file navigation/deletion operations. Windows
and Android also check the pending folder mutation journal on disk, so the epoch cannot admit a
scan or publish a prepared snapshot after an interrupted write even when no mutation is active.
Apply local folder recovery first when opening a workspace. Incoming publication checks the same
journal under the workspace gate. When an open workspace is locked for recovery, publishing
outgoing snapshots and editing remain paused until the repository reload succeeds. The journal
and its cleanup/archive paths are device-local and excluded from sync.

## Commit, deletion and uncertain requests

The server stores immutable SHA-256 blobs and one versioned manifest. A commit supplies exact
per-path expected versions and an operation ID. All changes succeed together or none do.
Deletion creates a retained tombstone; a stale device cannot resurrect it by assuming absence
means version zero. A blob upload alone never makes a note visible.

Before POST, clients persist an outbox with immutable content and a stable operation ID.
After a lost response or process termination, retry the same request. The server returns its
original immutable receipt, even after later commits; clients acknowledge only affected paths
after validating that receipt. Never discard an uncertain outbox or manufacture a new ID to
turn a rejected request into an overwrite.

Staged transfer blobs only back the outbox, incoming journal and conflict capture. After a
pass with no remaining outbox, incoming journal or conflict, Windows deletes
`.mojian-sync/blobs` contents (best effort) and Android clears `.mojian-sync/transfer`; the
next pass stages new snapshots again. Before this rule Windows retained every snapshot
(5.3 GB / 2200 files on OMEN by 2026-11-02).

## Incoming publication and recovery

Download/verify blobs and persist an incoming journal before changing formal files. Preparation
and large-file copies run on a worker. The foreground idle gate refuses application while input,
unsaved content, page loading, failed saves or navigation mutations are active. Publish assets
and page files before `library.json`, then reload the active repository and preserve local view
location. Final stat/rename work still grows with the number of changed files.

Individual replacements are atomic; an entire local batch is not a filesystem transaction.
An I/O failure or killed process can leave some target files replaced. The journal and immutable
blobs make replay idempotent: an already-matching target is complete, unchanged old targets are
replaced, and unexpected edits are preserved as conflicts. Recover this journal **without
network access, before loading an editable library**. A failure during an existing session also
locks editing until complete local recovery. Do not continue with a partially refreshed model.

Both sides of a conflict and deletion metadata are retained under `.mojian-sync/conflicts`.
Conflicts block synchronization across restart. Before a path becomes a conflict, both clients
try the JSON three-way merge below; anything it cannot merge is preserved for reviewed resolution.

### Receiving the final folder deletion

Windows and Android may reopen a synchronized empty library when the native workspace marker and
device checkpoint validate, there is no unresolved conflict or incoming/deferred publication, and
the checkpoint records a non-hidden, non-legacy top-level tombstone with no remaining live visible
v3 paths. A tombstone has no type on the wire. Retired v2 records cannot establish the history of a
v3 folder. The device-local last-folder marker uses the ordinary structure transaction and stays
outside sync. See `folder-library.md` for the marker and `macos-sync.md` for AppKit's
separate checkpoint and writable library recovery.

### JSON three-way merge (0.7.40)

Byte hashes alone turned re-encodings into conflicts: materialized default fields (11-08),
`points` versus `pointsCoded` (11-22) and resaves that only bump `revision`/`updatedAt`.
For a `.json` path with base, local and remote bytes (each ≤ 24 MiB Android, 64 MiB Windows),
`NativeSyncMerge` (Kotlin/C#, same rules, `shared/fixtures/json-merge.json`) merges the parsed
documents against the base blob downloaded from the server:
- Objects merge per key; arrays whose items all have unique string ids merge per item (strokes,
  textItems, notebooks/sections/pages), so each device's added strokes are kept. Order follows the
  remote array; a local addition is inserted after its nearest local predecessor.
- In `strokes`, an item removed on one side stays removed if the other side left it semantically
  unchanged. A legacy `points` array is equivalent to the exact `pointsCoded` output of the
  shared quantizer. Missing `stabilityPercent` and `strokeUnitLengthCm` match explicit 50 and 0
  respectively, as defined by both reader defaults. Unknown fields, a divergent sample edit
  or a nondefault setting remain reviewable. Merging retains one original point representation.
- Delete-versus-edit is a conflict when equivalence cannot be established.
- `revision`, `sheetCount`, `infiniteWidth/Height` take the larger value; `updatedAt` the later.
  Numbers compare by value. Arrays without ids (points) compare whole.
- If the result equals the remote document apart from `revision`/`updatedAt`, the device simply
  receives the remote bytes. Otherwise the result gets revision+1 and a new `updatedAt`, is staged
  as a blob and written through the incoming journal (`content` field) with the remote entry as the
  new base; the next pass uploads it through normal CAS.
Same-field edits of the same item and malformed/oversized JSON remain manual conflicts. Deleting checkpoint
or journal files to clear a warning is not a supported recovery procedure.

### Conflict review (engine 0.7.40, UI 0.7.43)

What the JSON merge cannot settle is reviewed per file, like Shale's sync review (VS Code style).
Engine API, same on both clients and covered by `shared/fixtures/json-review.json`:
- `conflictReview()` / `ConflictReview()`: each conflicted path with the action taking the server's
  version would have here (add/delete/modify), the preserved local/remote copies, and for JSON an
  id-item summary (only local, only server, or changed on both).
- `resolveConflicts(choices)` / `ResolveConflictsAsync`: per path LOCAL (keep this device's file,
  uploaded next pass), REMOTE (publish the server's copy through the incoming journal) or BOTH
  (`NativeSyncMerge.union`: every id item of both versions, same item keeps local; revision+1).
  A subset may be resolved; the rest stay in the conflict. Refused if the local file changed after
  the conflict was recorded. When nothing remains the conflict marker is cleared and sync resumes.
The Windows/Android tree marks affected pages with M/A/D (yellow for modifications, green for
server additions, red for server deletions). The label and marker stay readable against both idle
and selected row backgrounds. A page-file conflict takes precedence over an asset-only conflict,
which uses M at the page row. The `同步冲突` group lists all conflicted paths, including assets and
pages that cannot be opened. Its entries open the affected page or an explicit review dialog.
The bottom-right `同步冲突 N` status is display-only.

A conflicted page shows counts and available resolution actions. The canvas previews server-only
strokes in green, local-only strokes in red and the local version of strokes changed on both
sides in yellow. The page stays available for scrolling and zooming while editing, appearance,
undo, paste and other writers remain locked. Choosing the server copy requires an explicit
destructive confirmation when it deletes the file or discards items unique to the local version.
After resolution, reload through the existing incoming-application barrier and resume sync.

The v2 `library.json` conflict used a directory review entry and required resolving that index
before accepting deletion of a page it still listed. The v3 clients retire those records under
the rules below. Current non-page conflicts still use the review dialog.

### Historical default fields and conflict recovery

The 2026-11-08 OMEN incident demonstrated that a save can materialize default stability/unit
fields on otherwise identical old strokes. Byte-level hashing then treats the serialized page
as changed. A remote erasure of the same page creates a conflict that blocks the whole library,
including unrelated incoming content. Historical round-trip stability and dependency-safe
conflict handling remain product work. Incident evidence is in the November log.

Reviewed recovery must retain current local, remote and resolved copies plus the original
checkpoint/outbox. Validate changes against the common base, honor remote tombstones, and
acknowledge only explicitly reviewed paths. Preserve device/workspace identities and every
other baseline. An uncertain submitted operation must be reconciled before changing its outbox.
Resume through the existing client/CAS/journal flow and verify a second settled pass.

## Server and verification boundaries

The independent `sync-server-v*` server release bundles a pinned version of
`@alexbeatsz/file-sync-core`. Mojian retains `validPath`, manifest policy, namespace,
token validation, configured HTTP/TLS listeners and gateway adapters. The shared core
owns persistence, blobs, CAS and durable replay; it does not merge product identities,
processes or data roots. The old manifest/state/receipt layout and v1 wire contract are
unchanged. `BUILD-INFO.json` records the source commit and locked core dependency.
Unpacked server ZIPs run with existing Node 22+ and include their core runtime, without
npm install or the desktop/mobile projects. `run-configured.mjs` remains compatible
with the existing ROG configuration and drains its TLS listener before closing the core.

The independent Node service binds loopback. Persistent blobs, manifest, tombstones and
operation receipts belong in a dedicated data root, backed up together. HTTPS ingress,
SakuraFRP/reverse proxy, credentials, service installation and ROG deployment remain separate
operator configuration. No current library or host service is migrated by building the code.

V1 intentionally has no receipt/blob/tombstone garbage collection, multi-user account service,
end-to-end encryption or simultaneous handwriting merge. Monitor storage capacity. Local
protocol tests and build results do not establish public TLS/proxy reachability or physical
Android acceptance; record those layers independently in the delivery log.

A file-manager copy waiting for an attachment uses the ordinary failed-path hold. Its acknowledged
server entry is retained and its own path is skipped while independent pages and assets synchronize.
An interrupted copy publication must recover during the library read before the next outgoing scan.
See [Folder library](folder-library.md#file-manager-copies-windows--android).

### Dependency groups and durable review (0.7.44)

The local and remote indexes link each page with its assets and any shared PDF
source owner. Membership and reference changes link the affected groups to
`library.json`. An unreadable index forces conservative grouping. A changed
local precondition during replay preserves both sides. Unrelated compatible
groups may publish and acknowledge their own remote versions. A held group whose replacement is visible is restored to the pre-publication
version using its verified recovery copy. A missing recovery copy keeps the
blocking `incoming.json`. If nothing from a blocked group was applied, its journal is renamed
atomically to `deferred-incoming.json` so the library can open for review.
The periodic pass holds deferred groups while syncing independent groups.

Each user choice merges into the durable journal before any file or checkpoint
changes. The journal records reviewed paths and the LOCAL/REMOTE/merged result,
then replays without network, clears only settled conflict markers, and retires
the journal last. Older journals lacking the optional choice fields replay as
ordinary receives. The complete remote discovery cursor is independent of a
deferred file's applied checkpoint.


## Expired server merge ancestors (0.7.45)

Server history is bounded independently of current path versions and DR. Android and Windows treat an HTTP404 only for the optional old merge ancestor as an unavailable automatic merge: preserve current local/remote bytes as an explicit conflict and continue unrelated dependency groups. An unavailable current remote target, authentication/transport failure or corrupt local recovery still fails its ordinary protected path. Android uses a dedicated blob-missing exception so ordered address fallback does not consume all routes on a confirmed missing historical digest. Do not treat arbitrary I/O errors as permission to merge without a base.

## Retired v2 records (2026-12-07)

OMEN skipped 0.8.x and first opened the v3 library with 0.9.2. After retirement moved `notebooks/`
aside, deletion-transaction recovery treated v2-era `.mojian-deletions.previous` folders (written
before the `committed` mark existed) as interrupted and copied 101 long-deleted v2 files back into
`notebooks/`. The folder library adopted it as a folder and sync published 50 `.mojian-folder.json`
descriptors (rev2561). Its 11-22 conflict on a v2 page also stayed active although v2 paths are no
longer synchronized. Rules: deletion recovery never restores a v2-shaped path; once no v2 layout
remains, conflict paths and deferred receipts on v2 paths are dropped (both versions stay in the
conflict folder and `.mojian/legacy-v2`; a deferred v2 receipt must never be replayed).
The v2 root `settings.json` (same fields as its migrated `.mojian/workspace-settings.json`) is
retired too: left at the root it is "not a page or attachment", so every pass reported one failure
and OMEN never recorded a complete sync after 11-21.

## Busy editor must not starve outgoing new pages (2026-12-06)

Previously a received batch refused by the idle callback stayed in `incoming.json`; each subsequent pass retried
that batch first and returned, starving all later uploads (including a newly added page). Windows additionally
refused to begin any synchronization while a TextBox had focus. A periodic tick cannot solve this dependency cycle.

A wholly unpublished batch whose disk identities still equal every expected identity may be moved to
`deferred-incoming.json` with `waitingForIdle=true`. Its exact paths remain held; unrelated saved pages continue
uploading. Every later pass retries it before scanning, and offline startup recovery can explicitly promote it.
Conflict groups still retain their review/dependency isolation. Once any file is published, or a publication/reload
throws, the recovery journal stays in `incoming.json`; editing must not open against a partial batch. The boolean
callback must execute the action synchronously or return false. Recovery-only calls never defer an idle refusal.

Android saves carry a monotonically increasing request generation: a save arriving during an active pass schedules
another pass after completion. Windows permits outgoing work while typing and retains the idle gate only around
incoming publication. Regression coverage on both clients holds reception busy, adds/uploads another page, then
releases reception and verifies the remote page. Existing partial-publication/restart/offline/conflict tests remain.
