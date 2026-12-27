using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Notein_win.Models;

namespace Notein_win.Services;

/// <summary>
/// The v3 folder library (docs/design/folder-library.md): notebooks and sections are real folders, a page is
/// <c>&lt;title&gt;.mojian</c>, assets live in <c>.mojian/assets/&lt;page-id&gt;</c>. The public API stays keyed by
/// notebook/page ids; an id-to-path index built from the folder tree resolves every location.
/// </summary>
public sealed class WorkspaceStore
{
    private readonly Dictionary<string, (long Length, long Modified)?> _observedFiles = new();
    private readonly object _sync;
    private readonly Dictionary<string, HashSet<string?>> _localVersions = new();
    private Index _index = new();
    private bool _indexed;
    private string? _snapshot;
    private string? _structure;

    private sealed class Index
    {
        public Dictionary<string, string> Folders { get; } = new();       // notebook/section id -> relative folder
        public Dictionary<string, string> Pages { get; } = new();         // page id -> relative file
        public Dictionary<string, string> Keys { get; } = new();          // item id -> sortKey
        public Dictionary<string, string> PageMeta { get; } = new();      // page id -> "page" JSON as stored
        public Dictionary<string, string> PageRaw { get; } = new();       // page id -> "page" object text exactly as on disk
        public Dictionary<string, string> FolderMeta { get; } = new();    // folder id -> descriptor extras JSON
        public Dictionary<string, string> PageOwner { get; } = new();     // page id -> notebook id
        public Dictionary<string, NotePage> PageObjects { get; } = new(); // relative page file -> loaded page
        public Dictionary<string, string> DeferredDuplicates { get; } = new(StringComparer.Ordinal);
        public HashSet<string> DeferredDuplicateOwners { get; } = new(StringComparer.Ordinal);
        public List<(string Path, string OriginalId)> Duplicates { get; } = new();

        public Index CopyForMutation()
        {
            var copy = new Index();
            Copy(Folders, copy.Folders); Copy(Pages, copy.Pages); Copy(Keys, copy.Keys);
            Copy(PageMeta, copy.PageMeta); Copy(PageRaw, copy.PageRaw); Copy(FolderMeta, copy.FolderMeta); Copy(PageOwner, copy.PageOwner);
            Copy(DeferredDuplicates, copy.DeferredDuplicates);
            copy.DeferredDuplicateOwners.UnionWith(DeferredDuplicateOwners);
            return copy;

            static void Copy(Dictionary<string, string> source, Dictionary<string, string> destination)
            {
                foreach (var pair in source) destination.Add(pair.Key, pair.Value);
            }
        }
    }

