using System.IO;
using System.Text.Json;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win.Tests;

public class WorkspaceFolderMutationTests
{
    private sealed class TemporaryDirectory : IDisposable
    {
        public string Path { get; } = System.IO.Path.Combine(System.IO.Path.GetTempPath(), ".agents", "mojian-folder-mutation", Guid.NewGuid().ToString("N"));
        public TemporaryDirectory() => Directory.CreateDirectory(Path);
        public void Dispose() => Directory.Delete(Path, true);
    }

    [Fact]
    public void RestartReversesPartiallyPublishedParentAndPageMovesBeforeReading()
    {
        using var temp = new TemporaryDirectory();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var notebook = library.ActiveNotebook;
        notebook.Title = "Book";
        var section = notebook.Sections[0];
        section.Title = "Nested";
        var page = section.Pages[0];
        page.Title = "A";
        store.SaveLibrary(library);
        var original = File.ReadAllBytes(store.GetPageDocumentPath(notebook.Id, page.Id));
        var pending = Path.Combine(temp.Path, ".mojian", "structure-transaction", "pending");
        Directory.CreateDirectory(pending);
        var moves = new[]
        {
            ("Book/Nested/A.mojian", ".mojian/structure-transaction/pending/item-page"),
            ("Book", ".mojian/structure-transaction/pending/item-folder"),
            (".mojian/structure-transaction/pending/item-folder", "Renamed"),
            (".mojian/structure-transaction/pending/item-page", "Renamed/Nested/A.mojian"),
        };
        for (var i = 0; i < moves.Length; i++)
        {
            var (from, to) = moves[i];
            File.WriteAllText(Path.Combine(pending, $"{i + 1:D10}.json"), JsonSerializer.Serialize(new { From = from, To = to }));
            var source = Path.Combine(temp.Path, from);
            var target = Path.Combine(temp.Path, to);
            if (Directory.Exists(source)) Directory.Move(source, target);
            else File.Move(source, target);
        }

        Assert.Null(NativeSyncMutationEpoch.ForRoot(temp.Path).Capture());
        File.WriteAllText(Path.Combine(temp.Path, ".mojian-native-workspace"), Guid.NewGuid().ToString("N"));
        using var sync = new NativeSyncClient(temp.Path, "http://127.0.0.1:1", "temporary");
        Assert.Throws<IOException>(() => sync.Scan());
        Assert.Throws<IOException>(() => store.GetPageDocumentPath(notebook.Id, page.Id));
        var restarted = new WorkspaceStore(temp.Path);
        Assert.Equal("Book", restarted.LoadLibrary().ActiveNotebook.Title);
        Assert.Equal(original, File.ReadAllBytes(restarted.GetPageDocumentPath(notebook.Id, page.Id)));
        Assert.False(Directory.Exists(Path.Combine(temp.Path, "Renamed")));
        Assert.NotNull(NativeSyncMutationEpoch.ForRoot(temp.Path).Capture());
        Assert.True(sync.Scan().ContainsKey("Book/Nested/A.mojian"));
    }

    [Fact]
    public void FailedLibraryPublicationRollsBackDirectoriesAndPreservesUnknownFile()
    {
        using var temp = new TemporaryDirectory();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var notebook = library.ActiveNotebook;
        notebook.Title = "Book";
        var section = notebook.Sections[0];
        section.Title = "Nested";
        section.Pages[0].Title = "A";
        store.SaveLibrary(library);
        var source = store.GetPageDocumentPath(notebook.Id, section.Pages[0].Id);
        var original = File.ReadAllBytes(source);
        var occupied = Path.Combine(temp.Path, "Book", "Nested", "Occupied.mojian");
        // This file is unreadable as a Mojian page, but it still belongs to the user.
        File.WriteAllText(occupied, "user file");
        library = store.LoadLibrary();
        notebook = library.ActiveNotebook;
        notebook.Title = "Renamed";
        notebook.Sections[0].Pages[0].Title = "Occupied";

        Assert.Throws<IOException>(() => store.SaveLibrary(library));

        Assert.Equal(original, File.ReadAllBytes(source));
        Assert.Equal("user file", File.ReadAllText(occupied));
        Assert.False(Directory.Exists(Path.Combine(temp.Path, "Renamed")));
        Assert.NotNull(NativeSyncMutationEpoch.ForRoot(temp.Path).Capture());
        Assert.Equal("Book", new WorkspaceStore(temp.Path).LoadLibrary().ActiveNotebook.Title);
    }

