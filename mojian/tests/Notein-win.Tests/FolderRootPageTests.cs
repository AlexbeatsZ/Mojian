using System.IO;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;
using Xunit;

namespace Notein_win.Tests;

public sealed class FolderRootPageTests
{
    private sealed class Scratch : IDisposable
    {
        public string Path { get; } = System.IO.Path.Combine(System.IO.Path.GetTempPath(), ".agents", "mojian-root-pages", Guid.NewGuid().ToString("N"));
        public Scratch() => Directory.CreateDirectory(Path);
        public void Dispose() => Directory.Delete(Path, true);
    }

    [Fact]
    public void TopFolderPageRetainsContentAcrossRenameMoveAndReload()
    {
        using var temp = new Scratch();
        var store = new WorkspaceStore(temp.Path);
        var library = store.LoadLibrary();
        var book = library.ActiveNotebook;
        var child = book.Sections[0];
        book.FocusedSectionId = null;
        Assert.Empty(library.FindFolder(book.Id)!.Pages);
        var page = book.AddPage("直接页面");
        store.SaveLibrary(library);
        var document = store.LoadPage(book.Id, page.Id);
        document.TextItems.Add(new TextItem { Id = "root-text", Text = "direct content" });
        store.SavePage(document);
        Assert.Equal(System.IO.Path.Combine(temp.Path, book.Title, "直接页面.mojian"), store.GetPageDocumentPath(book.Id, page.Id));

        Assert.True(book.MovePage(book.Id, page.Id, child.Id));
        store.SaveLibrary(library);
        Assert.True(book.MovePage(child.Id, page.Id, book.Id));
        book.Title = "改名文件夹";
        Assert.True(book.RenamePage(book.Id, page.Id, "改名页面"));
        store.SaveLibrary(library);
        var reloadedStore = new WorkspaceStore(temp.Path);
        var reloaded = reloadedStore.LoadLibrary().ActiveNotebook;
        Assert.Equal(page.Id, Assert.Single(reloaded.RootPagesSection()!.Pages).Id);
        Assert.Equal(System.IO.Path.Combine(temp.Path, "改名文件夹", "改名页面.mojian"), reloadedStore.GetPageDocumentPath(book.Id, page.Id));
        Assert.Contains(reloadedStore.LoadPage(book.Id, page.Id).TextItems, item => item.Text == "direct content");
        Assert.False(Directory.Exists(System.IO.Path.Combine(temp.Path, "改名文件夹", "改名文件夹")));
        Assert.Empty(reloaded.Breadcrumb(book.Id));
    }

    [Fact]
    public void TopFolderCreationCopyAndDeleteUseTheSingleTree()
    {
        using var temp = new Scratch();
        var model = new MainViewModel(System.IO.Path.Combine(temp.Path, "library"), new PreferencesStore(System.IO.Path.Combine(temp.Path, "prefs.json")));
        model.AddNotebook("最外层");
        var root = model.SelectedFolder!;
        Assert.Empty(root.Pages);
        var page = model.AddPage("无标题页", model.LastPageAppearance)!;
        var book = model.ActiveWorkspace;
        Assert.True(File.Exists(System.IO.Path.Combine(model.Store.RootDirectory, "最外层", page.Title + ".mojian")));
        Assert.DoesNotContain(model.NotebookTreeRows.OfType<SectionRow>(), row => row.Section.Id == book.Id);
        Assert.Contains(model.NotebookTreeRows.OfType<PageTreeRow>(), row => row.Page?.Id == page.Id && row.SectionId == book.Id);
        var copy = model.CopyPage(book.Id, page.Id, book.Id);
        Assert.NotNull(copy);
        Assert.True(model.DeletePage(book.Id, copy.Id));
        Assert.Single(new WorkspaceStore(model.Store.RootDirectory).LoadLibrary().ActiveNotebook.RootPagesSection()!.Pages);
    }
}
