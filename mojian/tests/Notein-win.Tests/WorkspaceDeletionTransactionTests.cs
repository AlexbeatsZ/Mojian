using System.IO;
using System.Text.Json;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win.Tests;

public class WorkspaceDeletionTransactionTests
{
    private sealed class TemporaryDirectory : IDisposable
    {
        public string Path { get; } = System.IO.Path.Combine(System.IO.Path.GetTempPath(), ".agents", "mojian-deletion-tests", Guid.NewGuid().ToString("N"));
        public TemporaryDirectory() => Directory.CreateDirectory(Path);
        public void Dispose() => Directory.Delete(Path, true);
    }

    [Fact]
    public void RollbackAndRestartPreserveFileCreatedAfterStaging()
    {
        using var temp = new TemporaryDirectory();
        var path = Path.Combine(temp.Path, "page.json");
        File.WriteAllText(path, "old");
        Assert.Throws<IOException>(() => WorkspaceDeletionTransaction.Execute(temp.Path, new[] { path }, () =>
        {
            File.WriteAllText(path, "new edit");
            throw new IOException("index refused");
        }));
        Assert.Equal("new edit", File.ReadAllText(path));
        WorkspaceDeletionTransaction.Recover(temp.Path, _ => true);
        Assert.Equal("new edit", File.ReadAllText(path));
    }

