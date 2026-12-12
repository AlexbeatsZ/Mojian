using System.IO;
using System.Windows;
using System.Windows.Media;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;
using Xunit;

namespace Notein_win.Tests;

public class MaterialDesignTests
{
    private sealed class TemporaryDirectory : IDisposable
    {
        public string Path { get; } = System.IO.Path.Combine(System.IO.Path.GetTempPath(), ".agents", "mojian-material-tests", Guid.NewGuid().ToString("N"));
        public TemporaryDirectory() => Directory.CreateDirectory(Path);
        public void Dispose() { if (Directory.Exists(Path)) Directory.Delete(Path, true); }
    }

    [Fact]
    public void GoogleLoadingReferenceKeepsTimingAndTransparentCorners()
    {
        var decode = typeof(Notein_win.Controls.MaterialLoadingIndicator).GetMethod("DecodeReference", System.Reflection.BindingFlags.Static | System.Reflection.BindingFlags.NonPublic)!;
        var reference = decode.Invoke(null, null)!;
        var type = reference.GetType();
        Assert.Equal(135, type.GetProperty("Width")!.GetValue(reference));
        Assert.Equal(135, type.GetProperty("Height")!.GetValue(reference));
        Assert.Equal(4670, type.GetProperty("Duration")!.GetValue(reference));
        var frames = (Array)type.GetProperty("Frames")!.GetValue(reference)!;
        Assert.Equal(140, frames.Length);
        var areas = new HashSet<int>();
        foreach (var frame in frames)
        {
            var alpha = (byte[])frame!.GetType().GetProperty("Alpha")!.GetValue(frame)!;
            Assert.Equal(0, alpha[0]); Assert.Equal(0, alpha[134]);
            Assert.Equal(0, alpha[18090]); Assert.Equal(0, alpha[18224]);
            Assert.True(alpha[9112] > 240);
            areas.Add(alpha.Count(value => value > 240));
        }
        Assert.True(areas.Count > 100);
    }
    [Theory]
    [InlineData(0xFF6750A4u)]
    [InlineData(0xFF307B62u)]
    [InlineData(0xFF2872B5u)]
    public void TonalPaletteMatchesGoogleReferenceAndKeepsContrast(uint seed)
    {
        foreach (var dark in new[] { true, false })
        {
            var palette = MaterialTheme.Colors(seed, dark);
            static double Luminance(Color c)
            {
                static double Linear(byte v) { var s = v / 255d; return s <= .04045 ? s / 12.92 : Math.Pow((s + .055) / 1.055, 2.4); }
                return Linear(c.R) * .2126 + Linear(c.G) * .7152 + Linear(c.B) * .0722;
            }
            var text = Luminance(palette["TextPrimary"]); var surface = Luminance(palette["WindowBackground"]);
            Assert.True((Math.Max(text, surface) + .05) / (Math.Min(text, surface) + .05) >= 7);
            void AssertContrast(string label, string fill)
            {
                var a = Luminance(palette[label]); var b = Luminance(palette[fill]);
                Assert.True((Math.Max(a, b) + .05) / (Math.Min(a, b) + .05) >= 4.5, $"{label} on {fill}");
            }

            AssertContrast("Md_on_primary", "AccentPurple");
            AssertContrast("Md_on_secondary_container", "SelectedOverlay");
            AssertContrast("AccentPurple", "ToolbarBackground");
            AssertContrast("Md_on_error", "Md_error");
            foreach (var mark in new[] { "ConflictAddText", "ConflictModifyText", "ConflictDeleteText" })
                foreach (var fill in new[] { "SectionPaneBackground", "ToolbarBackground", "SelectedOverlay" })
                    AssertContrast(mark, fill);
            Assert.DoesNotContain("PaperBackground", palette.Keys);
        }
        if (seed == 0xFF307B62)
            Assert.Equal(Color.FromRgb(0x19, 0x6B, 0x52), MaterialTheme.Colors(seed, false)["AccentPurple"]);
    }

    [Fact]
    public void ThemePersistsPerDeviceWithoutChangingDocumentAppearance()
    {
        using var temp = new TemporaryDirectory();
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var model = new MainViewModel(Path.Combine(temp.Path, "workspace"), preferences);
        var before = model.ActivePageAppearance.Clone();
        model.SetChromeAppearance(new ChromeAppearance("custom", "#307b62", "light"));
        Assert.Equal("#307B62", preferences.Load().ChromeAppearance.Seed);
        Assert.Equal(before.PageColor, model.ActivePageAppearance.PageColor);
        Assert.Equal(before.Theme, model.ActivePageAppearance.Theme);
        Assert.Equal(before.Background, model.ActivePageAppearance.Background);
    }

    [Fact]
    public void UnifiedTreeManagesInactivePagesWithoutSwitchingTheEditor()
    {
        using var temp = new TemporaryDirectory();
        var model = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var first = model.NotebookTreeRows.OfType<PageTreeRow>().First();
        model.AddNotebook("Other");
        model.AddPage("Other page", model.LastPageAppearance);
        Assert.NotEqual(first.NotebookId, model.ActiveWorkspace.Id);
        var active = model.ActiveWorkspace.Id;
        var document = model.FocusedDocument;
        Assert.True(model.RenamePage(first.SectionId, first.Page!.Id, "Renamed"));
        var copy = model.CopyPage(first.SectionId, first.Page.Id, first.SectionId);
        Assert.NotNull(copy);
        Assert.True(model.MovePageAdjacent(first.SectionId, copy.Id, first.SectionId, first.Page.Id, true));
        Assert.True(model.DeletePage(first.SectionId, copy.Id));
        Assert.Equal(active, model.ActiveWorkspace.Id);
        Assert.Same(document, model.FocusedDocument);
        Assert.Equal("Renamed", model.NotebookForSection(first.SectionId)!.FindPage(first.Page.Id, out _)!.Title);
    }

    [Fact]
    public void UnifiedTreeSelectsPageFromInactiveFolderAndRestoresExpansion()
    {
        using var temp = new TemporaryDirectory();
        var model = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var first = model.NotebookTreeRows.OfType<PageTreeRow>().First();
        var firstBook = first.NotebookId;
        model.AddNotebook("Other");
        model.AddPage("Other page", model.LastPageAppearance);
        Assert.NotEqual(firstBook, model.ActiveWorkspace.Id);
        model.SelectPageCommand.Execute(first);
        Assert.Equal(firstBook, model.ActiveWorkspace.Id);
        Assert.Equal(first.Page!.Id, model.FocusedDocument!.PageId);
        var selected = Assert.Single(model.NotebookTreeRows.OfType<PageTreeRow>(), row => row.IsSelected);
        Assert.Equal(first.Page.Id, selected.Page!.Id);
        model.ToggleFolderExpandCommand.Execute(first.SectionId);
        Assert.DoesNotContain(model.NotebookTreeRows.OfType<PageTreeRow>(), row => row.SectionId == first.SectionId);
        Assert.Equal(first.Page.Id, model.FocusedDocument.PageId);
    }
}