    private static string? PageStamp(string path) => Stamp(path) is { } stamp ? $"{stamp.Length}:{stamp.Modified}" : null;
    private static (long Length, long Modified)? Stamp(string path) => File.Exists(path)
        ? (new FileInfo(path).Length, File.GetLastWriteTimeUtc(path).Ticks) : null;
    private void Observe(string path) { lock (_sync) _observedFiles[path] = Stamp(path); }
    /// <summary>Versions an editor save or deletion displaced, awaiting the user's choice in the conflict review.</summary>
    public EditorConflictStore EditorConflicts => _editorConflicts ??= new EditorConflictStore(RootDirectory);
    private EditorConflictStore? _editorConflicts;
    private bool _conflictPending;
    private void RaisePendingConflicts()
    {
        bool raise;
        lock (_sync) { raise = _conflictPending; _conflictPending = false; }
        if (raise) EditorConflictRecorded?.Invoke();
    }
    /// <summary>Raised (outside the store lock) after a displaced version was kept for review.</summary>
    public event Action? EditorConflictRecorded;
    // Page path -> (stamp a document was loaded or saved at -> SHA-256 of its content). A save compares the disk content with
    // the version its document derives from: a head-only rewrite by another writer is no conflict, an older document is.
    private readonly Dictionary<string, Dictionary<string, string>> _versionHashes = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string> _lastContentHashes = new(StringComparer.Ordinal);
    private void RememberVersion(string path, string? stamp, string hash)
    {
        _lastContentHashes[path] = hash;
        if (stamp == null) return;
        if (!_versionHashes.TryGetValue(path, out var versions)) _versionHashes[path] = versions = new(StringComparer.Ordinal);
        if (versions.Count >= 64 && !versions.ContainsKey(stamp))
        {
            var oldest = versions.Keys.FirstOrDefault();
            if (oldest != null) versions.Remove(oldest);
        }
        versions[stamp] = hash;
    }
    private static string ContentHash(ReadOnlySpan<byte> content) => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(content));
    private string RelativePath(string path) => Path.GetRelativePath(RootDirectory, path).Replace('\\', '/');

    /// <summary>Before deleting a file that changed under this device: keep that version for review instead of losing it.</summary>
    private bool PreserveExternalChange(string path)
    {
        if (!_observedFiles.TryGetValue(path, out var seen) || seen == Stamp(path) || !File.Exists(path)) return false;
        EditorConflicts.Preserve(RelativePath(path), path);
        return true;
    }

    /// <summary>True when an observed page changed or another device added, moved or renamed library items.</summary>
    public bool HasExternalChanges
    {
        get { lock (_sync) return _index.DeferredDuplicates.Values.Any(name => File.Exists(Absolute(name))) || _observedFiles.Any(pair => pair.Value != Stamp(pair.Key)) || (_structure != null && _structure != StructureSignature()); }
    }

    public void ForgetInactivePages(params PageDocument?[] documents)
    {
        lock (_sync)
        {
            var keep = documents.Where(doc => doc != null && _index.Pages.ContainsKey(doc.PageId)).Select(doc => PagePath(doc!.PageId)).ToHashSet();
            foreach (var path in _observedFiles.Keys.Where(path => !keep.Contains(path)).ToArray()) _observedFiles.Remove(path);
        }
    }

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        WriteIndented = true,
        AllowTrailingCommas = true,
        ReadCommentHandling = JsonCommentHandling.Skip,
    };
    private static readonly JsonSerializerOptions CompactOptions = new(JsonOptions) { WriteIndented = false };
    private static readonly JsonSerializerOptions PageJsonOptions = new(JsonOptions)
    {
        WriteIndented = false,
        Converters = { new StrokeJsonConverter() },
    };

    /// <summary>Page serializer (strokes via <see cref="StrokeJsonConverter"/>), e.g. for previewing a sync conflict copy.</summary>
    internal static JsonSerializerOptions PageSerializerOptions => PageJsonOptions;

    public string RootDirectory { get; }
    private string HiddenDirectory => Path.Combine(RootDirectory, FolderNames.HiddenRoot);
    /// <summary>Device-local workspace settings; never synchronized.</summary>
    public string SettingsPath => Path.Combine(HiddenDirectory, "workspace-settings.json");
    private string NavigationPath => Path.Combine(HiddenDirectory, "navigation.json");
    private string PendingDirectory => Path.Combine(HiddenDirectory, "pending");

    public static string DefaultRoot => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "Mojian",
        "Workspace");

    private readonly Action? _beforeStructureSignature;

    public WorkspaceStore(string? rootDirectory = null) : this(rootDirectory, beforeStructureSignature: null) { }

    internal WorkspaceStore(string? rootDirectory, Action? beforeStructureSignature)
    {
        RootDirectory = Path.GetFullPath(string.IsNullOrWhiteSpace(rootDirectory) ? DefaultRoot : rootDirectory);
        _sync = WorkspaceFileGate.ForRoot(RootDirectory);
        _beforeStructureSignature = beforeStructureSignature;
        Directory.CreateDirectory(RootDirectory);
    }

    // ---- Library -------------------------------------------------------------------------------------------

    public NotebookLibrary LoadLibrary()
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync) return LoadLibraryCore();
    }

    internal void RecoverFolderStructure()
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync)
        {
            WorkspaceFolderMutation.Recover(RootDirectory);
            RecoverRecordedAdoptions();
            if (WorkspaceFolderMutation.AdoptionRecoveryRequired(RootDirectory))
            {
                var existing = new Index();
                ReadFolders(string.Empty, existing, notebookId: null);
                RecoverDuplicateAdoptions(existing);
            }
            WorkspaceFolderMutation.RequireReady(RootDirectory);
        }
    }

    private NotebookLibrary LoadLibraryCore()
    {
        WorkspaceFolderMutation.Recover(RootDirectory);
        WorkspaceFolderMutation.Cleanup(RootDirectory);
        WorkspaceDeletionTransaction.RecoverInterrupted(RootDirectory);
        RecoverRecordedAdoptions();
        var index = new Index();
        var folders = ReadFolders(string.Empty, index, notebookId: null);
        RecoverDuplicateAdoptions(index);
        WorkspaceFolderMutation.RequireReady(RootDirectory);
        ResolveDuplicates(index, _index);
        SaveDeferredDuplicates(index);
        var notebooks = folders.Select(folder => ToNotebook(folder, index)).ToList();
        if (notebooks.Count == 0 && !NativeSyncStorage.WasEmptiedLocally(RootDirectory) && !NativeSyncStorage.HasEmptyCheckpoint(RootDirectory))
        {
            // An empty root beside existing sync state or pages is an accident, not a new library: a sample would be
            // published over the shared library by sync.
            if (!IsNewWorkspace(RootDirectory)) throw new WorkspaceLibraryMissingException(RootDirectory);
            _index = index;
            _indexed = true;
            var created = NotebookLibrary.Sample();
            SaveLibraryCore(created);
            SaveWelcomePage(created.ActiveNotebook);
            return created;
        }
        if (notebooks.Count > 0) NativeSyncStorage.ClearEmptyMarker(RootDirectory);
        var library = new NotebookLibrary { Version = 3, Notebooks = notebooks };
        ApplyNavigation(library, ReadNavigation());
        if (library.Notebooks.All(notebook => notebook.Id != library.ActiveNotebookId))
            library.ActiveNotebookId = library.Notebooks.FirstOrDefault()?.Id ?? string.Empty;
        NormalizeSelections(library);
        _index = index;
        _indexed = true;
        WorkspaceDeletionTransaction.Recover(RootDirectory, relative => KeepsDeletedFile(relative, index));
        _snapshot = Snapshot(library);
        _structure = StructureSignature();
        return library;
    }

    private sealed record FolderRead(string Id, string Name, string Relative, string SortKey, string Extras,
        List<FolderRead> Folders, List<(NotePage Page, string SortKey)> Pages);

    /// <summary>Folders below <paramref name="relative"/>, adopting folders and pages created outside Mojian.</summary>
    private List<FolderRead> ReadFolders(string relative, Index index, string? notebookId)
    {
        var directory = Absolute(relative);
        var result = new List<FolderRead>();
        foreach (var path in Directory.EnumerateDirectories(directory))
        {
            var name = Path.GetFileName(path);
            if (FolderNames.IsHidden(name) || (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0) continue;
            var childRelative = Combine(relative, name);
            var descriptorPath = Path.Combine(path, FolderNames.Descriptor);
            var descriptor = ReadDescriptor(descriptorPath);
            var id = descriptor["id"]?.GetValue<string>();
            var key = descriptor["sortKey"]?.GetValue<string>();
            if (string.IsNullOrWhiteSpace(id) || index.Folders.ContainsKey(id) || !IsSafeId(id))
            {
                // A folder made in a file manager or copied with its descriptor becomes its own notebook/section.
                id = IdFactory.New(notebookId == null ? "notebook" : "section");
                descriptor["id"] = id;
                descriptor["version"] = 3;
                AtomicWrite(descriptorPath, descriptor.ToJsonString(JsonOptions));
            }
            index.Folders[id] = childRelative;
            var extras = (JsonObject)descriptor.DeepClone();
            foreach (var field in new[] { "version", "id", "sortKey" }) extras.Remove(field);
            index.FolderMeta[id] = extras.ToJsonString(CompactOptions);
            var owner = notebookId ?? id;
            result.Add(new FolderRead(id, name, childRelative, FractionalIndex.IsValid(key) ? key! : string.Empty,
                index.FolderMeta[id], ReadFolders(childRelative, index, owner), ReadPages(childRelative, index, owner)));
        }
        AssignMissingKeys(result.Select(folder => (folder.Id, folder.SortKey, folder.Name)).ToList(), index);
        return result.OrderBy(folder => index.Keys[folder.Id], StringComparer.Ordinal).ThenBy(folder => folder.Name, StringComparer.Ordinal).ToList();
    }

    /// <summary>A damaged descriptor is restored from its previous copy; otherwise a corrupt copy is kept and the folder re-adopted.</summary>
    private JsonObject ReadDescriptor(string path)
    {
        static JsonObject? Parse(string file)
        {
            try { return JsonNode.Parse(File.ReadAllText(file)) as JsonObject; }
            catch (JsonException) { return null; }
        }
        if (!File.Exists(path)) return new JsonObject();
        if (Parse(path) is { } current) return current;
        PreserveCorruptFile(path, RootDirectory);
        var previous = PreviousPath(path);
        if (File.Exists(previous) && Parse(previous) is { } recovered)
        {
            File.Copy(previous, path, overwrite: true);
            return recovered;
        }
        return new JsonObject();
    }

    private List<(NotePage Page, string SortKey)> ReadPages(string relative, Index index, string notebookId)
    {
        var pages = new List<(NotePage Page, string SortKey)>();
        foreach (var path in Directory.EnumerateFiles(Absolute(relative), "*" + FolderNames.PageExtension))
        {
            var name = Path.GetFileName(path);
            if (FolderNames.IsHidden(name)) continue;
            PageFileFormat.Head head;
            try { head = PageFileFormat.ReadHead(path); }
            catch (Exception error) when (error is InvalidDataException or JsonException)
            {
                // A corrupt page keeps its place through the previous version's head; loading it recovers the content.
                try { head = PageFileFormat.ReadHead(PreviousPath(path)); }
                catch (Exception previous) when (previous is InvalidDataException or JsonException or IOException) { continue; }
            }
            var page = head.Page?.Deserialize<NotePage>(JsonOptions) ?? new NotePage();
            var id = head.Id;
            var relativeFile = Combine(relative, name);
            if (!string.IsNullOrWhiteSpace(id) && IsSafeId(id) && index.Pages.ContainsKey(id))
            {
                // A copy made in a file manager: which file keeps the identity is decided after the whole walk.
                index.Duplicates.Add((relativeFile, id));
                id = IdFactory.New("page");
            }
            else if (string.IsNullOrWhiteSpace(id) || !IsSafeId(id))
            {
                id = IdFactory.New("page");
                var bytes = File.ReadAllBytes(path);
                AtomicWrite(path, PageFileFormat.Compose(id, head.SortKey ?? string.Empty, head.Page ?? new JsonObject(), PageFileFormat.ReadContent(bytes).Span));
            }
            page.Id = id;
            page.Title = name[..^FolderNames.PageExtension.Length];
            var relativePath = relativeFile;
            index.PageObjects[relativePath] = page;
            index.Pages[id] = relativePath;
            index.PageOwner[id] = notebookId;
            index.PageMeta[id] = PageMetadata(page).ToJsonString(CompactOptions);
            index.PageRaw[id] = (head.Page ?? new JsonObject()).ToJsonString(CompactOptions);
            pages.Add((page, FractionalIndex.IsValid(head.SortKey) ? head.SortKey! : string.Empty));
        }
        AssignMissingKeys(pages.Select(item => (item.Page.Id, item.SortKey, item.Page.Title)).ToList(), index);
        return pages.OrderBy(item => index.Keys[item.Page.Id], StringComparer.Ordinal).ThenBy(item => item.Page.Title, StringComparer.Ordinal).ToList();
    }

    /// <summary>
    /// Two files carrying one page id: the file the previous index knew keeps it (otherwise the older file); the other
    /// copy gets its own id and page-owned assets. Existing links and shared-source owners retain the original id.
    /// </summary>
    private void ResolveDuplicates(Index index, Index previous)
    {
        foreach (var (copyPath, originalId) in index.Duplicates)
        {
            var firstPath = index.Pages[originalId];
            var copyPage = index.PageObjects[copyPath];
            var copyId = copyPage.Id;
            var known = previous.Pages.GetValueOrDefault(originalId);
            var copyWins = known == copyPath || known == firstPath
                ? known == copyPath
                : File.GetCreationTimeUtc(Absolute(copyPath)) < File.GetCreationTimeUtc(Absolute(firstPath));
            var loserPath = copyWins ? firstPath : copyPath;
            if (copyWins)
            {
                var firstPage = index.PageObjects[firstPath];
                firstPage.Id = copyId; copyPage.Id = originalId;
                index.Pages[originalId] = copyPath; index.Pages[copyId] = firstPath;
                foreach (var map in new[] { index.PageMeta, index.PageRaw, index.Keys, index.PageOwner })
                    if (map.Remove(originalId, out var value)) { if (map.Remove(copyId, out var other)) map[originalId] = other; map[copyId] = value; }
            }
            var loser = Absolute(loserPath);
            var receipt = NewAdoptionReceipt(copyId);
            var snapshot = Path.Combine(receipt, "original.mojian");
            var identity = AdoptionIdentity(loser);
            CopyAdoptionFile(loser, snapshot);
            var originalHash = NativeSyncStorage.Hash(snapshot) ?? throw new IOException("无法读取复制页快照。");
            CheckAdoptionSource(loser, identity, originalHash);
            var head = PageFileFormat.ReadHead(snapshot);
            if (head.Id != originalId) throw new IOException($"复制页在接纳期间已变更，请重新加载：{loserPath}");
            var metadata = head.Page ?? new JsonObject();
            var content = PageFileFormat.ReadContent(File.ReadAllBytes(snapshot));
            if (MissingDuplicateAsset(originalId, metadata, content, out var sharedSource) is { } missing)
            {
                ClearAdoptionReceipt(receipt);
                index.DeferredDuplicates[loserPath] = missing;
                index.DeferredDuplicateOwners.Add(originalId);
                if (metadata["pdfPage"] is JsonObject deferredPdf && deferredPdf["sourceOwnerPageId"] is JsonValue sourceOwner &&
                    sourceOwner.TryGetValue<string>(out var sourceOwnerId) && !string.IsNullOrWhiteSpace(sourceOwnerId))
                    index.DeferredDuplicateOwners.Add(sourceOwnerId);
                foreach (var map in new[] { index.Pages, index.PageMeta, index.PageRaw, index.Keys, index.PageOwner })
                    map.Remove(copyId);
                continue;
            }
            if (metadata["pdfPage"] is JsonObject pdf && pdf["sourceOwnerPageId"] is JsonValue owner &&
                owner.TryGetValue<string>(out var ownerId) && ownerId == originalId)
            {
                pdf["sourceOwnerPageId"] = copyId;
                var page = index.PageObjects[loserPath];
                page.AdditionalData ??= new();
                page.AdditionalData["pdfPage"] = JsonSerializer.SerializeToElement(pdf);
                index.PageMeta[copyId] = PageMetadata(page).ToJsonString(CompactOptions);
            }
            index.PageRaw[copyId] = metadata.ToJsonString(CompactOptions);
            var prepared = Path.Combine(receipt, "page.mojian");
            WriteAdoptionFile(prepared, PageFileFormat.Compose(copyId, head.SortKey ?? string.Empty, metadata, content.Span));
            var proposedBackup = Path.Combine(receipt, "backup.mojian");
            CopyAdoptionFile(prepared, proposedBackup);
            var previousFile = PreviousPath(loser);
            if (File.Exists(previousFile)) CopyAdoptionFile(previousFile, Path.Combine(receipt, "previous.mojian"));
            var record = Path.Combine(receipt, "page-path.tmp");
            WriteAdoptionFile(record, Encoding.UTF8.GetBytes(loserPath));
            WorkspaceFolderMutation.DurableMove(record, Path.Combine(receipt, "page-path"));
            AdoptDuplicateAssets(originalId, copyId, sharedSource, receipt);
            CheckAdoptionSource(loser, identity, originalHash);
            Directory.CreateDirectory(Path.GetDirectoryName(previousFile)!);
            WorkspaceFolderMutation.DurableMove(proposedBackup, previousFile, replaceExisting: true);
            CheckAdoptionSource(loser, identity, originalHash);
            WorkspaceFolderMutation.DurableMove(prepared, loser, replaceExisting: true);
            ClearAdoptionReceipt(receipt);
        }
        index.Duplicates.Clear();
    }

    private string? MissingDuplicateAsset(string id, JsonObject metadata, ReadOnlyMemory<byte> content, out string? sharedSource)
    {
        using var document = JsonDocument.Parse(content);
        return MissingPageAsset(id, metadata, References(), out sharedSource);

        IEnumerable<(string? Name, bool IsSource)> References()
        {
            if (!document.RootElement.TryGetProperty("objects", out var objects) || objects.ValueKind != JsonValueKind.Array) yield break;
            foreach (var item in objects.EnumerateArray())
                if (item.ValueKind == JsonValueKind.Object)
                {
                    if (item.TryGetProperty("assetName", out var asset) && asset.ValueKind == JsonValueKind.String)
                        yield return (asset.GetString(), false);
                    if (item.TryGetProperty("sourceAssetName", out var source) && source.ValueKind == JsonValueKind.String)
                        yield return (source.GetString(), true);
                }
        }
    }

    private string? MissingPageAsset(string id, JsonObject metadata, IEnumerable<(string? Name, bool IsSource)> references, out string? sharedSource)
    {
        sharedSource = null;
        static string? Text(JsonNode? node) => node is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;
        var pdf = metadata["pdfPage"] as JsonObject;
        var source = Text(pdf?["sourceAssetName"]);
        var owner = Text(pdf?["sourceOwnerPageId"]) is { Length: > 0 } sourceOwner ? sourceOwner : id;
        string? Missing(string owner, string? name)
        {
            if (string.IsNullOrWhiteSpace(name)) return null;
            var asset = Path.Combine(AssetDirectory(owner), SafeAssetName(name));
            return File.Exists(asset) && !File.GetAttributes(asset).HasFlag(FileAttributes.ReparsePoint)
                ? null : Path.GetRelativePath(RootDirectory, asset).Replace('\\', '/');
        }

        foreach (var (assetName, isSource) in references)
        {
            var assetOwner = isSource && assetName == source ? owner : id;
            if (Missing(assetOwner, assetName) is { } missing) return missing;
            if (assetOwner != id && assetName is { Length: > 0 })
                sharedSource = Path.Combine(AssetDirectory(assetOwner), SafeAssetName(assetName));
        }
        return string.IsNullOrWhiteSpace(source) ? Missing(id, Text(metadata["pdfSourceAssetName"])) : Missing(owner, source);
    }

    private void SaveDeferredDuplicates(Index index)
    {
        var path = NativeSyncStorage.DeferredDuplicatePath(RootDirectory);
        if (index.DeferredDuplicates.Count == 0)
        {
            if (File.Exists(path)) File.Delete(path);
            return;
        }
        var previous = NativeSyncStorage.ReadDeferredDuplicates(RootDirectory);
        if (previous.Count != index.DeferredDuplicates.Count ||
            index.DeferredDuplicates.Any(pair => previous.GetValueOrDefault(pair.Key) != pair.Value))
            NativeSyncStorage.Save(path, index.DeferredDuplicates);
    }

    private string DuplicateAdoptions => Path.Combine(HiddenDirectory, FolderNames.DuplicateAdoption);

    private string NewAdoptionReceipt(string copyId)
    {
        var target = AssetDirectory(copyId);
        var receipt = Path.Combine(DuplicateAdoptions, copyId);
        if (Directory.Exists(target) || Directory.Exists(receipt)) throw new IOException("复制页附件目标已存在。");
        Directory.CreateDirectory(DuplicateAdoptions);
        var preliminary = Path.Combine(HiddenDirectory, "tmp", copyId);
        Directory.CreateDirectory(preliminary);
        WorkspaceFolderMutation.DurableMove(preliminary, receipt);
        return receipt;
    }

    private static (long Length, long Created, long Updated) AdoptionIdentity(string file)
    {
        var info = new FileInfo(file);
        if ((info.Attributes & (FileAttributes.ReparsePoint | FileAttributes.Directory)) != 0)
            throw new IOException($"复制页或附件不是普通文件：{info.Name}");
        return (info.Length, info.CreationTimeUtc.Ticks, info.LastWriteTimeUtc.Ticks);
    }

    private static void CheckAdoptionSource(string file, (long Length, long Created, long Updated) expected, string hash)
    {
        if (AdoptionIdentity(file) != expected || NativeSyncStorage.Hash(file) != hash || AdoptionIdentity(file) != expected)
            throw new IOException($"复制页在接纳期间已变更，请重新加载：{Path.GetFileName(file)}");
    }

    private static void CopyAdoptionFile(string source, string target)
    {
        var identity = AdoptionIdentity(source);
        using (var input = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.Read))
        using (var output = new FileStream(target, FileMode.CreateNew))
        {
            input.CopyTo(output);
            output.Flush(flushToDisk: true);
        }
        if (AdoptionIdentity(source) != identity)
            throw new IOException($"复制页或附件在接纳期间已变更：{Path.GetFileName(source)}");
    }

    private static void WriteAdoptionFile(string path, ReadOnlySpan<byte> content)
    {
        using var stream = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None);
        stream.Write(content);
        stream.Flush(flushToDisk: true);
    }

    private void AdoptDuplicateAssets(string originalId, string copyId, string? sharedSource, string receipt)
    {
        var source = AssetDirectory(originalId);
        var files = Directory.Exists(source)
            ? new DirectoryInfo(source).EnumerateFiles().Where(file => !file.Attributes.HasFlag(FileAttributes.ReparsePoint))
            : Enumerable.Empty<FileInfo>();
        if (sharedSource != null) files = files.Append(new FileInfo(sharedSource));
        var owned = files.DistinctBy(file => file.Name, StringComparer.OrdinalIgnoreCase).ToArray();
        if (owned.Length == 0) return;
        var staged = Directory.CreateDirectory(Path.Combine(receipt, "assets")).FullName;
        foreach (var asset in owned) CopyAdoptionFile(asset.FullName, Path.Combine(staged, asset.Name));
        var target = AssetDirectory(copyId);
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        WorkspaceFolderMutation.DurableMove(staged, target);
    }

    private static string? AdoptionHead(string path)
    {
        if (!File.Exists(path)) return null;
        try { return PageFileFormat.ReadHead(path).Id; }
        catch (Exception error) when (error is InvalidDataException or JsonException) { return null; }
    }

    // Reconcile the path-bound record before a previous-file fallback can enter the page index.
    private void RecoverRecordedAdoptions()
    {
        if (!Directory.Exists(DuplicateAdoptions)) return;
        foreach (var receipt in Directory.EnumerateDirectories(DuplicateAdoptions))
        {
            var record = Path.Combine(receipt, "page-path");
            if (!File.Exists(record)) continue;
            var relative = File.ReadAllText(record, Encoding.UTF8);
            if (!relative.EndsWith(FolderNames.PageExtension, StringComparison.Ordinal) ||
                relative.Split('/').Any(part => string.IsNullOrEmpty(part) || part.StartsWith('.') || part.Contains('\\') || part.Contains(':')))
                throw new IOException("复制页恢复路径无效。");
            var checkedPath = RootDirectory;
            foreach (var part in relative.Split('/'))
            {
                checkedPath = Path.Combine(checkedPath, part);
                if ((File.Exists(checkedPath) || Directory.Exists(checkedPath)) && File.GetAttributes(checkedPath).HasFlag(FileAttributes.ReparsePoint))
                    throw new IOException("复制页恢复路径包含符号链接或目录联接。");
            }
            var current = Absolute(relative);
            var previous = PreviousPath(current);
            var id = Path.GetFileName(receipt);
            var prepared = Path.Combine(receipt, "page.mojian");
            var snapshot = Path.Combine(receipt, "original.mojian");
            var currentId = AdoptionHead(current);
            var hasBackup = AdoptionHead(previous) == id;
            if (currentId == id || (File.Exists(current) && currentId == null && hasBackup && !File.Exists(prepared)))
            {
                ClearAdoptionReceipt(receipt);
                continue;
            }
            if (hasBackup && AdoptionHead(prepared) == id && currentId != null && currentId == AdoptionHead(snapshot))
            {
                var identity = AdoptionIdentity(current);
                var originalHash = NativeSyncStorage.Hash(snapshot);
                if (originalHash != null && NativeSyncStorage.Hash(current) == originalHash && AdoptionIdentity(current) == identity)
                {
                    WorkspaceFolderMutation.DurableMove(prepared, current, replaceExisting: true);
                    ClearAdoptionReceipt(receipt);
                    continue;
                }
            }

            var archivedBackup = Path.Combine(receipt, "unpublished-backup.mojian");
            if (hasBackup) WorkspaceFolderMutation.DurableMove(previous, archivedBackup);
            var oldBackup = Path.Combine(receipt, "previous.mojian");
            if (File.Exists(archivedBackup) && !File.Exists(previous) && File.Exists(oldBackup) &&
                (currentId == null || AdoptionHead(oldBackup) == currentId)) WorkspaceFolderMutation.DurableMove(oldBackup, previous);
            // Other paths may contain the published page after an external rename.
            // The fresh index decides whether the assets stay live.
        }
    }

    private void ClearAdoptionReceipt(string receipt)
    {
        var prior = Path.Combine(receipt, "previous.mojian");
        var original = Path.Combine(receipt, "original.mojian");
        if (File.Exists(prior) && NativeSyncStorage.Hash(prior) != NativeSyncStorage.Hash(original))
        {
            ArchiveAdoptionReceipt(receipt, keepAssets: true);
            return;
        }
        foreach (var name in new[] { "original.mojian", "previous.mojian", "page-path" })
            File.Delete(Path.Combine(receipt, name));
        if (Directory.EnumerateFileSystemEntries(receipt).Any()) ArchiveAdoptionReceipt(receipt, keepAssets: true);
        else Directory.Delete(receipt);
    }

    private void ArchiveAdoptionReceipt(string receipt, bool keepAssets)
    {
        var id = Path.GetFileName(receipt);
        var assets = AssetDirectory(id);
        if (!keepAssets && Directory.Exists(assets)) WorkspaceFolderMutation.DurableMove(assets, Path.Combine(receipt, "published-assets"));
        var recovery = Directory.CreateDirectory(Path.Combine(HiddenDirectory, "duplicate-recovery")).FullName;
        WorkspaceFolderMutation.DurableMove(receipt, Path.Combine(recovery, id));
    }

    private void RecoverDuplicateAdoptions(Index index)
    {
        if (!Directory.Exists(DuplicateAdoptions)) return;
        foreach (var receipt in Directory.EnumerateDirectories(DuplicateAdoptions))
        {
            var id = Path.GetFileName(receipt);
            if (!id.StartsWith("page-", StringComparison.Ordinal) || !Guid.TryParseExact(id[5..], "N", out _)) continue;
            var keepAssets = index.Pages.ContainsKey(id);
            if (!Directory.EnumerateFileSystemEntries(receipt).Any() && (keepAssets || !Directory.Exists(AssetDirectory(id))))
                Directory.Delete(receipt);
            else ArchiveAdoptionReceipt(receipt, keepAssets);
        }
    }

    /// <summary>Items without a valid key sort after keyed items by name; their keys are written on the next save.</summary>
    private static void AssignMissingKeys(List<(string Id, string Key, string Name)> items, Index index)
    {
        var last = items.Where(item => item.Key.Length > 0).Select(item => item.Key).OrderBy(key => key, StringComparer.Ordinal).LastOrDefault();
        foreach (var item in items.OrderBy(item => item.Name, StringComparer.Ordinal))
            index.Keys[item.Id] = item.Key.Length > 0 ? item.Key : last = FractionalIndex.Between(last, null);
    }

    private static NotebookWorkspace ToNotebook(FolderRead folder, Index index)
    {
        var notebook = new NotebookWorkspace { Id = folder.Id, Title = folder.Name, AdditionalData = Extras(folder.Extras) };
        notebook.Sections = folder.Folders.Select(ToSection).ToList();
        var pages = VisiblePages(folder).ToList();
        if (pages.Count > 0)
            notebook.Sections.Insert(0, new SectionNode(folder.Id, folder.Name, pages));
        return notebook;

        IEnumerable<NotePage> VisiblePages(FolderRead read) => read.Pages.Select(item => item.Page)
            .Where(page => index.Pages.ContainsKey(page.Id));
        SectionNode ToSection(FolderRead section) => new()
        {
            Id = section.Id, Title = section.Name, AdditionalData = Extras(section.Extras),
            Pages = VisiblePages(section).ToList(),
            Children = section.Folders.Select(ToSection).ToList(),
        };
    }

    private static Dictionary<string, JsonElement>? Extras(string json)
    {
        var values = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(json);
        return values is { Count: > 0 } ? values : null;
    }

    /// <summary>The stored "page" object: every NotePage field except identity and title (the file name).</summary>
    private static JsonObject PageMetadata(NotePage page)
    {
        var json = JsonSerializer.SerializeToNode(page, CompactOptions)!.AsObject();
        json.Remove("id");
        json.Remove("title");
        return json;
    }

    public bool SaveLibrary(NotebookLibrary library)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        bool saved;
        lock (_sync) saved = SaveLibraryCore(library);
        RaisePendingConflicts();
        return saved;
    }

    private bool SaveLibraryCore(NotebookLibrary library)
    {
        WorkspaceFolderMutation.RequireReady(RootDirectory);
        var snapshot = Snapshot(library);
        if (snapshot != _snapshot && _structure != null && _structure != StructureSignature())
            throw new IOException("笔记库已在另一台设备更新，已阻止覆盖。请等待同步完成并重新加载笔记库。");
        if (snapshot == _snapshot) { WriteNavigation(library); return false; }
        _structure = Apply(library);
        _snapshot = Snapshot(library);
        try { WriteNavigation(library); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        { System.Diagnostics.Trace.TraceWarning($"笔记目录已保存，本机导航未保存：{error.Message}"); }
        return true;
    }

    public bool LibraryHasChanges(NotebookLibrary library) => Snapshot(library) != _snapshot;

    public void ValidateLibraryUnchanged()
    {
        lock (_sync)
        {
            WorkspaceFolderMutation.RequireReady(RootDirectory);
            if (_structure != null && _structure != StructureSignature())
                throw new IOException("笔记库已在另一台设备更新，已阻止覆盖。请等待同步完成并重新加载笔记库。");
        }
    }

    /// <summary>Synchronized library state: titles, order and metadata, without device-local navigation.</summary>
    private static string Snapshot(NotebookLibrary library)
    {
        var builder = new StringBuilder();
        foreach (var notebook in library.Notebooks)
        {
            builder.Append("N|").Append(notebook.Id).Append('|').Append(notebook.Title).Append('|').Append(JsonSerializer.Serialize(notebook.AdditionalData)).Append('\n');
            foreach (var section in notebook.Sections) Section(section, 1);
        }
        return builder.ToString();

        void Section(SectionNode section, int depth)
        {
            builder.Append("S").Append(depth).Append('|').Append(section.Id).Append('|').Append(section.Title).Append('|').Append(JsonSerializer.Serialize(section.AdditionalData)).Append('\n');
            foreach (var page in section.Pages) builder.Append("P|").Append(page.Id).Append('|').Append(page.Title).Append('|').Append(PageMetadata(page).ToJsonString(CompactOptions)).Append('\n');
            foreach (var child in section.Children) Section(child, depth + 1);
        }
    }

    /// <summary>
    /// Folder names, page files and descriptors visible to other devices. Page saves change only content, which
    /// the per-page stamps guard, so a local save never looks like an external structural change.
    /// </summary>
    private string StructureSignature()
    {
        _beforeStructureSignature?.Invoke();
        var builder = new StringBuilder();
        void Walk(string directory, string relative)
        {
            foreach (var entry in new DirectoryInfo(directory).EnumerateFileSystemInfos().OrderBy(entry => entry.Name, StringComparer.Ordinal))
            {
                if (entry.Name.StartsWith('.') && entry.Name != FolderNames.Descriptor) continue;
                var name = Combine(relative, entry.Name);
                if (entry is DirectoryInfo folder) { builder.Append("D ").Append(name).Append('\n'); Walk(folder.FullName, name); }
                else if (entry.Name == FolderNames.Descriptor) builder.Append("F ").Append(name).Append(' ').Append(PageStamp(entry.FullName)).Append('\n');
                else if (entry.Name.EndsWith(FolderNames.PageExtension, StringComparison.Ordinal)) builder.Append("P ").Append(name).Append('\n');
            }
        }
        Walk(RootDirectory, string.Empty);
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(builder.ToString())));
    }

    // ---- Applying a library to the folder tree --------------------------------------------------------------

    private sealed record Placement(string Id, string Title, bool IsPage, string? Parent, string? Owner, object Item);

    private string Apply(NotebookLibrary library)
    {
        var placements = new List<Placement>();
        foreach (var notebook in library.Notebooks)
        {
            placements.Add(new Placement(notebook.Id, notebook.Title, false, null, notebook.Id, notebook));
            foreach (var section in notebook.Sections) AddSection(section, notebook.Id, notebook.Id);
        }
        void AddSection(SectionNode section, string parent, string owner)
        {
            // A top folder's direct pages use its own id as an internal section adapter, never another disk folder.
            if (section.Id != parent) placements.Add(new Placement(section.Id, section.Title, false, parent, owner, section));
            foreach (var page in section.Pages) placements.Add(new Placement(page.Id, page.Title, true, section.Id, owner, page));
            foreach (var child in section.Children) AddSection(child, section.Id, owner);
        }
        // Names and keys per parent. An item keeps its current name while that name still represents its title.
        var finalPaths = new Dictionary<string, string>();
        var keys = new Dictionary<string, string>();
        foreach (var siblings in placements.GroupBy(item => (item.Parent, item.IsPage)))
        {
            foreach (var pair in FractionalIndex.Assign(siblings.Select(item => item.Id).ToList(), _index.Keys)) keys[pair.Key] = pair.Value;
        }
        foreach (var parentGroup in placements.GroupBy(item => item.Parent))
        {
            var taken = new HashSet<string>(StringComparer.Ordinal) { FolderNames.Descriptor.ToLowerInvariant() };
            var parentPath = parentGroup.Key == null ? string.Empty : _index.Folders.GetValueOrDefault(parentGroup.Key);
            foreach (var pending in _index.DeferredDuplicates.Keys)
                if (Path.GetDirectoryName(pending)?.Replace('\\', '/') == parentPath)
                    taken.Add(Path.GetFileName(pending).ToLowerInvariant());
            var decided = new List<(Placement Item, string? Name)>();
            foreach (var item in parentGroup)
            {
                var suffix = item.IsPage ? FolderNames.PageExtension : string.Empty;
                var current = CurrentRelative(item);
                var keep = current != null && Path.GetDirectoryName(current)?.Replace('\\', '/') == ParentRelativeOf(item, null) &&
                    FolderNames.Represents(Path.GetFileName(current), item.Title, suffix) && taken.Add(Path.GetFileName(current).ToLowerInvariant());
                decided.Add((item, keep ? Path.GetFileName(current) : null));
            }
            foreach (var (item, name) in decided)
                finalPaths[item.Id] = name ?? FolderNames.Unique(FolderNames.Storable(item.Title), item.IsPage ? FolderNames.PageExtension : string.Empty, taken);
        }

        var byId = placements.ToDictionary(item => item.Id);
        string FinalRelative(Placement item) => item.Parent == null ? finalPaths[item.Id] : Combine(FinalRelative(byId[item.Parent]), finalPaths[item.Id]);
        // Reject a newly overlong descendant before touching any existing file.
        foreach (var item in placements)
        {
            var relative = FinalRelative(item);
            var length = relative.Length + (item.IsPage ? 0 : FolderNames.Descriptor.Length + 1);
            if (relative != CurrentRelative(item) && length >= 1000)
                throw new IOException($"笔记目录层级过深，无法同步：{relative}");
        }

        var wanted = byId.Keys.ToHashSet();
        if (_index.DeferredDuplicateOwners.Any(id => _index.Pages.ContainsKey(id) && !wanted.Contains(id)))
            throw new IOException("该页有副本等待附件同步，请同步后重新加载再删除。");
        if (_index.DeferredDuplicates.Keys.Any(pending => _index.Folders.Any(folder =>
            pending.StartsWith(folder.Value + "/", StringComparison.Ordinal) &&
            (!byId.TryGetValue(folder.Key, out var item) || FinalRelative(item) != folder.Value))))
            throw new IOException("此文件夹有复制页等待附件同步，请同步后重新加载再试。");

        var before = _index;
        var observed = _observedFiles.ToArray();
        var localVersions = _localVersions.ToDictionary(pair => pair.Key, pair => new HashSet<string?>(pair.Value));
        var versionHashes = _versionHashes.ToArray();
        var transaction = new WorkspaceFolderMutation(RootDirectory);
        _index = before.CopyForMutation();
        try
        {
            var signature = transaction.Run(() =>
            {
                // Recovery versions are named by the old canonical path. Stage them first so
                // a case-only rename or an occupied path cannot attach another page's backup.
                var previousFiles = new Dictionary<string, string>();
                var previousPathsUnchanged = new HashSet<string>();
                foreach (var item in placements)
                {
                    var current = CurrentRelative(item);
                    if (current == null) continue;
                    if (current == FinalRelative(item)) { previousPathsUnchanged.Add(item.Id); continue; }
                    var canonical = item.IsPage ? Absolute(current) : Path.Combine(Absolute(current), FolderNames.Descriptor);
                    var previous = PreviousPath(canonical);
                    if (File.Exists(previous)) previousFiles[item.Id] = transaction.Stage(previous);
                }

                var assetOwners = placements.Select(item => (item.Item as NotePage)?.AdditionalData?.GetValueOrDefault("pdfPage"))
                    .Where(value => value?.ValueKind == JsonValueKind.Object && value.Value.TryGetProperty("sourceOwnerPageId", out var owner) && owner.ValueKind == JsonValueKind.String)
                    .Select(value => value!.Value.GetProperty("sourceOwnerPageId").GetString()).ToHashSet();
                foreach (var (id, relative) in _index.Pages.Where(pair => !wanted.Contains(pair.Key)).ToArray())
                {
                    var path = Absolute(relative);
                    if (File.Exists(path)) { if (PreserveExternalChange(path)) _conflictPending = true; transaction.ArchiveDeleted(path); }
                    transaction.ArchiveDeleted(PreviousPath(path));
                    ForgetPath(path);
                    var assets = AssetDirectory(id);
                    if (!assetOwners.Contains(id)) transaction.ArchiveDeleted(assets);
                    _index.Pages.Remove(id); _index.PageMeta.Remove(id); _index.PageRaw.Remove(id); _index.Keys.Remove(id); _index.PageOwner.Remove(id);
                }
                // A removed folder is only renamed aside here: pages and sections moved out of it (a merge, a move before a
                // delete) still live inside it. What remains is deleted once every kept item is in place.
                var removedFolders = new List<string>();
                foreach (var (id, relative) in _index.Folders.Where(pair => !wanted.Contains(pair.Key)).OrderByDescending(pair => pair.Value.Length).ToArray())
                {
                    _index.Folders.Remove(id); _index.FolderMeta.Remove(id); _index.Keys.Remove(id);
                    var path = Absolute(relative);
                    transaction.ArchiveDeleted(PreviousPath(Path.Combine(path, FolderNames.Descriptor)));
                    if (!Directory.Exists(path)) continue;
                    var aside = transaction.Stage(path);
                    MoveIndexPrefix(relative, Path.GetRelativePath(RootDirectory, aside).Replace('\\', '/'), false);
                    removedFolders.Add(aside);
                }

                // Descendants with the same parent and name follow that directory's rename without a separate move.
                var moving = placements.Where(item => CurrentRelative(item) is { } current &&
                    (Path.GetDirectoryName(current)?.Replace('\\', '/') != (ParentRelativeOf(item, null) ?? string.Empty) ||
                     Path.GetFileName(current) != finalPaths[item.Id])).ToList();
                var staged = new HashSet<string>();
                foreach (var item in moving.OrderByDescending(item => CurrentRelative(item)!.Length))
                {
                    var current = Absolute(CurrentRelative(item)!);
                    var temporary = transaction.Stage(current);
                    staged.Add(item.Id);
                    MoveIndexPrefix(CurrentRelative(item)!, Path.GetRelativePath(RootDirectory, temporary).Replace('\\', '/'), item.IsPage);
                }
                foreach (var item in placements)
                {
                    var target = Absolute(FinalRelative(item));
                    var canonical = item.IsPage ? target : Path.Combine(target, FolderNames.Descriptor);
                    if (previousFiles.TryGetValue(item.Id, out var previous))
                    {
                        var destination = PreviousPath(canonical);
                        transaction.ArchiveDeleted(destination);
                        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
                        transaction.Move(previous, destination);
                    }
                    else if (!previousPathsUnchanged.Contains(item.Id))
                        transaction.ArchiveDeleted(PreviousPath(canonical));
                    if (!item.IsPage)
                    {
                        if (staged.Contains(item.Id)) transaction.Move(CurrentAbsolute(item)!, target);
                        else if (!_index.Folders.ContainsKey(item.Id)) transaction.CreateFolder(target);
                        MoveIndexPrefix(CurrentRelative(item) ?? FinalRelative(item), FinalRelative(item), false);
                        _index.Folders[item.Id] = FinalRelative(item);
                        var extras = item.Item switch { NotebookWorkspace notebook => notebook.AdditionalData, SectionNode section => section.AdditionalData, _ => null };
                        var extrasJson = JsonSerializer.Serialize(extras ?? new Dictionary<string, JsonElement>(), CompactOptions);
                        var descriptor = Path.Combine(target, FolderNames.Descriptor);
                        if (!File.Exists(descriptor) || !_index.Keys.TryGetValue(item.Id, out var oldKey) || oldKey != keys[item.Id] ||
                            !_index.FolderMeta.TryGetValue(item.Id, out var oldExtras) || oldExtras != extrasJson)
                        {
                            var json = new JsonObject { ["version"] = 3, ["id"] = item.Id, ["sortKey"] = keys[item.Id] };
                            foreach (var pair in JsonNode.Parse(extrasJson)!.AsObject().ToArray()) json[pair.Key] = pair.Value?.DeepClone();
                            transaction.Replace(descriptor, PreviousPath(descriptor), Encoding.UTF8.GetBytes(json.ToJsonString(JsonOptions)));
                        }
                        _index.FolderMeta[item.Id] = extrasJson;
                    }
                    else
                    {
                        if (staged.Contains(item.Id))
                        {
                            transaction.Move(CurrentAbsolute(item)!, target);
                            MoveIndexPrefix(CurrentRelative(item)!, FinalRelative(item), true);
                        }
                        WritePageHead((NotePage)item.Item, item.Owner!, target, keys[item.Id], transaction);
                    }
                    _index.Keys[item.Id] = keys[item.Id];
                }
                var emptyMarker = NativeSyncStorage.EmptyLibraryMarker(RootDirectory);
                if (placements.Count == 0 && before.Folders.Count > 0)
                    transaction.Replace(emptyMarker, emptyMarker + ".previous", Encoding.UTF8.GetBytes(NativeSyncStorage.EmptyLibraryMarkerContent));
                else if (placements.Count > 0)
                    transaction.Remove(emptyMarker);
                transaction.ArchiveUnmanagedContents(removedFolders);
                return StructureSignature();
            });
            foreach (var item in placements)
            {
                var title = finalPaths[item.Id];
                switch (item.Item)
                {
                    case NotePage page: page.Title = title[..^FolderNames.PageExtension.Length]; break;
                    case SectionNode section: section.Title = title; break;
                    case NotebookWorkspace notebook:
                        notebook.Title = title;
                        notebook.RootPagesSection();
                        break;
                }
            }
            return signature;
        }
        catch
        {
            _index = before;
            _observedFiles.Clear();
            foreach (var pair in observed) _observedFiles.Add(pair.Key, pair.Value);
            _localVersions.Clear();
            foreach (var pair in localVersions) _localVersions.Add(pair.Key, pair.Value);
            _versionHashes.Clear();
            foreach (var pair in versionHashes) _versionHashes.Add(pair.Key, pair.Value);
            throw;
        }

        string? CurrentRelative(Placement item) => item.IsPage ? _index.Pages.GetValueOrDefault(item.Id) : _index.Folders.GetValueOrDefault(item.Id);
        string? CurrentAbsolute(Placement item) => CurrentRelative(item) is { } relative ? Absolute(relative) : null;
        string? ParentRelativeOf(Placement item, string? _) => item.Parent == null ? string.Empty : _index.Folders.GetValueOrDefault(item.Parent);
    }

    /// <summary>Re-points index entries and guards after a folder or page path changes.</summary>
    private void MoveIndexPrefix(string from, string to, bool page)
    {
        if (from == to) return;
        bool Under(string path) => path == from || path.StartsWith(from + "/", StringComparison.Ordinal);
        string Rebase(string path) => to + path[from.Length..];
        foreach (var (id, path) in _index.Pages.ToArray())
            if (Under(path)) { RenameGuards(Absolute(path), Absolute(Rebase(path))); _index.Pages[id] = Rebase(path); }
        if (page) return;
        foreach (var (id, path) in _index.Folders.ToArray()) if (Under(path)) _index.Folders[id] = Rebase(path);
    }

    private void RenameGuards(string from, string to)
    {
        if (_observedFiles.Remove(from, out var stamp)) _observedFiles[to] = stamp;
        if (_localVersions.Remove(from, out var versions)) _localVersions[to] = versions;
        if (_versionHashes.Remove(from, out var hashes)) _versionHashes[to] = hashes;
    }

    private void ForgetPath(string path) { _observedFiles.Remove(path); _localVersions.Remove(path); _versionHashes.Remove(path); }

    /// <summary>Creates a new page file (using staged content) or rewrites an existing page's head when it changed.</summary>
    private void WritePageHead(NotePage page, string notebookId, string path, string key, WorkspaceFolderMutation transaction)
    {
        var meta = PageMetadata(page);
        var metaJson = meta.ToJsonString(CompactOptions);
        _index.PageOwner[page.Id] = notebookId;
        if (_index.Pages.ContainsKey(page.Id))
        {
            if (!File.Exists(path)) throw new IOException($"页面文件已移除：{path}");
            if (_index.PageMeta.GetValueOrDefault(page.Id) == metaJson && _index.Keys.GetValueOrDefault(page.Id) == key) return;
            var before = PageStamp(path);
            var bytes = File.ReadAllBytes(path);
            // Metadata changed: write the normalized form; an unchanged head keeps its stored bytes.
            var head = _index.PageMeta.GetValueOrDefault(page.Id) == metaJson ? StoredHead(page.Id) : meta;
            transaction.Replace(path, PreviousPath(path), PageFileFormat.Compose(page.Id, key, head, PageFileFormat.ReadContent(bytes).Span));
            RememberLocalVersion(path, before);
            _index.PageRaw[page.Id] = head.ToJsonString(CompactOptions);
        }
        else
        {
            if (File.Exists(path) || Directory.Exists(path)) throw new IOException($"页面位置已被其他文件占用：{path}");
            var pending = PendingPath(page.Id);
            var pendingStamp = PageStamp(pending);
            var copiedAssets = PendingCopyAssets(page.Id);
            if (Directory.Exists(copiedAssets))
            {
                var assets = AssetDirectory(page.Id);
                Directory.CreateDirectory(Path.GetDirectoryName(assets)!);
                transaction.Move(copiedAssets, assets);
            }
            var content = File.Exists(pending) ? File.ReadAllBytes(pending)
                : JsonSerializer.SerializeToUtf8Bytes(new PageDocument(notebookId, page.Id), PageJsonOptions);
            transaction.Replace(path, PreviousPath(path), PageFileFormat.Compose(page.Id, key, meta, content));
            transaction.Remove(pending);
            // The open document saved while staged is this device's version of the library file.
            RememberLocalVersion(path, pendingStamp);
            if (_localVersions.Remove(pending, out var staged)) _localVersions[path].UnionWith(staged);
            _index.Pages[page.Id] = Path.GetRelativePath(RootDirectory, path).Replace('\\', '/');
            _index.PageRaw[page.Id] = metaJson;
        }
        _index.PageMeta[page.Id] = metaJson;
    }

    /// <summary>
    /// The head written with a page save: the bytes read from disk while the metadata is unchanged, so saving strokes
    /// never reorders or rewrites what other devices see in the page head.
    /// </summary>
    private JsonObject StoredHead(string pageId) =>
        JsonNode.Parse(_index.PageRaw.TryGetValue(pageId, out var raw) ? raw : _index.PageMeta[pageId])!.AsObject();

    /// <summary>A snapshot taken before this store rewrote the head is still this device's own version.</summary>
    private void RememberLocalVersion(string path, string? before)
    {
        if (!_localVersions.TryGetValue(path, out var versions)) _localVersions[path] = versions = new HashSet<string?>();
        versions.Add(before);
        versions.Add(PageStamp(path));
        if (_observedFiles.ContainsKey(path)) Observe(path);
    }

    // ---- Navigation (device-local) ---------------------------------------------------------------------------

    private sealed class Navigation
    {
        public string? ActiveNotebookId { get; set; }
        public Dictionary<string, NotebookNavigation> Notebooks { get; set; } = new();
        public Dictionary<string, bool> CollapsedSections { get; set; } = new();
    }

    private sealed class NotebookNavigation
    {
        public bool Expanded { get; set; } = true;
        public string? FocusedSectionId { get; set; }
        public string SelectedPageSectionId { get; set; } = string.Empty;
        public string SelectedPageId { get; set; } = string.Empty;
    }

    private Navigation ReadNavigation()
    {
        try { return File.Exists(NavigationPath) ? JsonSerializer.Deserialize<Navigation>(File.ReadAllText(NavigationPath), JsonOptions) ?? new() : new(); }
        catch (JsonException) { return new(); }
    }

    private static void ApplyNavigation(NotebookLibrary library, Navigation navigation)
    {
        library.ActiveNotebookId = navigation.ActiveNotebookId ?? string.Empty;
        foreach (var notebook in library.Notebooks)
        {
            if (navigation.Notebooks.TryGetValue(notebook.Id, out var state))
            {
                notebook.Expanded = state.Expanded;
                notebook.FocusedSectionId = state.FocusedSectionId;
                notebook.SelectedPageSectionId = state.SelectedPageSectionId;
                notebook.SelectedPageId = state.SelectedPageId;
            }
            foreach (var section in notebook.FlattenAllSections()) section.Expanded = !navigation.CollapsedSections.ContainsKey(section.Id);
        }
    }

    private void WriteNavigation(NotebookLibrary library)
    {
        var navigation = new Navigation { ActiveNotebookId = library.ActiveNotebookId };
        foreach (var notebook in library.Notebooks)
        {
            navigation.Notebooks[notebook.Id] = new NotebookNavigation
            {
                Expanded = notebook.Expanded, FocusedSectionId = notebook.FocusedSectionId,
                SelectedPageSectionId = notebook.SelectedPageSectionId, SelectedPageId = notebook.SelectedPageId,
            };
            foreach (var section in notebook.FlattenAllSections().Where(section => !section.Expanded)) navigation.CollapsedSections[section.Id] = true;
        }
        var json = JsonSerializer.Serialize(navigation, JsonOptions);
        if (!File.Exists(NavigationPath) || File.ReadAllText(NavigationPath) != json) AtomicWrite(NavigationPath, json);
    }

    // ---- Settings ----------------------------------------------------------------------------------------------

    public WorkspaceSettings LoadSettings()
    {
        RestoreMissingCurrent(SettingsPath);
        var settings = File.Exists(SettingsPath) ? ReadRecoverable<WorkspaceSettings>(SettingsPath, JsonOptions, recoveryRoot: RootDirectory) : new WorkspaceSettings();
        settings.UpgradeDarkImageImportPolicy();
        return settings;
    }

    public void SaveSettings(WorkspaceSettings settings)
    {
        lock (WorkspaceFileGate.ForRoot(SettingsPath)) AtomicWrite(SettingsPath, JsonSerializer.Serialize(settings, JsonOptions));
    }

    // ---- Pages -------------------------------------------------------------------------------------------------

    private string PagePath(string pageId)
    {
        EnsureIndex();
        return _index.Pages.TryGetValue(pageId, out var relative) ? Absolute(relative) : PendingPath(pageId);
    }

    /// <summary>Page access before the first library load (exports, tools) builds the id-to-path index on demand.</summary>
    private void EnsureIndex()
    {
        WorkspaceFolderMutation.RequireReady(RootDirectory);
        if (_indexed) return;
        var index = new Index();
        ReadFolders(string.Empty, index, notebookId: null);
        ResolveDuplicates(index, _index);
        SaveDeferredDuplicates(index);
        _index = index;
        _indexed = true;
    }
    private string PendingPath(string pageId) => Path.Combine(PendingDirectory, SafeId(pageId) + ".json");
    private string PendingCopyAssets(string pageId) => Path.Combine(PendingDirectory, "copy-assets-" + SafeId(pageId));

    public PageDocument LoadPage(string notebookId, string pageId)
    {
        lock (_sync) return LoadPageCore(notebookId, pageId);
    }

    /// <summary>Read-only page read for export/preview without mutating observations or sync epoch.</summary>
    public PageDocument ReadPageReadOnly(string notebookId, string pageId)
    {
        lock (_sync)
        {
            var path = PagePath(pageId);
            if (!File.Exists(path)) throw new PageContentMissingException(notebookId, pageId);
            var inLibrary = _index.Pages.ContainsKey(pageId);
            var raw = File.ReadAllBytes(path);
            var content = inLibrary ? PageFileFormat.ReadContent(raw) : raw;
            var document = JsonSerializer.Deserialize<PageDocument>(content.Span, PageJsonOptions) ?? throw new JsonException("页面为空");
            document.NotebookId = notebookId;
            document.PageId = pageId;
            return document;
        }
    }

    private PageDocument LoadPageCore(string notebookId, string pageId)
    {
        var path = PagePath(pageId);
        RestoreMissingCurrent(path);
        if (!File.Exists(path)) { Observe(path); throw new PageContentMissingException(notebookId, pageId); }
        var inLibrary = _index.Pages.ContainsKey(pageId);
        string? loadedHash = null;
        PageDocument Parse(byte[] raw)
        {
            var content = inLibrary ? PageFileFormat.ReadContent(raw) : raw;
            var parsed = JsonSerializer.Deserialize<PageDocument>(content.Span, PageJsonOptions) ?? throw new JsonException("页面为空");
            loadedHash = ContentHash(content.Span);
            return parsed;
        }
        PageDocument document;
        try { document = Parse(File.ReadAllBytes(path)); }
        catch (JsonException error)
        {
            using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
            // The damaged bytes are kept; the last successful save (.mojian/previous) replaces them.
            PreserveCorruptFile(path, RootDirectory);
            var recovery = PreviousPath(path);
            if (!File.Exists(recovery)) throw new InvalidDataException($"无法读取页面，原文件已保留：{path}", error);
            try { document = Parse(File.ReadAllBytes(recovery)); }
            catch (JsonException recoveryError) { throw new InvalidDataException($"当前和恢复版本均无效，已停止加载：{path}", recoveryError); }
            File.Copy(recovery, path, overwrite: true);
        }
        document.NotebookId = notebookId;
        document.PageId = pageId;
        document.Viewport = new PageViewport { Scale = document.LegacyViewport.Scale, TranslationX = document.LegacyViewport.TranslationX, TranslationY = document.LegacyViewport.TranslationY };
        if (_observedFiles.TryGetValue(path, out var previous) && previous != Stamp(path)) _localVersions.Remove(path);
        Observe(path);
        document.DiskStamp = PageStamp(path);
        if (loadedHash != null) RememberVersion(path, document.DiskStamp, loadedHash);
        return document;
    }

    public void SavePage(PageDocument document)
    {
        document.Revision++;
        document.UpdatedAt = DateTime.UtcNow;
        WritePageSnapshot(document);
    }

    public void WritePageSnapshot(PageDocument snapshot)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync)
        {
            var path = PagePath(snapshot.PageId);
            var current = PageStamp(path);
            var inLibrary = _index.Pages.ContainsKey(snapshot.PageId);
            // A save never refuses (docs/design/folder-library.md "Editor save conflicts"). When the file changed under the
            // editor, its head is kept; if its content differs from what this store last read or wrote, that version is
            // kept for review and the editor's version is published.
            var external = _observedFiles.TryGetValue(path, out var seen) && seen != Stamp(path);
            var stale = current != null && snapshot.DiskStamp != current && !(_localVersions.TryGetValue(path, out var local) && local.Contains(snapshot.DiskStamp));
            JsonObject? diskHead = null;
            if ((external || stale) && File.Exists(path))
            {
                var disk = File.ReadAllBytes(path);
                ReadOnlyMemory<byte> diskContent = disk;
                if (inLibrary)
                    try { diskContent = PageFileFormat.ReadContent(disk); diskHead = PageFileFormat.ReadHead(path).Page; }
                    catch (Exception error) when (error is JsonException or InvalidDataException) { diskHead = null; }
                var diskHash = ContentHash(diskContent.Span);
                var known = snapshot.DiskStamp != null && _versionHashes.TryGetValue(path, out var baseVersions) ? baseVersions.GetValueOrDefault(snapshot.DiskStamp) : null;
                var matchesLastSaved = _lastContentHashes.TryGetValue(path, out var lastHash) && lastHash == diskHash;
                // A blank page (the library writes one for a new page before its first stroke) has nothing to lose.
                if (known != diskHash && !matchesLastSaved && !IsBlankContent(diskContent.Span))
                {
                    EditorConflicts.Preserve(RelativePath(path), path);
                    _conflictPending = true;
                }
                if (diskHead != null) _index.PageRaw[snapshot.PageId] = diskHead.ToJsonString();
            }
            var clock = System.Diagnostics.Stopwatch.StartNew();
            var content = JsonSerializer.SerializeToUtf8Bytes(snapshot, PageJsonOptions);
            var bytes = inLibrary
                ? PageFileFormat.Compose(snapshot.PageId, _index.Keys[snapshot.PageId], diskHead ?? StoredHead(snapshot.PageId), content)
                : content;
            var encodeMs = clock.Elapsed.TotalMilliseconds;
            AtomicWrite(path, bytes);
            var writtenHash = ContentHash(content);
            System.Diagnostics.Trace.TraceInformation($"MojianSave encode {encodeMs:F1} ms, write {clock.Elapsed.TotalMilliseconds - encodeMs:F1} ms, {bytes.Length} bytes");
            if (!_localVersions.TryGetValue(path, out var versions)) _localVersions[path] = versions = new HashSet<string?>();
            versions.Add(snapshot.DiskStamp);
            snapshot.DiskStamp = PageStamp(path);
            versions.Add(snapshot.DiskStamp);
            RememberVersion(path, snapshot.DiskStamp, writtenHash);
            Observe(path);
        }
        RaisePendingConflicts();
    }

    private static bool IsBlankContent(ReadOnlySpan<byte> content)
    {
        try
        {
            if (System.Text.Json.Nodes.JsonNode.Parse(content) is not JsonObject json) return false;
            // Only identity fields and empty strokes/objects; anything else (text, images, unknown fields) is content.
            foreach (var (key, value) in json)
            {
                var identity = key is "version" or "notebookId" or "pageId" or "revision" or "updatedAt";
                var emptyArray = key is "strokes" or "objects" && value is JsonArray { Count: 0 };
                if (!identity && !emptyArray) return false;
            }
            return true;
        }
        catch (JsonException) { return false; }
    }

    internal static void WriteRecoverySnapshot(string path, PageDocument snapshot) =>
        AtomicWrite(path, JsonSerializer.SerializeToUtf8Bytes(snapshot, PageJsonOptions));

    /// <summary>The page file path (search and diagnostics); staged content for a page not yet in the library.</summary>
    public string GetPageDocumentPath(string notebookId, string pageId) { lock (_sync) return PagePath(pageId); }

    public void CommitDeletion(NotebookLibrary library, string notebookId, IReadOnlyCollection<string>? pageIds = null)
    {
        // Directory edits and data removal now use the same v3 transaction, including merges and renames.
        SaveLibrary(library);
    }

    /// <summary>A file a crashed deletion moved aside is restored only while its page or folder still exists.</summary>
    private static bool KeepsDeletedFile(string relative, Index index)
    {
        var path = relative.Replace('\\', '/');
        var parts = path.Split('/');
        if (parts.Length >= 3 && parts[0] == FolderNames.HiddenRoot && parts[1] == "assets") return index.Pages.ContainsKey(parts[2]);
        if (path.EndsWith(FolderNames.PageExtension, StringComparison.Ordinal)) return index.Pages.Values.Contains(path);
        if (Path.GetFileName(path) == FolderNames.Descriptor) return index.Folders.Values.Contains(Path.GetDirectoryName(path)!.Replace('\\', '/'));
        return false;
    }

    // ---- Assets --------------------------------------------------------------------------------------------------

    private string AssetDirectory(string pageId) => Path.Combine(RootDirectory, FolderNames.HiddenRoot, "assets", SafeId(pageId));

    public string GetAssetDirectory(string notebookId, string pageId)
    {
        var path = AssetDirectory(pageId);
        Directory.CreateDirectory(path);
        return path;
    }

    public string ResolveAsset(string notebookId, string pageId, string assetName) => Path.Combine(AssetDirectory(pageId), SafeAssetName(assetName));

    public string ImportAsset(string notebookId, string pageId, string sourcePath)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync) return ImportAssetCore(notebookId, pageId, sourcePath);
    }

    private string ImportAssetCore(string notebookId, string pageId, string sourcePath)
    {
        WorkspaceFolderMutation.RequireReady(RootDirectory);
        if (!File.Exists(sourcePath)) throw new FileNotFoundException("找不到要插入的文件。", sourcePath);
        var assetName = $"asset-{Guid.NewGuid():N}{SafeExtension(Path.GetExtension(sourcePath))}";
        var destination = ResolveAsset(notebookId, pageId, assetName);
        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
        var temporary = destination + $".{Guid.NewGuid():N}.tmp";
        try
        {
            File.Copy(sourcePath, temporary, overwrite: false);
            using (var stream = new FileStream(temporary, FileMode.Open, FileAccess.Write, FileShare.None)) stream.Flush(true);
            File.Move(temporary, destination);
        }
        finally { File.Delete(temporary); }
        return assetName;
    }

    public string WriteAsset(string notebookId, string pageId, string extension, ReadOnlySpan<byte> bytes)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync)
        {
            WorkspaceFolderMutation.RequireReady(RootDirectory);
            var assetName = $"asset-{Guid.NewGuid():N}{SafeExtension(extension)}";
            AtomicWrite(ResolveAsset(notebookId, pageId, assetName), bytes);
            return assetName;
        }
    }

    public void CopyPageData(string sourceNotebookId, string sourcePageId, string targetNotebookId, string targetPageId)
        => CopyPageDataCore(sourceNotebookId, sourcePageId, targetNotebookId, targetPageId, null);

    internal void CopyPageData(string sourceNotebookId, string sourcePageId, string targetNotebookId, NotePage target)
        => CopyPageDataCore(sourceNotebookId, sourcePageId, targetNotebookId, target.Id, target);

    private void CopyPageDataCore(string sourceNotebookId, string sourcePageId, string targetNotebookId, string targetPageId, NotePage? target)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync)
        {
            var targetAssets = target != null ? PendingCopyAssets(targetPageId) : AssetDirectory(targetPageId);
            if (_index.Pages.ContainsKey(targetPageId) || File.Exists(PendingPath(targetPageId)) ||
                Directory.Exists(targetAssets) || Directory.Exists(AssetDirectory(targetPageId)))
                throw new IOException("目标页面已存在，已停止复制。");
            var sourceDocument = LoadPageCore(sourceNotebookId, sourcePageId);
            string? sharedSource = null;
            var metadata = _index.PageRaw.GetValueOrDefault(sourcePageId);
            var head = metadata == null ? new JsonObject() : JsonNode.Parse(metadata)!.AsObject();
            var references = sourceDocument.Objects.SelectMany(item => new (string?, bool)[] { (item.AssetName, false), (item.SourceAssetName, true) });
            if (MissingPageAsset(sourcePageId, head, references, out sharedSource) is { } missing)
                throw new FileNotFoundException("源页面附件尚未同步，已停止复制。", Absolute(missing));
            if (target != null && head["pdfPage"] is JsonObject pdf &&
                pdf["sourceAssetName"] is JsonValue name && name.TryGetValue<string>(out var sourceName) &&
                !string.IsNullOrWhiteSpace(sourceName))
            {
                if (pdf["sourceOwnerPageId"] is JsonValue owner && owner.TryGetValue<string>(out var ownerId) &&
                    !string.IsNullOrWhiteSpace(ownerId) && ownerId != sourcePageId)
                    sharedSource = ResolveAsset(sourceNotebookId, ownerId, sourceName);
                pdf["sourceOwnerPageId"] = targetPageId;
                target.AdditionalData = new(target.AdditionalData ?? []);
                target.AdditionalData["pdfPage"] = JsonSerializer.SerializeToElement(pdf);
            }
            sourceDocument.NotebookId = targetNotebookId;
            sourceDocument.PageId = targetPageId;
            sourceDocument.Revision = 0;
            sourceDocument.DiskStamp = null;
            var sourceAssets = AssetDirectory(sourcePageId);
            try
            {
                if (Directory.Exists(sourceAssets))
                    foreach (var source in Directory.EnumerateFiles(sourceAssets, "*", SearchOption.AllDirectories))
                    {
                        var destination = Path.Combine(targetAssets, Path.GetRelativePath(sourceAssets, source));
                        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
                        File.Copy(source, destination, overwrite: false);
                    }
                if (sharedSource != null)
                {
                    Directory.CreateDirectory(targetAssets);
                    File.Copy(sharedSource, Path.Combine(targetAssets, Path.GetFileName(sharedSource)), overwrite: true);
                }
                SavePage(sourceDocument);
            }
            catch
            {
                DeletePageDataCore(targetPageId);
                throw;
            }
        }
    }

    public void DeletePageData(string notebookId, string pageId)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(RootDirectory).BeginMutation();
        lock (_sync) DeletePageDataCore(pageId);
    }

    /// <summary>Removes content that never became a library page (failed creation or copy rollback).</summary>
    private void DeletePageDataCore(string pageId)
    {
        WorkspaceFolderMutation.RequireReady(RootDirectory);
        if (File.Exists(PendingPath(pageId))) File.Delete(PendingPath(pageId));
        if (Directory.Exists(PendingCopyAssets(pageId))) Directory.Delete(PendingCopyAssets(pageId), recursive: true);
        if (!_index.Pages.ContainsKey(pageId) && Directory.Exists(AssetDirectory(pageId))) Directory.Delete(AssetDirectory(pageId), recursive: true);
    }

    // ---- Names and atomic files --------------------------------------------------------------------------------

    private static string Combine(string parent, string name) => parent.Length == 0 ? name : parent + "/" + name;
    /// <summary>The absolute path of an index-relative path, with this platform's separators.</summary>
    private string Absolute(string relative) => Path.Combine(RootDirectory, relative.Replace('/', Path.DirectorySeparatorChar));

    private static bool IsSafeId(string id)
    {
        try { SafeId(id); return true; } catch (ArgumentException) { return false; }
    }

    public static string SafeId(string id)
    {
        // Same component rule as native sync and Android safeId: an ID that cannot sync must not name a local file.
        if (string.IsNullOrEmpty(id) || id.Length >= 240 || id[0] == '.' || id[^1] == '.' ||
            id.Any(character => !char.IsAsciiLetterOrDigit(character) && character is not ('.' or '-' or '_')))
            throw new ArgumentException("笔记标识无效。", nameof(id));
        return id;
    }

    // Stored names must pass SafeId and native-sync paths, so a non-ASCII extension is dropped.
    internal static string SafeExtension(string? extension)
    {
        var value = (extension ?? string.Empty).TrimStart('.').ToLowerInvariant();
        return value.Length is >= 1 and <= 12 && value.All(char.IsAsciiLetterOrDigit) ? "." + value : string.Empty;
    }

    public static string SafeAssetName(string name) => SafeId(name);

    /// <summary>Where the previous version of <paramref name="path"/> is kept: hidden under the library's .mojian.</summary>
    internal static string PreviousPath(string path)
    {
        var full = Path.GetFullPath(path);
        for (var directory = Path.GetDirectoryName(full); directory != null; directory = Path.GetDirectoryName(directory))
        {
            if (Path.GetFileName(directory) == FolderNames.HiddenRoot) break;
            var hidden = Path.Combine(directory, FolderNames.HiddenRoot);
            if (Directory.Exists(hidden) && Directory.EnumerateFileSystemEntries(directory).Any(entry => Path.GetFileName(entry) == FolderNames.HiddenRoot))
            {
                var relative = Path.GetRelativePath(directory, full);
                if (!relative.StartsWith(FolderNames.HiddenRoot + Path.DirectorySeparatorChar, StringComparison.Ordinal))
                    return Path.Combine(hidden, "previous", relative + ".previous");
                break;
            }
        }
        return full + ".previous";
    }

    public static void AtomicWrite(string path, string content)
        => AtomicWrite(path, Encoding.UTF8.GetBytes(content));

    public static void AtomicWrite(string path, ReadOnlySpan<byte> content)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var previous = PreviousPath(path);
        Directory.CreateDirectory(Path.GetDirectoryName(previous)!);
        // The temporary file sits beside the previous copy so a crash never leaves visible clutter in a notebook.
        var temporaryName = $".mojian-{Guid.NewGuid():N}.tmp";
        var temporary = Path.Combine(Path.GetDirectoryName(previous)!, temporaryName);
        if (Path.GetPathRoot(temporary) != Path.GetPathRoot(path)) temporary = Path.Combine(Path.GetDirectoryName(path)!, temporaryName);
        try
        {
            using (var stream = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            {
                stream.Write(content);
                stream.Flush(flushToDisk: true);
            }
            ReplaceWithRetry(temporary, path, previous);
        }
        finally { if (File.Exists(temporary)) File.Delete(temporary); }
    }

    // Antivirus scanners briefly open notes without FILE_SHARE_DELETE while hashing them, so File.Replace fails
    // with a sharing violation. Those locks clear within milliseconds; retry for a bounded time. A Replace that
    // already moved the old file to its previous copy leaves `path` missing, which the next attempt completes.
    private static readonly TimeSpan ReplaceRetryBudget = TimeSpan.FromSeconds(3);

    private static void ReplaceWithRetry(string temporary, string path, string previous)
    {
        var elapsed = System.Diagnostics.Stopwatch.StartNew();
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                if (File.Exists(path)) File.Replace(temporary, path, previous);
                else File.Move(temporary, path);
                return;
            }
            catch (Exception error) when (IsTransientLock(error) && elapsed.Elapsed < ReplaceRetryBudget)
            {
                Thread.Sleep(Math.Min(20 << Math.Min(attempt, 4), 200));
            }
        }
    }

    private static bool IsTransientLock(Exception error) => error switch
    {
        UnauthorizedAccessException => true,
        // ERROR_SHARING_VIOLATION, ERROR_LOCK_VIOLATION, ERROR_UNABLE_TO_REMOVE_REPLACED,
        // ERROR_UNABLE_TO_MOVE_REPLACEMENT(_2).
        IOException io => (io.HResult & 0xFFFF) is 32 or 33 or 1175 or 1176 or 1177,
        _ => false,
    };

    private void SaveWelcomePage(NotebookWorkspace notebook)
    {
        var page = notebook.SelectedPage();
        if (page == null) return;
        var doc = new PageDocument(notebook.Id, page.Id) { DiskStamp = PageStamp(PagePath(page.Id)) };
        doc.TextItems.Add(new TextItem
        {
            X = 72,
            Y = 110,
            Width = 520,
            Height = 160,
            FontSize = 22,
            Bold = true,
            Text = "这是你的本地工作区\n\n用鼠标或手写笔直接书写。左侧的目录对应工作区里的真实文件夹。",
        });
        SavePage(doc);
    }

    private static void NormalizeSelections(NotebookLibrary library)
    {
        foreach (var notebook in library.Notebooks)
        {
            if (notebook.FocusedSectionId == null && string.IsNullOrEmpty(notebook.SelectedPageId))
                notebook.FocusedSectionId = notebook.FlattenAllSections().FirstOrDefault()?.Id;
            if (notebook.FocusedSectionId != null && notebook.FindSection(notebook.FocusedSectionId) == null)
                notebook.FocusedSectionId = notebook.FlattenAllSections().FirstOrDefault()?.Id;
            if (notebook.SelectedPage() == null) notebook.SelectFirstPage();
        }
    }

    internal static void RestoreMissingCurrent(string path)
    {
        var previous = PreviousPath(path);
        if (!File.Exists(path) && File.Exists(previous)) File.Copy(previous, path);
    }

    /// <summary>
    /// Only a never-used folder may be seeded. Notes, a native clone marker or sync state mean the library was lost
    /// and loading must stop instead of creating a replacement.
    /// </summary>
    public static bool IsNewWorkspace(string root) =>
        !File.Exists(Path.Combine(root, ".mojian-native-workspace")) && !Directory.Exists(Path.Combine(root, ".mojian-sync")) &&
        !new[] { "assets", "previous", "pending", "structure-recovery", "legacy-v2", FolderNames.DuplicateAdoption }
            .Any(name => Directory.Exists(Path.Combine(root, FolderNames.HiddenRoot, name))) &&
        !Path.Exists(NativeSyncStorage.EmptyLibraryMarker(root)) &&
        !Directory.EnumerateFileSystemEntries(root).Any(entry => !Path.GetFileName(entry).StartsWith('.'));

    internal static T ReadRecoverable<T>(string path, JsonSerializerOptions options, Func<T, bool>? valid = null, string? recoveryRoot = null) where T : class
    {
        T Read(string source)
        {
            using var stream = File.OpenRead(source);
            var result = JsonSerializer.Deserialize<T>(stream, options);
            if (result == null || valid?.Invoke(result) == false) throw new JsonException("笔记数据无效。");
            return result;
        }
        try { return Read(path); }
        catch (JsonException error)
        {
            PreserveCorruptFile(path, recoveryRoot);
            var previous = PreviousPath(path);
            if (!File.Exists(previous))
                throw new InvalidDataException($"无法读取笔记数据，原文件已保留：{path}", error);
            T recovered;
            try { recovered = Read(previous); }
            catch (JsonException previousError)
            {
                throw new InvalidDataException($"当前和恢复版本均无效，已停止加载：{path}", previousError);
            }
            File.Copy(previous, path, overwrite: true);
            return recovered;
        }
    }

    // Corrupt copies mirror their relative path under a hidden directory, outside the synchronized notebooks.
    public const string CorruptRecoveryDirectory = ".mojian-corrupt.previous";

    private static void PreserveCorruptFile(string path, string? recoveryRoot)
    {
        if (!File.Exists(path)) return;
        var name = $"{Path.GetFileName(path)}.corrupt-{DateTime.UtcNow:yyyyMMdd-HHmmss}-{Guid.NewGuid():N}";
        var directory = recoveryRoot == null ? Path.GetDirectoryName(path)!
            : Path.Combine(recoveryRoot, CorruptRecoveryDirectory, Path.GetDirectoryName(Path.GetRelativePath(recoveryRoot, path)) ?? "");
        Directory.CreateDirectory(directory);
        File.Copy(path, Path.Combine(directory, name), overwrite: false);
    }
}