    [Fact]
    public void LateAutosaveOfDeletedDocumentDoesNotResurrectPage()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var deleted = vm.PrimaryDocument!;
        var notebook = vm.ActiveWorkspace;
        var path = vm.Store.GetPageDocumentPath(notebook.Id, deleted.PageId);
        Assert.True(vm.DeletePage(notebook.FocusedSectionId!, deleted.PageId));
        vm.QueueSaveDocument(deleted);
        vm.SaveAll();
        Assert.False(File.Exists(path));
        var reloaded = new WorkspaceStore(vm.Store.RootDirectory).LoadLibrary();
        Assert.Null(reloaded.Notebooks.First(item => item.Id == notebook.Id).FindPage(deleted.PageId, out _));
        Assert.False(File.Exists(path));
    }

    [Fact]
    public void FailedIndexCommitRestoresPageAssetsAndPreviousRevision()
    {
        using var temp = new TemporaryDirectory();
        var paths = new[] { "notebooks/book/pages/page.json", "notebooks/book/pages/page.json.previous", "notebooks/book/assets/page/image.png" }
            .Select(relative => Path.Combine(temp.Path, relative)).ToArray();
        foreach (var path in paths) { Directory.CreateDirectory(Path.GetDirectoryName(path)!); File.WriteAllText(path, path); }

        Assert.Throws<IOException>(() => WorkspaceDeletionTransaction.Execute(temp.Path, paths, () => throw new IOException("index locked")));

        foreach (var path in paths) Assert.Equal(path, File.ReadAllText(path));
    }

    [Fact]
    public void StoreSaveInvalidatesPreparedSnapshotFromAnotherInstance()
    {
        using var temp = new TemporaryDirectory();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var secondStore = new WorkspaceStore(temp.Path + System.IO.Path.DirectorySeparatorChar);
        secondStore.LoadLibrary();
        var epoch = NativeSyncMutationEpoch.ForRoot(temp.Path);
        var before = epoch.Capture() ?? throw new InvalidOperationException("Unexpected active mutation");
        library.ActiveNotebook.Title = "after preparation";
        secondStore.SaveLibrary(library);

        var published = false;
        Assert.Same(epoch, NativeSyncMutationEpoch.ForRoot(secondStore.RootDirectory));
        Assert.NotEqual(before, epoch.Capture());
        Assert.False(epoch.PublishIfUnchanged(before, () => published = true));
        Assert.False(published);
        Assert.Equal("after preparation", store.LoadLibrary().ActiveNotebook.Title);
    }

    [Fact]
    public void CommittedDeletionRetainsRecoveryAndDoesNotRestoreUnreferencedContent()
    {
        using var temp = new TemporaryDirectory();
        var path = Path.Combine(temp.Path, "page.json");
        File.WriteAllText(path, "old");
        WorkspaceDeletionTransaction.Execute(temp.Path, new[] { path }, () => { });

        WorkspaceDeletionTransaction.Recover(temp.Path, _ => false);
        Assert.False(File.Exists(path));
        WorkspaceDeletionTransaction.Recover(temp.Path, _ => true);
        Assert.Equal("old", File.ReadAllText(path));
        File.WriteAllText(path, "new reference");
        WorkspaceDeletionTransaction.Recover(temp.Path, _ => true);
        Assert.Equal("new reference", File.ReadAllText(path));
    }

    [Fact]
    public void RestartWithOriginalIndexRecoversInterruptedStaging()
    {
        using var temp = new TemporaryDirectory();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var notebook = library.ActiveNotebook;
        var page = notebook.SelectedPage()!;
        var path = store.GetPageDocumentPath(notebook.Id, page.Id);
        var original = File.ReadAllText(path);
        WorkspaceDeletionTransaction.Execute(temp.Path, new[] { path }, () => { });
        // A crash between staging and commit leaves the staging folder without its commit mark.
        foreach (var mark in Directory.EnumerateFiles(Path.Combine(temp.Path, ".mojian-deletions.previous"), "committed", SearchOption.AllDirectories)) File.Delete(mark);

        new WorkspaceStore(temp.Path).LoadLibrary();

        Assert.Equal(original, File.ReadAllText(path));
    }

    [Fact]
    public void V2DeletionWithoutCommitMarkIsNeverRestoredIntoFolderLibrary()
    {
        using var temp = new TemporaryDirectory();
        new WorkspaceStore(temp.Path).LoadLibrary();
        // Deletions made by v2 clients have no commit mark; OMEN 0.9.2 resurrected them as a "notebooks" folder.
        var staged = Path.Combine(temp.Path, ".mojian-deletions.previous", "old");
        const string relative = "notebooks/notebook-old/pages/page-old.json";
        Directory.CreateDirectory(Path.Combine(staged, "files", "notebooks", "notebook-old", "pages"));
        File.WriteAllText(Path.Combine(staged, "files", relative), "{}");
        File.WriteAllText(Path.Combine(staged, "manifest.json"), JsonSerializer.Serialize(new[] { relative.Replace('/', Path.DirectorySeparatorChar) }));

        var library = new WorkspaceStore(temp.Path).LoadLibrary();

        Assert.False(Directory.Exists(Path.Combine(temp.Path, "notebooks")));
        Assert.DoesNotContain(library.Notebooks, notebook => notebook.Title == "notebooks");
        Assert.True(File.Exists(Path.Combine(staged, "files", relative)));
    }

    [Fact]
    public void ExternalLibraryChangeRejectsDeletionBeforeStaging()
    {
        using var temp = new TemporaryDirectory();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var notebook = library.ActiveNotebook;
        var path = store.GetPageDocumentPath(notebook.Id, notebook.SelectedPage()!.Id);
        FolderLibraryFixture.SimulateRemoteChange(store.RootDirectory);
        var candidate = library.CopyForSave();
        candidate.DeleteNotebook(notebook.Id);

        Assert.Throws<IOException>(() => store.CommitDeletion(candidate, notebook.Id));

        Assert.True(File.Exists(path));
        Assert.Contains(library.Notebooks, item => item.Id == notebook.Id);
    }

    [Fact]
    public void ViewModelKeepsOriginalLibraryAndDocumentWhenDeletionIsRejected()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var library = vm.Library;
        var document = vm.PrimaryDocument;
        var notebook = vm.ActiveWorkspace;
        var page = notebook.SelectedPage()!;
        FolderLibraryFixture.SimulateRemoteChange(vm.Store.RootDirectory);

        Assert.Throws<IOException>(() => vm.DeletePage(notebook.FocusedSectionId!, page.Id));

        Assert.Same(library, vm.Library);
        Assert.Same(document, vm.PrimaryDocument);
        Assert.NotNull(notebook.FindPage(page.Id, out _));
        Assert.True(File.Exists(vm.Store.GetPageDocumentPath(notebook.Id, page.Id)));
    }

    [Fact]
    public void IncomingIsRejectedAfterLocalSaveFailureEvenWhenEditorIsIdle()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        FolderLibraryFixture.SimulateRemoteChange(vm.Store.RootDirectory);
        Assert.Throws<IOException>(() => vm.SaveAll());
        var applied = false;

        Assert.False(vm.TryApplyNativeSync(() => applied = true, () => true));

        Assert.False(applied);
        Assert.True(vm.HasSaveError);
    }

    [Fact]
    public void IncomingReloadRefusalLocksEditingUntilOfflineReloadCompletes()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var queue = Assert.IsType<PageSaveQueue>(typeof(MainViewModel).GetField("_pageSaves", System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)!.GetValue(vm));
        try
        {
            Assert.Throws<IOException>(() => vm.TryApplyNativeSync(() => vm.QueueSaveDocument(vm.PrimaryDocument), () => true));
            Assert.True(vm.NativeSyncRecoveryRequired);
            Assert.False(vm.CanApplyNativeSync);
            Assert.Throws<IOException>(() => vm.SaveAll());
        }
        finally { queue.Flush(); }

        Assert.True(vm.TryRecoverNativeSync(() => { }));
        Assert.False(vm.NativeSyncRecoveryRequired);
        Assert.True(vm.CanApplyNativeSync);
    }

    [Fact]
    public void IncomingFailureLocksSavingUntilOfflineRecoveryAndReloadComplete()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var descriptor = FolderLibraryFixture.Descriptor(vm.Store.RootDirectory);
        var original = File.ReadAllText(descriptor);
        Assert.Throws<IOException>(() => vm.TryApplyNativeSync(() =>
        {
            File.WriteAllText(descriptor, "partial incoming");
            throw new IOException("apply interrupted");
        }, () => true));

        Assert.True(vm.NativeSyncRecoveryRequired);
        Assert.False(vm.CanApplyNativeSync);
        Assert.Throws<IOException>(() => vm.SaveAll());
        Assert.Equal("partial incoming", File.ReadAllText(descriptor));
        Assert.Throws<IOException>(() => vm.TryRecoverNativeSync(() => throw new IOException("recovery failed")));
        Assert.True(vm.NativeSyncRecoveryRequired);

        Assert.True(vm.TryRecoverNativeSync(() => File.WriteAllText(descriptor, original)));

        Assert.False(vm.NativeSyncRecoveryRequired);
        Assert.True(vm.CanApplyNativeSync);
        Assert.Equal(original, File.ReadAllText(descriptor));
    }
}