    [Fact]
    public void SignatureFailureAfterMovesRollsBackTheSaveAndCanBeRetried()
    {
        using var temp = new TemporaryDirectory();
        var moved = Path.Combine(temp.Path, "Renamed");
        var failSignature = true;
        var store = new WorkspaceStore(temp.Path, () =>
        {
            if (failSignature && Directory.Exists(moved)) throw new IOException("Cannot enumerate installed folders");
        });
        var library = store.LoadLibrary();
        var original = library.ActiveNotebook.Title;
        var originalPath = Path.Combine(temp.Path, original);
        var page = library.ActiveNotebook.Sections[0].Pages[0];
        var source = store.GetPageDocumentPath(library.ActiveNotebook.Id, page.Id);
        var content = File.ReadAllBytes(source);
        library.ActiveNotebook.Title = "Renamed";

        var failure = Assert.Throws<IOException>(() => store.SaveLibrary(library));
        Assert.Equal("Cannot enumerate installed folders", failure.Message);
        Assert.False(Directory.Exists(moved));
        Assert.True(Directory.Exists(originalPath));
        Assert.Equal(content, File.ReadAllBytes(source));
        Assert.NotNull(NativeSyncMutationEpoch.ForRoot(temp.Path).Capture());

        failSignature = false;
        Assert.True(store.SaveLibrary(library));
        Assert.Equal("Renamed", new WorkspaceStore(temp.Path).LoadLibrary().ActiveNotebook.Title);
    }

    [Fact]
    public void OccupiedRollbackLocksEditingAndSyncUntilRecoveryAndReload()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var vm = new MainViewModel(root, new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var page = vm.PrimaryDocument!;
        var source = vm.Store.GetPageDocumentPath(page.NotebookId, page.PageId);
        var pending = Path.Combine(root, ".mojian", "structure-transaction", "pending");
        Directory.CreateDirectory(pending);
        var staged = Path.Combine(pending, "item-page");
        File.WriteAllText(Path.Combine(pending, "0000000001.json"), JsonSerializer.Serialize(new
        {
            From = Path.GetRelativePath(root, source).Replace('\\', '/'),
            To = ".mojian/structure-transaction/pending/item-page",
        }));
        File.Move(source, staged);
        File.WriteAllText(source, "external version");
        File.WriteAllText(Path.Combine(root, ".mojian-native-workspace"), Guid.NewGuid().ToString("N"));
        using var sync = new NativeSyncClient(root, "http://127.0.0.1:1", "temporary");

        Assert.Throws<IOException>(vm.SaveAll);
        Assert.True(vm.NativeSyncRecoveryRequired);
        Assert.False(vm.CanApplyNativeSync);
        Assert.Throws<IOException>(() => sync.Scan());
        Assert.Throws<IOException>(() => vm.TryRecoverFolderStructure());
        Assert.True(vm.NativeSyncRecoveryRequired);
        Assert.Equal("external version", File.ReadAllText(source));

        File.Move(source, Path.Combine(temp.Path, "external.txt"));
        var descriptor = FolderLibraryFixture.Descriptor(root);
        using (var lockedDescriptor = File.Open(descriptor, FileMode.Open, FileAccess.ReadWrite, FileShare.None))
        {
            Assert.Throws<IOException>(() => vm.TryRecoverFolderStructure());
            Assert.False(Directory.Exists(pending)); // Disk rollback finished, but reloading the library failed.
            Assert.True(vm.NativeSyncRecoveryRequired);
            Assert.Throws<IOException>(() => sync.Scan());
        }
        Assert.True(vm.TryRecoverFolderStructure());
        Assert.False(vm.NativeSyncRecoveryRequired);
        Assert.True(vm.CanApplyNativeSync);
        Assert.Equal(page.PageId, vm.PrimaryDocument!.PageId);
        Assert.True(sync.Scan().ContainsKey(Path.GetRelativePath(root, source).Replace('\\', '/')));
    }