public sealed class PageContentMissingException(string notebookId, string pageId)
    : IOException($"页面内容尚未同步，已停止加载：{notebookId}/{pageId}");

/// <summary>The folder library is empty because it has not been received yet (just after the v2 layout was retired).</summary>
public sealed class FirstReceiveRequiredException(string root) : IOException("正在接收文件夹格式笔记")
{
    public string Root { get; } = root;
}
public sealed class WorkspaceLibraryMissingException(string root, string? detail = null)
    : IOException(detail ?? $"笔记库为空，但目录已有同步状态或数据，已停止加载：{root}")
{
    public string Root { get; } = root;
}
public sealed class PreferencesStore
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        WriteIndented = true,
    };

    public string FilePath { get; }

    public PreferencesStore(string? filePath = null)
    {
        FilePath = filePath ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "Mojian",
            "preferences.json");
    }

    public AppPreferences Load()
    {
        WorkspaceStore.RestoreMissingCurrent(FilePath);
        if (!File.Exists(FilePath)) return new AppPreferences();
        return WorkspaceStore.ReadRecoverable<AppPreferences>(FilePath, JsonOptions);
    }

    public void Save(AppPreferences preferences) => WorkspaceStore.AtomicWrite(FilePath, JsonSerializer.Serialize(preferences, JsonOptions));
}
