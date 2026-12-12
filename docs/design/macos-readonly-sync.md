# macOS read-only synchronization

This document describes the current GET-only receiver, originally requested on 2026-11-26.
The user requested macOS v3 writing and two-way sync on 2026-12-11. That work is pending, and these
rules apply to the existing receive-only implementation. Windows/Android synchronization, server
state, conflicts and identities remain independent.

## Transport and configuration

Use the existing Mojian v1 manifest and immutable blob GET endpoints. The transport API has no
upload/commit operation. Each pass starts at the first configured address and falls back in exact
order for connection/service failures. Validate the expected workspace identity and nondecreasing
revision before accepting content; neither error permits route fallback. Redirects are refused.
Ordinary HTTPS uses system trust; a configured route pin must exactly match the SHA-256 of the
leaf certificate. Pins are request-local and do not install certificates or modify global trust.

Private per-library configuration is stored at
`~/Library/Application Support/Mojian/readonly-sync/<SHA256 of canonical root>.json`, mode 0600.
It contains `endpoint`, ordered `addresses`, `token`, `certificatePins`, `workspaceId`, `enabled`
and `allowInitialReplacement`. No credentials ship in the bundle or repository. Initial replacement
must be explicitly enabled for a known read-only copy. Existing writable/native-sync clones,
Syncthing-managed trees and symlinks are refused.

## Publication and recovery

`.mojian-sync/macos-readonly` owns a separate checkpoint, writer lock, incoming journal and
verified transfer files. It never borrows a Windows/Android device identity or checkpoint.
The first explicitly authorized receive preserves every replaced/deleted local file in
`recovery/<operationId>/<canonical path>`. Later unexpected local changes stop publication,
retaining both the local bytes and prepared server snapshot. Server-only deletions are applied;
unknown local files are never uploaded. Private/recovery files are excluded from discovery.

Downloads stream to disk and are verified with bounded buffers. Every required blob is complete
before journal publication. Preparation copies recovery/replacement files on the worker executor.
A short main-thread publication preflights file identity/size/time, publishes folders and verified
files, removes emptied folders and advances the checkpoint last. The journal retires only
after publication. Cancellation is honored before publication, never between its renames.
An interrupted batch replays without network before constructing a readable repository.
Already matching targets are complete; any other unexpected local hash stops replay.
If an in-session publication/reload fails, clear the bound model until replay/reload succeeds.

Read-only viewing and local preferences leave canonical note files alone. After a complete receive
the session resolves the browsed folder and the open page independently by ID across the full
library. A folder or page can move to another top-level folder and keep its identity. Rebinding
the same page after receipt keeps the viewport. Open/activation and a foreground timer request
one serialized receive pass. An inactive/closed client cancels networking while retaining the
journal and checkpoint.

A manifest with no live top-level folder can empty an established read-only copy only after a valid
device checkpoint. It must include at least one top-level non-hidden, non-v2 tombstone and have no
surviving non-hidden paths. Workspace, per-path versions and history still validate. The receiver
retains `.mojian` before deleting the last descriptor, so offline recovery and ordinary read-only
reopen can recognize the empty library. A blank manifest or a tombstone-only first receive cannot
initialize an empty copy.

## Verification

Tests cover GET-only live-service transfer, updates/deletions, duplicate hashes, initial recovery,
unexpected local changes, interrupted publication/offline replay, invalid paths, identity/rollback,
corrupt blobs, ordered fallback, repository reload, empty-library recovery and rejection of
unproven empty snapshots. Use isolated `/tmp/.agents` libraries for
write-path fixtures. Production acceptance additionally compares actual local file bytes to the
server manifest, opens the signed installed app and confirms its read-only synchronized status.
