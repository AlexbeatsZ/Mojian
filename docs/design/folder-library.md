# Folder library (canonical format v3)

Read this before changing library loading/saving, page/section/notebook creation, rename, move,
delete, assets or synchronization paths on any client.

## Why

Until v2 the notebook/section hierarchy, titles, order and page appearance lived only in
`library.json`; the disk held `notebooks/<id>/pages/<page-id>.json` and `assets/<page-id>/`.
Nobody asked for that: it was an agent decision from the early Syncthing investigation. The user's
folders were invisible in a file manager, empty sections could not be synchronized, and every
structural edit rewrote one shared file, so two devices editing different sections conflicted on
`library.json`. Reference design: folder-based handwriting/note apps (Saber, GoodNotes export,
Obsidian): the file system is the hierarchy, a page is a file named by its title.

## Layout

```text
<library root>/
  .mojian/assets/<page-id>/<asset-name>      # page assets; never move when a page moves/renames
  <Folder title>/                            # any top-level folder
    .mojian-folder.json                      # {"version":3,"id":"…","sortKey":"…"}
    <Page title>.mojian                      # direct pages are allowed at every folder depth
    <Child folder>/                          # any nesting depth
      .mojian-folder.json
      <Page title>.mojian                    # page = file named by its title
      <Child folder>/ …
```

- The folder or file name is the title. There is no second copy of a title.
- Every folder, including a top-level folder, holds pages and child folders (user decision
  2026-12-03). The library root remains the container of visible top-level folders.
- Existing native notebook/section models use an invisible direct-page adapter whose section id
  equals its owning top-folder id. The v3 reader synthesizes it only for direct pages; creation
  may add it in memory. The writer omits the adapter folder placement and writes its pages
  beside that folder descriptor. It never creates a same-name or unarchived child folder.
  Keep this adapter hidden in navigation and folder destinations, while root-page destinations,
  page lookup, copy/delete, metadata, assets and synchronized readers must retain it.
- `.mojian-folder.json` holds the stable id and `sortKey`. A page file is
  `{"version":3,"id","sortKey","page":{createdAt, updatedAt, appearance, PDF fields…},"content":{revision, strokes…}}`.
  `page` (directory metadata) is always written before `content`, so listing a library parses each
  file only up to `content` instead of reading every stroke. Metadata edits rewrite `page`, page saves
  rewrite `content`; neither overwrites the other.
- Order uses fractional `sortKey` strings in each item (Figma/Notion style), not a shared order
  list, so two devices adding or reordering different items never edit the same file.
- Names that the file system or other devices cannot store (`\ / : * ? " < > |`, trailing space or
  dot, reserved Windows names) are replaced by the visually closest full-width characters when a
  title is entered; duplicate titles in one folder get ` (2)`, ` (3)`… as on Windows Explorer.
- New names retain at most 120 Unicode scalars of the title and fit the complete component,
  including the deduplication suffix and `.mojian`, in 240 UTF-16 units and 246 UTF-8 bytes.
  The UTF-8 margin fits the local `.previous` suffix within a 255-byte component. Temporary
  writes use short names. Adding or moving an item fails before touching files if its new
  relative path or folder descriptor would reach 1,000 UTF-16 units. Existing names stay in place
  on unrelated edits. The server and clients retain the existing wire policy and old tombstones.
- Device-local navigation tracks the selected folder and the open page separately. Resolve folder
  and page IDs across the library after rename, move or reload. When a top-level folder is nested or
  a child is promoted, keep the IDs and resolve their new containing top-level folder as needed.
  Legacy notebook and section IDs in link and clipboard records remain readable as location hints.
  Copying allocates independent IDs and page-owned assets.
- Root remains the container for visible folders. New pages and page paste require a real folder.
  Folder moves and copies may target another top-level folder, a child at any depth, or the root.
  Reject destinations equal to or beneath the source folder. A merge reparents the source contents
  before deleting the source. Find the current owner by ID before building disk paths.

## Synchronization

Uses file-sync-core 0.4.0 directory entries (`{hash:null, directory:true}`) like Shale protocol v2.
Versioned folders let empty folders, renames and deletes replicate. A rename removes the old paths
and adds the new paths of the folder and its descendants in one batch at any depth. A case-only
rename is applied locally as a rename. Open pages and assets follow their stable IDs.
Path policy accepts `.mojian/assets/<page-id>/<name>`, `.mojian-folder.json` and `*.mojian` below
any folder, plus folders. One invalid item is a failed item shown in the UI; others keep syncing.

## Empty libraries

Deleting the final top-level folder leaves the workspace empty and commits
a device-local `.mojian/empty-library` record with the exact text `empty-v3\n`. Its publication and
rollback belong to the structure transaction. Adding or successfully receiving live folders
clears the marker. The marker never synchronizes. Empty
directories without a valid workspace marker retain the existing explicit create/receive flow.