    [Fact]
    public void PendingAdoptionBlocksExistingStoreAndIncomingUntilRecoveryAndReload()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var vm = new MainViewModel(root, new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var page = vm.PrimaryDocument!;
        var file = vm.Store.GetPageDocumentPath(page.NotebookId, page.PageId);
        var before = File.ReadAllBytes(file);
        var receipt = Path.Combine(root, ".mojian", "duplicate-adoption", "page-00000000000000000000000000000001");
        Directory.CreateDirectory(receipt);
        Assert.Throws<IOException>(() => vm.Store.WritePageSnapshot(page));
        Assert.Throws<IOException>(() => vm.Store.WriteAsset(page.NotebookId, page.PageId, ".png", [1, 2]));
        Assert.Equal(before, File.ReadAllBytes(file));
        Assert.False(vm.RefreshSharedWorkspace());
        Assert.True(vm.NativeSyncRecoveryRequired);
        Assert.Null(NativeSyncMutationEpoch.ForRoot(root).Capture());

        File.WriteAllText(Path.Combine(root, ".mojian-native-workspace"), Guid.NewGuid().ToString("N"));
        var syncFolder = Directory.CreateDirectory(Path.Combine(root, ".mojian-sync")).FullName;
        var incoming = Path.Combine(syncFolder, "deferred-incoming.json");
        var state = new NativeSyncState { Endpoint = "http://127.0.0.1:1/", WorkspaceId = Guid.NewGuid().ToString("N") };
        NativeSyncStorage.Save(Path.Combine(syncFolder, "state.json"), state);
        NativeSyncStorage.Save(incoming, new NativeSyncIncoming(state.WorkspaceId, 1,
            new() { ["Remote folder"] = new(null, new(NativeSyncIdentity.Directory, 1)) }));
        using var sync = NativeSyncClient.ForLocalRecovery(root);
        Assert.False(sync.RecoverPendingIncoming());
        Assert.Contains("复制页接纳尚未完成", sync.Status);
        Assert.True(File.Exists(incoming));
        Assert.False(File.Exists(Path.Combine(syncFolder, "incoming.json")));
        Assert.False(Directory.Exists(Path.Combine(root, "Remote folder")));

        Assert.True(vm.TryRecoverFolderStructure());
        Assert.False(Directory.Exists(receipt));
        Assert.False(vm.NativeSyncRecoveryRequired);
        Assert.Equal(page.PageId, vm.PrimaryDocument!.PageId);
        Assert.NotNull(NativeSyncMutationEpoch.ForRoot(root).Capture());
        vm.Store.WritePageSnapshot(vm.PrimaryDocument);
        var asset = vm.Store.WriteAsset(page.NotebookId, page.PageId, ".png", [1, 2]);
        Assert.True(File.Exists(vm.Store.ResolveAsset(page.NotebookId, page.PageId, asset)));
        Assert.True(sync.RecoverPendingIncoming());
        Assert.True(Directory.Exists(Path.Combine(root, "Remote folder")));
    }

    [Fact]
    public void SwappedPagesAndMovedChildSurviveDeletedParent()
    {
        using var temp = new TemporaryDirectory();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var book = library.ActiveNotebook;
        book.Title = "Book";
        var nested = book.Sections[0];
        nested.Title = "Nested";
        var a = nested.Pages[0];
        a.Title = "A";
        var b = new Notein_win.Models.NotePage { Title = "B" };
        nested.Pages.Add(b);
        store.SaveLibrary(library);
        var aBytes = File.ReadAllBytes(store.GetPageDocumentPath(book.Id, a.Id));
        File.WriteAllText(Path.Combine(temp.Path, "Book", "external.txt"), "keep");
        var keep = new Notein_win.Models.NotebookWorkspace { Title = "Keep", Sections = [nested] };
        library.Notebooks = [keep];
        a.Title = "B";
        b.Title = "A";

        store.SaveLibrary(library);

        Assert.False(Directory.Exists(Path.Combine(temp.Path, "Book")));
        var reloaded = new WorkspaceStore(temp.Path);
        Assert.Equal("Keep", reloaded.LoadLibrary().ActiveNotebook.Title);
        Assert.Equal(aBytes, File.ReadAllBytes(reloaded.GetPageDocumentPath(keep.Id, a.Id)));
        Assert.Equal("B.mojian", Path.GetFileName(reloaded.GetPageDocumentPath(keep.Id, a.Id)));
        Assert.Equal("A.mojian", Path.GetFileName(reloaded.GetPageDocumentPath(keep.Id, b.Id)));
        var archived = Directory.EnumerateFiles(Path.Combine(temp.Path, ".mojian", "structure-recovery"),
            "external.txt", SearchOption.AllDirectories).Single();
        Assert.Equal("keep", File.ReadAllText(archived));
    }
}
