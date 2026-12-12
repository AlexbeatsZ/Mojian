using System.IO;
using System.Text.Json;
using Notein_win.Controls;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win.Tests;

public sealed class FolderManagementTests
{
    [Fact]
    public void FoldersMoveBetweenLevelsWithDirectPagesAndKeepBothLiveCanvases() => WpfTestExecutor.Run(() =>
    {
        using var scratch = new Scratch();
        var model = scratch.Open();
        var sampleId = model.ActiveWorkspace.Id;
        model.AddNotebook("Source");
        var source = model.SelectedFolderId!;
        var first = model.AddPage("Left", model.LastPageAppearance)!;
        var second = model.AddPage("Right", model.LastPageAppearance)!;
        model.NavigateToPage(source, first.Id);
        model.ToggleSplitViewCommand.Execute(null);
        model.AddChildSection(source, "Child");
        var child = model.SelectedFolderId!;
        model.FocusCanvas(CanvasSlot.Right);
        model.AddPage("Nested", model.LastPageAppearance);
        model.NavigateToPage(source, second.Id);
        model.FocusCanvas(CanvasSlot.Left);
        Assert.Equal(first.Id, model.PrimaryDocument?.PageId);
        Assert.Equal(second.Id, model.SecondaryDocument?.PageId);

        var left = model.PrimaryDocument!;
        var right = model.SecondaryDocument!;
        left.Viewport.Scale = 2.0f;
        right.Viewport.TranslationY = 63;
        left.TextItems.Add(new TextItem { Id = "left-text", Text = "left before debounce" });
        right.TextItems.Add(new TextItem { Id = "right-text", Text = "right before debounce" });
        left.HasPendingContentChanges = right.HasPendingContentChanges = true;
        var oldLeftPath = model.Store.GetPageDocumentPath(source, first.Id);
        var oldPrevious = WorkspaceStore.PreviousPath(oldLeftPath);
        model.SaveDocument(left);
        Assert.True(File.Exists(oldPrevious));

        model.AddNotebook("Target");
        var target = model.SelectedFolderId!;
        Assert.True(model.MoveFolder(source, target));
        Assert.False(model.MoveFolder(target, child));
        Assert.False(model.CopyFolder(target, child));
        Assert.False(model.MergeFolder(target, child));
        Assert.Same(left, model.PrimaryDocument);
        Assert.Same(right, model.SecondaryDocument);
        Assert.Equal(target, left.NotebookId);
        Assert.Equal(target, right.NotebookId);
        Assert.Equal(2f, left.Viewport.Scale);
        Assert.Equal(63f, right.Viewport.TranslationY);
        Assert.Same(first, model.Library.FindPageLocation(first.Id)!.Value.Page);
        Assert.Same(second, model.Library.FindPageLocation(second.Id)!.Value.Page);
        Assert.Equal("left before debounce", Assert.Single(model.Store.LoadPage(target, first.Id).TextItems).Text);
        Assert.Equal("right before debounce", Assert.Single(model.Store.LoadPage(target, second.Id).TextItems).Text);
        var newPath = model.Store.GetPageDocumentPath(target, first.Id);
        Assert.True(File.Exists(WorkspaceStore.PreviousPath(newPath)));
        Assert.False(File.Exists(oldPrevious));

        Assert.True(model.MoveFolder(source, null));
        Assert.Equal(source, left.NotebookId);
        Assert.Equal(source, right.NotebookId);
        Assert.Equal(source, model.Library.FindFolder(child)!.Root.Id);
        Assert.True(model.RefreshSharedWorkspace(force: true));
        var pageLink = new MojianLink(target, source, second.Id);
        Assert.True(model.NavigateToLink(pageLink));
        Assert.Equal(second.Id, model.FocusedDocument!.PageId);
        Assert.True(model.NavigateToLink(new MojianLink(target, child)));
        Assert.Equal(child, model.SelectedFolderId);
        Assert.Equal(second.Id, model.FocusedDocument.PageId);
        Assert.True(model.DeleteFolder(sampleId));
    });