A synchronized empty workspace requires an established, valid checkpoint, at least one top-level
tombstone outside hidden paths and retired v2 path shapes, and no surviving visible v3 paths.
A version-zero, blank, malformed, or unproven manifest cannot empty or initialize a local copy.
Ordinary workspace/revision validation and the conflict, incoming and deferred receive barriers
still apply. macOS uses its independent checkpoint and keeps the normal `.mojian` directory
so the empty copy can reopen offline. See `native-sync.md` and `macos-sync.md` for each client's
activation and recovery rules.

## Local structure transactions (Windows and Android)

New folder-library writes record each same-volume move in `.mojian/structure-transaction/pending`
before mutating canonical paths. Each record carries a source and a destination. Windows also records
a file's volume, file identifier and size. Android records a streaming content digest only for freshly
generated files which rollback could discard. The digest is computed while writing the file, and is
stable across remounts and the delayed mtime changes observed on HyperOS. Existing Android page
contents do not need to be read for a rename: rollback moves the bytes back and stops if their old path
is occupied. A folder rename carries unchanged descendants in one move. Page assets keep their IDs and paths.

A change prepares rewritten files in the journal and moves old bytes to the ordinary `.mojian/previous`
location as part of the same transaction. Deleted pages and assets are moved before commit, including
assets nested under the page's ID. A surviving PDF page's source-owner assets stay in place. Moved
children are installed before committed folder cleanup. Files outside Mojian's managed set in a removed
folder are retained under `.mojian/structure-recovery`, together with the managed deletion recovery
copies Windows already retained. Android removes staged deleted data after successful publication.
Cleanup removes only entries in its saved list and preserves later unlisted files.

Once all moves are complete, renaming `pending` to `cleanup-<id>` is the commit point. Before it, a
failure reverses recorded moves in reverse order. Recovery also accepts a step whose move never
happened or was already undone, so another interruption while undoing can be retried. Paths are
relative to the workspace and cannot traverse a link, a retired v2 path, or the sync checkpoint.
An occupied restore path or identity mismatch keeps the journal and blocks new writes and outgoing
scans. Interactive editing resumes after local recovery and repository reload. Windows still reads
its older deletion journals using the existing v2-retirement rules. Old unjournaled
`.mojian-move-*` files lack destination/ownership information and the new recovery does not guess.

Journal bytes are flushed before their atomic rename. Android also flushes changed directories;
the Android 16 emulator shared-storage FUSE path passed a real process-termination test. Windows
requests same-volume write-through renames. The process-interruption tests exercise these operations;
durability across hardware power loss still depends on the volume honoring those operations.

## File-manager copies (Windows / Android)

The previously indexed path (or the oldest observed path on the first load) keeps the old
page ID. Each other `.mojian` file gets an independent ID and a byte copy of the original
page's assets. Image sources and attachments are checked before publishing the page ID.
A PDF source owned by the original page becomes owned by the copy. A PDF source shared
with another page keeps that owner's ID. When a page object reads that shared PDF by filename,
the copy also stores the source in its own asset directory for the object. Other metadata and
content carry forward.

A copy with a missing known attachment remains in its original file and appears as a
failed path in native sync. The existing page and independent sync paths stay available.
The writer reserves the copy's file name and defers moves or deletes that would affect it
or its asset owner while the attachment is missing. A reload after its missing attachment
appears retries adoption.

Only a duplicate triggers asset preparation. A device-local receipt under
`.mojian/duplicate-adoption` stages the assets and uses the local structure recovery barrier for
page writes, asset writes and incoming/outgoing sync. Reopening recovers structure moves first,
then duplicate receipts, before incoming replay and the full library reload. Android flushes the
directory entries and Windows requests write-through
for the same-volume renames. The receipt stores the copied file and its prior backup before either
visible name changes. The prepared current and previous files both carry the copy's new ID and
PDF owner. Assets publish first, then the matching previous file, and finally the current file.
If the interruption leaves the original copy at the same path and with the same bytes, recovery can
finish publishing the prepared current file. A corrupt current file can recover as the new ID from
its matching previous file. A valid external replacement stays in place. Recovery archives a
mismatched prepared backup, the preserved old bytes and any unowned assets under
`.mojian/duplicate-recovery`. The original page and its assets stay in place.

## Migration (v2 → v3)

No compatibility reader is kept (user rule): the canonical library is migrated once.
`tools/folder-library` converts a v2 tree into v3 (titles → names with the rules above, section
order → sortKey, page metadata into page files, assets → `.mojian/assets`) and verifies page count,
every page's content hash after removing moved metadata, and every asset digest. The live library
is migrated by one commit on the server, then every device upgrades to the v3 client and receives
it through ordinary sync. Order: upgrade the server path policy; confirm every device has
uploaded its pending edits; commit the migration (new files, folder items and tombstones for every
v2 path); upgrade every device immediately. An old client would apply the tombstones and empty
its library, and a v3 client cannot read v2, so the two must not run against one library at once.
The server keeps tombstones indefinitely, so the policy keeps accepting the v2 path shapes
(`library.json`, `notebooks/<id>/pages|assets/…`) as valid names; clients never create them.

