using System.IO;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Data;
using Notein_win.Controls;
using Notein_win.Models;
using Notein_win.ViewModels;
using Notein_win.Services;

namespace Notein_win.Tests;

public class NavigationRenameTests
{
    [Theory]
    [InlineData("page")]
    [InlineData("section")]
    [InlineData("notebook")]
    public void RenameSavesDebouncedTextAndPreservesBothCanvasSessions(string target) => WpfTestExecutor.Run(() =>
    {
        using var temp = new TemporaryDirectory();
        var model = new MainViewModel(Path.Combine(temp.Path, "library"),
            new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var first = model.AddPage("First page", model.ActivePageAppearance.Clone())!;
        model.AddPage("Second page", model.ActivePageAppearance.Clone());
        model.SelectPageCommand.Execute(model.NotebookTreeRows.OfType<PageTreeRow>().Single(row => row.Page.Id == first.Id));
        model.ToggleSplitViewCommand.Execute(null);
        var left = BindCanvas(model, nameof(MainViewModel.PrimaryDocument));
        var right = BindCanvas(model, nameof(MainViewModel.SecondaryDocument));
        var primary = left.Document!;
        var secondary = right.Document!;
        Assert.NotSame(primary, secondary);
        var section = model.ActiveWorkspace.SelectedPageSectionId;
        var path = model.Store.GetPageDocumentPath(primary.NotebookId, primary.PageId);
        var saveNotifications = 0;
        left.DocumentChanged += (_, _) => saveNotifications++;
        right.DocumentChanged += (_, _) => saveNotifications++;

        AddText(left, "Left editor before debounce");
        AddText(right, "Right editor before debounce");
        left.SetZoom(2f);
        var viewport = left.Viewport.DocumentToViewMatrix();
        Assert.True(primary.HasPendingContentChanges);
        Assert.True(secondary.HasPendingContentChanges);
        Assert.Equal(0, saveNotifications);
        Assert.Empty(model.Store.LoadPage(primary.NotebookId, primary.PageId).TextItems);

        var renamed = target switch
        {
            "page" => model.RenamePage(section, primary.PageId, "Renamed"),
            "section" => model.RenameSection(section, "Renamed"),
            "notebook" => model.RenameNotebook(primary.NotebookId, "Renamed"),
            _ => false,
        };

        Assert.True(renamed);
        Assert.False(File.Exists(path));
        Assert.Same(primary, left.Document);
        Assert.Same(secondary, right.Document);
        Assert.Equal("Left editor before debounce", Assert.Single(model.Store.LoadPage(primary.NotebookId, primary.PageId).TextItems).Text);
        Assert.Equal("Right editor before debounce", Assert.Single(model.Store.LoadPage(secondary.NotebookId, secondary.PageId).TextItems).Text);
        Assert.False(primary.HasPendingContentChanges);
        Assert.False(secondary.HasPendingContentChanges);
        left.Undo();
        right.Undo();
        Assert.Empty(primary.TextItems);
        Assert.Empty(secondary.TextItems);
        left.Redo();
        right.Redo();
        Assert.Single(primary.TextItems);
        Assert.Single(secondary.TextItems);
        Assert.Equal(viewport, left.Viewport.DocumentToViewMatrix());
    });

    [Fact]
    public void RejectedRenameKeepsThePublishedTitleAndCurrentCanvasSession() => WpfTestExecutor.Run(() =>
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "library");
        var model = new MainViewModel(root, new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        model.AddPage("Initial title", model.ActivePageAppearance.Clone());
        var canvas = BindCanvas(model, nameof(MainViewModel.PrimaryDocument));
        var document = canvas.Document!;
        var page = model.ActiveWorkspace.SelectedPage()!;
        var originalTitle = page.Title;
        AddText(canvas, "Text remains editable");
        var external = new WorkspaceStore(root);
        var externalLibrary = external.LoadLibrary();
        externalLibrary.ActiveNotebook.AddSection("Externally created");
        external.SaveLibrary(externalLibrary);

        Assert.False(model.RenamePage(model.ActiveWorkspace.SelectedPageSectionId, page.Id, "Rejected"));
        Assert.Equal(originalTitle, page.Title);
        Assert.Equal(originalTitle, model.PrimaryPageTitle);
        Assert.Equal(originalTitle, external.LoadLibrary().ActiveNotebook.FindPage(page.Id, out _)!.Title);
        Assert.Same(document, canvas.Document);
        Assert.Equal("Text remains editable", Assert.Single(document.TextItems).Text);
        canvas.Undo();
        Assert.Empty(document.TextItems);
    });

    private static NoteCanvas BindCanvas(MainViewModel model, string property)
    {
        var canvas = new NoteCanvas();
        canvas.SetBinding(NoteCanvas.DocumentProperty, new Binding(property) { Source = model });
        return canvas;
    }

    private static void AddText(NoteCanvas canvas, string text)
    {
        typeof(NoteCanvas).GetMethod("AddTemporaryTextItem", BindingFlags.Instance | BindingFlags.NonPublic)!
            .Invoke(canvas, [new Point(120, 150)]);
        var editorLayer = (Canvas)canvas.FindName("EditorLayer");
        Assert.Single(editorLayer.Children.OfType<TextBox>()).Text = text;
    }

    private sealed class TemporaryDirectory : IDisposable
    {
        public string Path { get; } = Directory.CreateDirectory(
            System.IO.Path.Combine(System.IO.Path.GetTempPath(), ".agents", "mojian-rename-" + Guid.NewGuid().ToString("N"))).FullName;

        public void Dispose() => Directory.Delete(Path, recursive: true);
    }
}
