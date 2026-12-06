using System.IO;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using Notein_win.Controls;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win.Tests;

public class EditorExperienceTests
{
    [Fact]
    public void InlineTitleSavesThroughTheFolderStoreAndTemplateSurvivesRestart() => WpfTestExecutor.Run(() =>
    {
        foreach (var name in new[] { "DarkColors", "IconResources", "ControlStyles" })
            Application.Current.Resources.MergedDictionaries.Add((ResourceDictionary)Application.LoadComponent(new Uri($"/Mojian;component/Themes/{name}.xaml", UriKind.Relative)));
        var root = Path.Combine(Path.GetTempPath(), ".agents", "mojian-editor-" + Guid.NewGuid().ToString("N"));
        MainWindow? window = null;
        try
        {
            var preferences = new PreferencesStore(Path.Combine(root, "preferences.json"));
            var model = new MainViewModel(Path.Combine(root, "library"), preferences);
            model.AddPage("新页面", new PageAppearance { Background = CanvasBackgroundFormat.DotsWide, PaperKind = PaperKind.A4 });
            window = new MainWindow(model);
            window.Show();
            window.Dispatcher.Invoke(() => { }, DispatcherPriority.ApplicationIdle);
            var canvas = (NoteCanvas)window.FindName("LeftCanvas");
            typeof(NoteCanvas).GetMethod("OnTitleHit", BindingFlags.NonPublic | BindingFlags.Instance)!.Invoke(canvas,
                [canvas, new MouseButtonEventArgs(Mouse.PrimaryDevice, Environment.TickCount, MouseButton.Left) { RoutedEvent = UIElement.MouseLeftButtonDownEvent }]);
            var editor = (TextBox)canvas.FindName("TitleEditor");
            Assert.Equal(Visibility.Visible, editor.Visibility);
            editor.Text = "直接改名";
            typeof(NoteCanvas).GetMethod("CommitTitle", BindingFlags.NonPublic | BindingFlags.Instance)!.Invoke(canvas, null);
            Assert.Equal("直接改名", model.PrimaryPageTitle);
            Assert.EndsWith("直接改名.mojian", model.Store.GetPageDocumentPath(model.PrimaryDocument!.NotebookId, model.PrimaryDocument.PageId));
            Assert.NotNull(window.FindName("FloatingZoomStatus"));
            model.SaveAll();
            window.Close();
            var restored = new MainViewModel(Path.Combine(root, "library"), preferences);
            Assert.Equal(CanvasBackgroundFormat.DotsWide, restored.LastPageAppearance.Background);
            Assert.Equal(PaperKind.A4, restored.LastPageAppearance.PaperKind);
            Assert.Equal(0, restored.LastPrintOptions.MarginMm);
        }
        finally { window?.Close(); if (Directory.Exists(root)) Directory.Delete(root, true); }
    });

    [Fact]
    public void OfflineNativeRendererKeepsMathChemistryAndDiagramSource() => WpfTestExecutor.Run(() =>
    {
        const string source = "# 标题\n\n**加粗** $E=mc^2$\n\n$$\\ce{H2O <=> H+ + OH-}$$\n\n```mermaid\nflowchart TD\n A[原料] --> B[产物]\n```";
        Assert.False(MarkdownTextRenderer.Supports("普通文本"));
        Assert.True(MarkdownTextRenderer.Supports(source));
        try
        {
            var task = MarkdownTextRenderer.Render(source, 440, 16, false);
            var frame = new DispatcherFrame();
            var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(50) };
            var until = DateTime.UtcNow.AddSeconds(40);
            timer.Tick += (_, _) => { if (task.IsCompleted || DateTime.UtcNow > until) frame.Continue = false; };
            timer.Start(); Dispatcher.PushFrame(frame); timer.Stop();
            Assert.True(task.IsCompleted, "Native WebView2 render timed out");
            var preview = task.GetAwaiter().GetResult();
            Assert.NotNull(preview);
            Assert.True(preview.Height > 200);
            Assert.True(preview.Bitmap.PixelWidth >= 440);
        }
        finally { MarkdownTextRenderer.Close(); }
    });
}