### Device side

A device keeps its v2 files until its v3 client starts. Windows and Android then, offline and before
reading the library, move `library.json` and `notebooks/` into `.mojian/legacy-v2/<UTC time>/`
(never deleted). Files whose bytes differ from the last synchronized version are listed in
`unsynced.txt` there and shown on screen: those edits never reached the server. The library is then
empty, so the app shows a receiving screen, runs one sync and opens when the folders arrived; a
failure shows its reason with a retry button. A v2 library without sync state is refused with a
pointer to `tools/folder-library` instead of being moved. v3 clients never plan, upload or receive a
v2 path, so an un-migrated server cannot be damaged by them.

The earlier Mac receive-only client applied the v3 migration commit, preserved replaced v2
files in its recovery folder and removed directories once their synchronized content was gone.
Mac 0.3.3 opens v3 libraries. Two-way activation requires an eligible v3 root and a confirmed
baseline, as described in `macos-sync.md`.

A page file whose head cannot be read keeps its place through the head of its previous version
(`.mojian/previous`), and loading the page recovers the content from there, on every client.


### Editor save conflicts

A save never refuses (user rule, 2026-11-28, after a tablet kept refusing every save of a homework page). Both
clients remember the content the open document derives from (Android: the loaded/saved content; Windows: a content
hash per loaded/saved stamp). When the page file changed under the editor:

- content equal to that base (a head-only rewrite such as a sync merge raising `sheetCount`, or only `revision`/
  `updatedAt`): the disk head is kept and the editor's content is saved, silently;
- content different: the disk version is copied to `.mojian-sync/editor-conflicts/<id>/other.mojian` (never synced; a
  second displaced version of the same page is merged in with the BOTH union), the editor's version is saved, and the
  page appears in the same conflict review (M/A/D, red/green/yellow preview). Choices: keep this device's file, take
  the displaced version, or keep both items of each. A page deleted while it changed under the device is kept the
  same way. Library structure edits (folder add/rename/remove by another device) are still refused until reload.

Failure that led here: the Android sync merged an open page (head only) without updating the editor's identity, so
every later save was refused and the strokes stayed only in memory; the refusal path never offered the review.

- A page file this store never read is not a refusal either (Android removed "Load the page before modifying it" in
  0.8.2): it goes through the same comparison. Disk content without strokes and objects is blank and never a conflict
  (both clients), since the library writes such a file for every new page.
- When the library writes a new page's file, the open document always follows from the staged path, also when nothing
  was staged yet. Android tracks "loaded but no file yet" as a `null` stamp: move it with `containsKey`, not by value.

Second failure (2026-11-29, tablet 0.8.1): a new page was opened before its first stroke, the library then wrote the
blank `作业 7.mojian`, the move was skipped because no staged file existed, and every save was refused.

### Android single-device editing during sync (0.9.13)

A single online writer must be able to create pages, grow A4 sheets and keep writing while uploads
complete without producing editor or transport conflicts. The write queue saves detached snapshots.
After a metadata-only timestamp change, a background poll can advance the observed stamp while the
live editor retains its original stamp. A local sheet-count rewrite then replaces the file and can
drop that original stamp. Comparing the newly edited JSON against the re-parsed previous save can
produce a false conflict, including when float coordinates have been serialized.

Keep the last loaded or saved content fingerprint with the repository's file identity. Carry it
through local header rewrites only after checking the journal's previous file against the known
identity. For a pure move check the moved file. Use the repository stamp for a matching snapshot
baseline and still verify the physical file or its digest. Preserve a genuinely displaced version
for review. Never infer ownership from network availability or suppress conflict notifications.

Run `NativeSyncWireContractTest.singleOnlineWriterGrowsSheetsAndCreatesPagesWithoutConflicts`
and `SharedWorkspaceTest.sheetGrowthDoesNotAdoptAnotherWritersInkAsTheEditorBaseline` with the
regular JVM suite. The former saves ink before the header upload receipt reaches the client and
checks alerts, both conflict stores, reopened ink, sheet counts and server hashes. The latter
replaces the file with different ink of the same size and timestamp just before growth.

## Inline page title (2026-12-06)

Clicking the visible page title opens a single-line native text field at the title's document position. Enter or
leaving the field commits through the same page rename/folder store path as navigation rename; blank input retains
the previous title. Windows Escape cancels. The file name remains the sole canonical title, assets keep page IDs,
and conflict-review pages cannot rename. The editor is display-only chrome and does not add a second text object.

Windows page and folder renames save pending content from both open panes against their existing paths,
including edits whose debounce has not yet submitted a snapshot. The store commits a candidate library
before updating the live titles. Both canvases keep their bound documents, history and viewport.
