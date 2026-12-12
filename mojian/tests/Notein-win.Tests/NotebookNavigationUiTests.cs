using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Notein_win.Controls;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win.Tests;

public class NotebookNavigationUiTests
{
    [Fact]
    public void FolderTitlesAndChevronsRouteSeparatelyAndUseOneMenu() => WpfTestExecutor.Run(() =>
    {
        foreach (var name in new[] { "DarkColors", "IconResources", "ControlStyles" })
            Application.Current.Resources.MergedDictionaries.Add((ResourceDictionary)Application.LoadComponent(
                new Uri($"/Mojian;component/Themes/{name}.xaml", UriKind.Relative)));
        var root = Path.Combine(Path.GetTempPath(), ".agents", "mojian-folder-navigation-ui", Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(root);
        MainWindow? window = null;
        try
        {
            var model = new MainViewModel(Path.Combine(root, "workspace"), new PreferencesStore(Path.Combine(root, "preferences.json")));
            var welcome = model.ActiveWorkspace.Id;
            model.AddNotebook("正在编辑");
            var editorRoot = model.SelectedFolderId!;
            model.AddPage("实验记录", model.LastPageAppearance);
            var document = model.FocusedDocument!;
            document.TextItems.Add(new TextItem
            {
                Id = "fixture-text", Text = "实验记录\n\n画布保持在这里，\n左侧可独立管理其他文件夹。", FontSize = 22,
                X = 315, Y = 153, Width = 600, Height = 200,
            });
            model.SaveDocument(document);
            Assert.True(model.DeleteFolder(welcome));
            model.AddNotebook("资料");
            var folder = model.SelectedFolderId!;
            model.AddChildSection(folder, "测量数据");
            var child = model.SelectedFolderId!;
            model.AddChildSection(child, "原始数据");
            Assert.True(model.SelectFolder(editorRoot));

            window = new MainWindow(model)
            {
                Width = 1280, Height = 820,
                ShowActivated = false, ShowInTaskbar = false,
                WindowStartupLocation = WindowStartupLocation.Manual, Left = -20000, Top = -20000,
            };
            window.Show();
            window.Dispatcher.Invoke(() => { }, DispatcherPriority.ApplicationIdle);
            var pane = (FrameworkElement)window.FindName("SectionPane");
            var folderRow = FolderBorder(pane, folder);
            var chevron = Assert.Single(Descendants(folderRow).OfType<Button>(), button => button.Command == model.ToggleNotebookExpandCommand);
            chevron.Command.Execute(chevron.CommandParameter);
            window.UpdateLayout();
            Assert.DoesNotContain(model.NotebookTreeRows.OfType<SectionRow>(), row => row.Section.Id == child);
            Assert.Equal(editorRoot, model.SelectedFolderId);
            folderRow = FolderBorder(pane, folder);
            chevron = Assert.Single(Descendants(folderRow).OfType<Button>(), button => button.Command == model.ToggleNotebookExpandCommand);
            chevron.Command.Execute(chevron.CommandParameter);
            window.UpdateLayout();

            var childRow = FolderBorder(pane, child);
            var binding = Assert.Single(Descendants(childRow).OfType<DockPanel>().SelectMany(panel => panel.InputBindings.OfType<MouseBinding>()));
            Assert.Equal(model.SelectSectionCommand, binding.Command);
            binding.Command.Execute(binding.CommandParameter);
            window.UpdateLayout();
            Assert.Equal(child, model.SelectedFolderId);
            Assert.Same(document, model.FocusedDocument);
            Assert.Same(document, ((NoteCanvas)window.FindName("LeftCanvas")).Document);
            Capture((FrameworkElement)window.Content, "windows-md3-folder-selection.png");

            var childMenu = OpenMenu(FolderBorder(pane, child));
            try
            {
                var moveCopy = Assert.Single(childMenu.Items.OfType<MenuItem>(), item => Equals(item.Header, "移动或复制…"));
                var move = Assert.Single(moveCopy.Items.OfType<MenuItem>(), item => Equals(item.Header, "移动到"));
                Assert.Equal(new[] { "工作区根目录", "正在编辑", "资料" }, move.Items.OfType<MenuItem>().Select(item => item.Header));
                Capture(childMenu, "windows-md3-folder-menu.png");
            }
            finally { childMenu.IsOpen = false; }
            var rootMenu = OpenMenu(FolderBorder(pane, folder));
            try
            {
                Assert.Equal(childMenu.Items.OfType<MenuItem>().Select(item => item.Header),
                    rootMenu.Items.OfType<MenuItem>().Select(item => item.Header));
            }
            finally { rootMenu.IsOpen = false; }
            Assert.Same(document, model.FocusedDocument);
            Assert.Equal(child, model.SelectedFolderId);

            var dialog = new PageCreationDialog(model.LastPageAppearance)
            {
                ShowActivated = false, ShowInTaskbar = false, Left = -20000, Top = -20000,
                WindowStartupLocation = WindowStartupLocation.Manual,
            };
            dialog.Show();
            try { Capture((FrameworkElement)dialog.Content, "windows-md3-page-dialog.png"); }
            finally { dialog.Close(); }

            for (var index = 0; index < 22; index++) model.AddNotebook($"目录 {index:00}");
            window.UpdateLayout();
            var manyTargets = OpenMenu(FolderBorder(pane, child));
            try
            {
                var moveCopy = Assert.Single(manyTargets.Items.OfType<MenuItem>(), item => Equals(item.Header, "移动或复制…"));
                moveCopy.IsSubmenuOpen = true;
                var move = Assert.Single(moveCopy.Items.OfType<MenuItem>(), item => Equals(item.Header, "移动到"));
                move.IsSubmenuOpen = true;
                move.Dispatcher.Invoke(() => { }, DispatcherPriority.ApplicationIdle);
                var scroll = Assert.IsType<ScrollViewer>(move.Template.FindName("SubmenuScrollViewer", move));
                Assert.True(scroll.ScrollableHeight > 0);
                Assert.InRange(scroll.ActualHeight, 1, 360);
                scroll.ScrollToEnd();
                var last = Assert.IsType<MenuItem>(move.Items[move.Items.Count - 1]);
                Assert.Equal("目录 21", last.Header);
                scroll.UpdateLayout();
                last.UpdateLayout();
                var lastBounds = last.TransformToAncestor(scroll).TransformBounds(new Rect(new Size(last.ActualWidth, last.ActualHeight)));
                Assert.InRange(lastBounds.Bottom, 1, scroll.ActualHeight);
                last.RaiseEvent(new RoutedEventArgs(MenuItem.ClickEvent));
                Assert.Equal("目录 21", model.Library.FindFolder(child)!.Root.Title);
                Assert.Same(document, model.FocusedDocument);
            }
            finally { manyTargets.IsOpen = false; }
        }
        finally
        {
            window?.Close();
            Directory.Delete(root, true);
        }
    });

    private static ContextMenu OpenMenu(Border row)
    {
        var title = Assert.Single(Descendants(row).OfType<TextBlock>());
        var rightClick = new MouseButtonEventArgs(Mouse.PrimaryDevice, Environment.TickCount, MouseButton.Right)
        {
            RoutedEvent = Mouse.PreviewMouseUpEvent,
        };
        title.RaiseEvent(rightClick);
        Assert.True(rightClick.Handled);
        var menu = Assert.IsType<ContextMenu>(row.ContextMenu);
        Assert.True(menu.IsOpen);
        menu.Dispatcher.Invoke(() => { }, DispatcherPriority.Background);
        return menu;
    }

    private static void Capture(FrameworkElement element, string file)
    {
        var directory = Environment.GetEnvironmentVariable("MOJIAN_FOLDER_SCREENSHOT_DIR");
        if (string.IsNullOrWhiteSpace(directory)) return;
        element.UpdateLayout();
        var bitmap = new RenderTargetBitmap((int)Math.Ceiling(element.ActualWidth), (int)Math.Ceiling(element.ActualHeight), 96, 96, PixelFormats.Pbgra32);
        bitmap.Render(element);
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(bitmap));
        using var stream = File.Create(Path.Combine(directory, file));
        encoder.Save(stream);
    }

    private static Border FolderBorder(DependencyObject pane, string id) =>
        Descendants(pane).OfType<Border>().First(border => border.Child is Grid &&
            (border.DataContext is SectionRow section && section.Section.Id == id ||
             border.DataContext is NotebookPaneRow folder && folder.Id == id));

    private static IEnumerable<DependencyObject> Descendants(DependencyObject root)
    {
        yield return root;
        for (var index = 0; index < VisualTreeHelper.GetChildrenCount(root); index++)
            foreach (var child in Descendants(VisualTreeHelper.GetChild(root, index))) yield return child;
    }
}