    [Fact]
    public void CrossRootCopyOwnsPdfSourceAndMergeKeepsSurvivingPages()
    {
        using var scratch = new Scratch();
        var model = scratch.Open();
        var originalDocument = model.FocusedDocument;
        model.AddNotebook("Source");
        var source = model.SelectedFolderId!;
        var path = Path.Combine(scratch.Path, "source.pdf");
        File.WriteAllText(path, "fixture pdf");
        var pdf = model.AddPdfPage("PDF", new RenderedPdfPage(1, 1, 100, 200, [1, 2, 3]), path, false)!;
        var pdfPage = model.Library.FindPageLocation(pdf.PageId)!.Value.Page;
        var sourceName = pdfPage.PdfSourceAssetName!;
        var shared = model.AddPage("Shared PDF", model.LastPageAppearance)!;
        shared.IsPdfPage = true;
        shared.PdfSourceAssetName = sourceName;
        shared.AdditionalData = new() { ["pdfPage"] = JsonSerializer.SerializeToElement(new { sourceOwnerPageId = pdf.PageId, sourceAssetName = sourceName }) };
        model.FocusedDocument!.Objects.Add(new PageObject { Kind = PageObjectKind.PdfPrintout, SourceAssetName = sourceName });
        model.SaveDocument(model.FocusedDocument);
        model.SaveAll();

        model.AddNotebook("Target");
        var target = model.SelectedFolderId!;
        var editDocument = model.FocusedDocument;
        Assert.True(model.CopyFolder(source, target));
        Assert.True(model.CopyFolder(source, target));
        var copiedFolders = model.Library.FindFolder(target)!.Children.ToArray();
        Assert.Equal(new[] { "Source", "Source (2)" }, copiedFolders.Select(folder => folder.Title));
        var copy = copiedFolders[0].Pages.Single(page => page.Title == "Shared PDF");
        Assert.NotEqual(shared.Id, copy.Id);
        Assert.Equal(copy.Id, copy.AdditionalData!["pdfPage"].GetProperty("sourceOwnerPageId").GetString());
        Assert.Equal("fixture pdf", File.ReadAllText(model.Store.ResolveAsset(target, copy.Id, sourceName)));
        Assert.Same(editDocument, model.FocusedDocument);
        Assert.True(model.RenameFolder(copiedFolders[1].Id, "Renamed copy"));
        Assert.True(model.DeleteFolder(copiedFolders[1].Id));
        Assert.All(copiedFolders[1].Pages, page =>
            Assert.False(File.Exists(model.Store.GetPageDocumentPath(target, page.Id))));

        var extra = model.CopyPage(source, pdf.PageId, target)!;
        Assert.NotEqual(pdf.PageId, extra.Id);
        Assert.Equal("fixture pdf", File.ReadAllText(model.Store.ResolveAsset(target, extra.Id, sourceName)));
        Assert.True(model.MergeFolder(source, target));
        Assert.Same(editDocument, model.FocusedDocument);
        Assert.Equal(target, model.Library.FindPageLocation(pdf.PageId)!.Value.Notebook.Id);
        Assert.Equal(target, editDocument!.NotebookId);
        Assert.NotSame(originalDocument, editDocument);
        Assert.Equal("fixture pdf", File.ReadAllText(model.Store.ResolveAsset(target, pdf.PageId, sourceName)));
        Assert.True(model.DeletePage(target, pdf.PageId));
        Assert.Equal("fixture pdf", File.ReadAllText(model.Store.ResolveAsset(target, copy.Id, sourceName)));
        var reopened = scratch.Open();
        Assert.NotNull(reopened.Library.FindPageLocation(copy.Id));
        Assert.NotNull(reopened.Library.FindPageLocation(shared.Id));
        Assert.Null(reopened.Library.FindFolder(copiedFolders[1].Id));
    }

    [Fact]
    public void EmptyCheckpointOpensWithoutSeedButLiveCheckpointRefusesLostFolder()
    {
        using var scratch = new Scratch();
        var root = Path.Combine(scratch.Path, "checkpoint");
        Directory.CreateDirectory(root);
        File.WriteAllText(Path.Combine(root, ".mojian-native-workspace"), "synthetic fixture");
        var checkpoint = Path.Combine(root, ".mojian-sync", "state.json");
        var state = new NativeSyncState { WorkspaceId = Guid.NewGuid().ToString("N"), Revision = 1 };
        state.Files["Folder"] = new(NativeSyncIdentity.Directory, 1);
        NativeSyncStorage.Save(checkpoint, state);
        var store = new WorkspaceStore(root);
        Assert.Throws<WorkspaceLibraryMissingException>(store.LoadLibrary);
        state.Files["Folder"] = new(null, 1);
        NativeSyncStorage.Save(checkpoint, state);
        Assert.Empty(store.LoadLibrary().Notebooks);
        state.Files["Folder/Page.mojian"] = new(new string('a', 64), 1);
        NativeSyncStorage.Save(checkpoint, state);
        Assert.Throws<WorkspaceLibraryMissingException>(store.LoadLibrary);
    }

    private sealed class Scratch : IDisposable
    {
        public string Path { get; } = Directory.CreateDirectory(System.IO.Path.Combine(
            System.IO.Path.GetTempPath(), ".agents", "mojian-folder-management-" + Guid.NewGuid().ToString("N"))).FullName;

        public MainViewModel Open() => new(System.IO.Path.Combine(Path, "library"),
            new PreferencesStore(System.IO.Path.Combine(Path, "preferences.json")));

        public void Dispose() => Directory.Delete(Path, true);
    }
}
