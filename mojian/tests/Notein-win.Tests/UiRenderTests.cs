using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Shell;
using Notein_win.Controls;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;
using Xunit;

namespace Notein_win.Tests;

public class UiRenderTests
{
    [Fact]
    public void GenerateUiScreenshots()
    {
        string errorFile = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Temp", ".agents", "ui_compare", "render_error.txt");
        if (File.Exists(errorFile)) File.Delete(errorFile);
        WpfTestExecutor.Run(() =>
        {
            try
            {
                var application = Application.Current ?? new Application();
                application.Resources.MergedDictionaries.Clear();
                application.Resources.MergedDictionaries.Add((ResourceDictionary)Application.LoadComponent(new Uri("/Mojian;component/Themes/DarkColors.xaml", UriKind.Relative)));
                application.Resources.MergedDictionaries.Add((ResourceDictionary)Application.LoadComponent(new Uri("/Mojian;component/Themes/IconResources.xaml", UriKind.Relative)));
                application.Resources.MergedDictionaries.Add((ResourceDictionary)Application.LoadComponent(new Uri("/Mojian;component/Themes/ControlStyles.xaml", UriKind.Relative)));

                var testRoot=Path.Combine(Path.GetTempPath(),".agents","mojian-ui-render",Guid.NewGuid().ToString("N"));
                var testModel=new MainViewModel(testRoot,new PreferencesStore(Path.Combine(testRoot,"preferences.json")));
                var window = new MainWindow(testModel)
                {
                    Width = 1440,
                    Height = 900
                };
                window.Show();

                var vm = (MainViewModel)window.DataContext;

                string outDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Temp", ".agents", "ui_compare");
                Directory.CreateDirectory(outDir);

                void CaptureVisual(FrameworkElement element, int width, int height, string filename)
                {
                    element.Measure(new Size(width, height));
                    element.Arrange(new Rect(0, 0, width, height));
                    element.UpdateLayout();
                    System.Windows.Threading.Dispatcher.CurrentDispatcher.Invoke(() => { }, System.Windows.Threading.DispatcherPriority.Render);

                    var rtb = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
                    if (element is Window win && win.Content is Visual contentVisual)
                    {
                        rtb.Render(contentVisual);
                    }
                    else
                    {
                        rtb.Render(element);
                    }

                    var encoder = new PngBitmapEncoder();
                    encoder.Frames.Add(BitmapFrame.Create(rtb));
                    using var stream = File.Create(Path.Combine(outDir, filename));
                    encoder.Save(stream);
                }

                // 1. Draw tab
                vm.ActiveRibbonTab = RibbonTab.Draw;
                vm.IsBackstageOpen = false;
                CaptureVisual(window, 1440, 900, "win_1_draw.png");

                // 2. Start (Home) tab
                vm.ActiveRibbonTab = RibbonTab.Home;
                CaptureVisual(window, 1440, 900, "win_2_start.png");

                // 3. Insert tab
                vm.ActiveRibbonTab = RibbonTab.Insert;
                CaptureVisual(window, 1440, 900, "win_3_insert.png");

                // 4. View tab
                vm.ActiveRibbonTab = RibbonTab.View;
                CaptureVisual(window, 1440, 900, "win_4_view.png");
                AssertCaptionButtons(window);
                var normalFullPageButton = Assert.IsType<Button>(window.FindName("EnterFullPageButton"));
                AssertRenderedIconIsCentered(normalFullPageButton);
                var leftCanvas = Assert.IsType<NoteCanvas>(window.FindName("LeftCanvas"));
                var zoomLock = Assert.IsType<ToggleButton>(window.FindName("FloatingZoomLockButton"));
                var zoomLockIcon = Assert.IsType<System.Windows.Shapes.Path>(window.FindName("FloatingZoomLockIcon"));
                var initialZoomLock = vm.ZoomLocked;
                foreach (var locked in new[] { false, true })
                {
                    vm.ZoomLocked = locked;
                    window.UpdateLayout();
                    Assert.Equal(locked ? "解锁缩放" : "锁定缩放", zoomLock.ToolTip);
                    Assert.Equal(locked ? "解锁缩放" : "锁定缩放", AutomationProperties.GetName(zoomLock));
                    Assert.Equal(((Geometry)window.FindResource(locked ? "Fluent_lock_closed" : "Fluent_lock_open")).ToString(), zoomLockIcon.Data.ToString());
                    Assert.DoesNotContain(VisualDescendants(zoomLock).OfType<TextBlock>(), label => label.Text is "已锁定" or "未锁定");
                }
                vm.ZoomLocked = initialZoomLock;
                var zoomStatus = Assert.IsType<TextBlock>(window.FindName("ZoomStatus"));
                var zoomButton = Assert.IsType<Button>(((FrameworkElement)zoomStatus.Parent).Parent);
                zoomButton.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                var zoomMenu = Assert.IsType<ContextMenu>(zoomButton.ContextMenu);
                Assert.True(zoomMenu.IsOpen);
                Assert.Equal(new[] { "50%", "75%", "100%", "125%", "150%", "200%", "400%", "800%", "1600%", "3200%", "6400%" }, zoomMenu.Items.OfType<MenuItem>().Select(item => item.Header?.ToString()));
                zoomMenu.Items.OfType<MenuItem>().Last().RaiseEvent(new RoutedEventArgs(MenuItem.ClickEvent));
                zoomMenu.IsOpen = false;
                Assert.Equal(64f, leftCanvas.Viewport.Scale);
                Assert.Equal("6400%", zoomStatus.Text);
                CaptureVisual(window, 1440, 900, "win_4_view_6400.png");
                leftCanvas.SetZoom(1f);
                vm.SingleFingerPanEnabled = true;
                Assert.Same(System.Windows.Input.Cursors.Arrow, leftCanvas.Cursor);
                vm.SingleFingerPanEnabled = false;

                // 5. Add Page dialog
                var addPageDlg = new PageCreationDialog(vm.LastPageAppearance)
                {
                    Width = 540,
                    Height = 420
                };
                addPageDlg.Show();
                Assert.False(addPageDlg.AllowsTransparency);
                Assert.True(addPageDlg.UseLayoutRounding);
                Assert.True(addPageDlg.SnapsToDevicePixels);
                Assert.Equal(TextFormattingMode.Display, TextOptions.GetTextFormattingMode(addPageDlg));
                Assert.Equal(TextRenderingMode.ClearType, TextOptions.GetTextRenderingMode(addPageDlg));
                CaptureVisual(addPageDlg, 540, 420, "win_5_addpage.png");
                addPageDlg.Close();

                // 6. Backstage Info
                vm.IsBackstageOpen = true;
                vm.SelectBackstageTabCommand.Execute("Info");
                CaptureVisual(window, 1440, 900, "win_6_backstage_info.png");
                AssertCaptionButtons(window);

                // 7. Backstage Options
                vm.SelectBackstageTabCommand.Execute("Options");
                CaptureVisual(window, 1440, 900, "win_7_backstage_options.png");
                var backstage = Assert.IsType<BackstageView>(window.FindName("Backstage"));
                var backstageNavigationColumn = Assert.IsType<ColumnDefinition>(backstage.FindName("BackstageNavigationColumn"));
                Assert.Equal(160, backstageNavigationColumn.ActualWidth);

                vm.SetChromeAppearance(new ChromeAppearance("custom", "#307B62", "light"));
                vm.SelectBackstageTabCommand.Execute("Appearance");
                CaptureVisual(window, 1440, 900, "win_material_appearance_light.png");
                var appearancePanel = VisualDescendants(window).OfType<AppearancePanel>().Single();
                Assert.Contains(VisualDescendants(appearancePanel).OfType<TextBox>(), box => box.Text == "#307B62");
                vm.IsBackstageOpen = false;
                CaptureVisual(window, 1440, 900, "win_material_normal_light.png");
                vm.SetChromeAppearance(new ChromeAppearance());

                // 8. Backstage Shortcuts
                vm.SelectBackstageTabCommand.Execute("Shortcuts");
                CaptureVisual(window, 1440, 900, "win_8_backstage_shortcuts.png");

                // The two-button rail starts below the ribbon. The tree overlays the left edge of the canvas.
                vm.IsBackstageOpen = false;
                window.UpdateLayout();
                var normalLayout = Assert.IsType<Grid>(window.FindName("WorkspaceLayout"));
                var ribbon = Assert.IsType<StackPanel>(window.FindName("TopRibbon"));
                var rail = Assert.IsType<Border>(window.FindName("NavigationRail"));
                var sectionPane = Assert.IsAssignableFrom<FrameworkElement>(window.FindName("SectionPane"));
                Assert.Equal(34, rail.ActualWidth);
                Assert.Equal(ribbon.TranslatePoint(new Point(0, ribbon.ActualHeight), window).Y, rail.TranslatePoint(new Point(), window).Y);
                Assert.Equal(ribbon.TranslatePoint(new Point(), window).X, rail.TranslatePoint(new Point(), window).X);
                Assert.Equal(normalLayout.ActualHeight, rail.ActualHeight);
                Assert.Equal(2, VisualDescendants(rail).OfType<RadioButton>().Count());
                Assert.Contains(VisualDescendants(rail).OfType<ToggleButton>(), toggle => AutomationProperties.GetAutomationId(toggle) == "NotesDestination");
                var settingsDestination = Assert.IsType<RadioButton>(window.FindName("SettingsDestinationButton"));
                Assert.Contains(VisualDescendants(rail), element => ReferenceEquals(element, settingsDestination));
                var treeRows = vm.NotebookTreeRows.ToArray();
                var tab = vm.ActiveRibbonTab;
                var viewportWidth = leftCanvas.ActualWidth;
                vm.OpenBackstageCommand.Execute(null);
                window.UpdateLayout();
                Assert.True(rail.IsVisible);
                Assert.True(vm.IsBackstageOpen);
                vm.ShowNotesCommand.Execute(null);
                window.UpdateLayout();
                Assert.False(vm.IsBackstageOpen);
                Assert.Equal(tab, vm.ActiveRibbonTab);
                Assert.Equal(treeRows, vm.NotebookTreeRows.ToArray());
                vm.ShowNotesCommand.Execute(null);
                window.UpdateLayout();
                Assert.False(vm.IsSectionPaneOpen);
                Assert.Equal(viewportWidth, leftCanvas.ActualWidth);
                vm.ShowNotesCommand.Execute(null);
                window.UpdateLayout();
                Assert.True(vm.IsSectionPaneOpen);
                Assert.True(rail.IsVisible);
                Assert.Equal(rail.TranslatePoint(new Point(rail.ActualWidth, 0), window), sectionPane.TranslatePoint(new Point(), window));
                Assert.Equal(viewportWidth, leftCanvas.ActualWidth);
                Assert.DoesNotContain(VisualDescendants(window).OfType<Button>(), button => button.ToolTip?.ToString() == "搜索笔记");
                Assert.Equal(ScrollBarVisibility.Hidden, Assert.IsType<ScrollViewer>(window.FindName("SectionScroll")).VerticalScrollBarVisibility);

                // 9. Full-page chrome: transient panes start closed; the floating Files button restores them.
                vm.IsFullPageMode = true;
                CaptureVisual(window, 1440, 900, "win_9_fullpage.png");
                var workspaceLayout = Assert.IsType<Grid>(window.FindName("WorkspaceLayout"));
                Assert.Null(window.FindName("PagePane"));
                var canvasActions = Assert.IsAssignableFrom<FrameworkElement>(window.FindName("CanvasActions"));
                var enterFullPage = Assert.IsType<Button>(window.FindName("EnterFullPageButton"));
                var exitFullPage = Assert.IsType<Button>(window.FindName("ExitFullPageButton"));
                var addSection = Assert.IsType<Button>(window.FindName("AddSectionButton"));
                var addPage = Assert.IsType<Button>(window.FindName("AddPageButton"));

                var fileButton = Assert.IsType<Button>(window.FindName("FloatingFileButton"));
                Assert.True(fileButton.IsVisible);
                Assert.True(WindowChrome.GetIsHitTestVisibleInChrome(fileButton));
                Assert.False(ribbon.IsVisible);
                Assert.False(rail.IsVisible);
                Assert.Equal(7, fileButton.TranslatePoint(new Point(), workspaceLayout).X, 1);
                Assert.Equal(fileButton.TranslatePoint(new Point(), window).Y, exitFullPage.TranslatePoint(new Point(), window).Y);
                Assert.Equal(workspaceLayout.ActualWidth - 7, exitFullPage.TranslatePoint(new Point(exitFullPage.ActualWidth, 0), workspaceLayout).X, 1);
                Assert.False(sectionPane.IsVisible);
                Assert.True(WindowChrome.GetIsHitTestVisibleInChrome(canvasActions));
                Assert.True(WindowChrome.GetIsHitTestVisibleInChrome(addSection));
                Assert.True(WindowChrome.GetIsHitTestVisibleInChrome(addPage));
                Assert.Equal(new Thickness(6), enterFullPage.Padding);
                Assert.Equal(new Thickness(6), exitFullPage.Padding);
                Assert.Equal(34, exitFullPage.ActualWidth);
                AssertRenderedIconIsCentered(exitFullPage);
                var captionButtons = Assert.IsType<StackPanel>(window.FindName("CaptionButtons"));
                Assert.False(captionButtons.IsVisible);
                Assert.Equal(new Thickness(0, 6, 7, 0), canvasActions.Margin);
                var floatingToolbar = Assert.IsType<Border>(window.FindName("FloatingToolbar"));
                Assert.True(floatingToolbar.IsVisible);
                Assert.True(floatingToolbar.ActualHeight <= 40);
                Assert.True(fileButton.TranslatePoint(new Point(fileButton.ActualWidth, 0), window).X
                    < floatingToolbar.TranslatePoint(new Point(), window).X);
                Assert.True(floatingToolbar.TranslatePoint(new Point(floatingToolbar.ActualWidth, 0), window).X
                    < canvasActions.TranslatePoint(new Point(0, 0), window).X);

                fileButton.Command.Execute(null);
                CaptureVisual(window, 1440, 900, "win_10_fullpage_panes.png");
                Assert.Equal(196, sectionPane.ActualWidth);
                Assert.False(rail.IsVisible);
                Assert.Equal(0, sectionPane.TranslatePoint(new Point(), workspaceLayout).X, 1);
                Assert.True(floatingToolbar.IsVisible);
                Assert.True(sectionPane.TranslatePoint(new Point(), window).Y > exitFullPage.TranslatePoint(new Point(0, exitFullPage.ActualHeight), window).Y);
                fileButton.Command.Execute(null);
                Assert.False(vm.IsSectionPaneOpen);
                var eraserSlider = Assert.IsType<Slider>(window.FindName("EraserSlider"));
                Assert.Equal(ToolPreset.MinimumEraserRadiusMm, eraserSlider.Minimum);
                Assert.Equal(ToolPreset.MaximumEraserRadiusMm, eraserSlider.Maximum);
                var panoramaSlider = Assert.IsType<Slider>(window.FindName("PanoramaSensitivitySlider"));
                Assert.Equal(MainViewModel.MinimumPanoramaSensitivity, panoramaSlider.Minimum);
                Assert.Equal(MainViewModel.MaximumPanoramaSensitivity, panoramaSlider.Maximum);

                // Exercise the real notebook template's routed right-click, including an inactive row.
                vm.IsFullPageMode = false;
                window.UpdateLayout();
                Assert.True(rail.IsVisible && ribbon.IsVisible && sectionPane.IsVisible);
                Assert.False(fileButton.IsVisible || floatingToolbar.IsVisible);
                var inactiveId = vm.ActiveWorkspace.Id;
                vm.AddNotebook("Context menu target");
                var activeId = vm.ActiveWorkspace.Id;
                window.UpdateLayout();
                var notebookBorder = VisualDescendants(window).OfType<Border>().First(element =>
                    element.DataContext is NotebookPaneRow row && row.Id == inactiveId && element.ContextMenu == null && element.Padding == new Thickness(5, 0, 7, 0));
                var title = VisualDescendants(notebookBorder).OfType<TextBlock>().Last();
                var rightClick = new System.Windows.Input.MouseButtonEventArgs(System.Windows.Input.Mouse.PrimaryDevice, Environment.TickCount, System.Windows.Input.MouseButton.Right)
                {
                    RoutedEvent = System.Windows.Input.Mouse.PreviewMouseUpEvent,
                };
                title.RaiseEvent(rightClick);
                Assert.True(rightClick.Handled);
                var notebookMenu = Assert.IsType<ContextMenu>(notebookBorder.ContextMenu);
                Assert.True(notebookMenu.IsOpen);
                Assert.Equal(new[] { "重命名", "导出…", "删除", "剪切", "复制", "粘贴", "复制指向文件夹的链接", "移动或复制…", "与其他文件夹合并…", "新建子文件夹", "新建页面" }, notebookMenu.Items.OfType<MenuItem>().Select(item => item.Header?.ToString()));
                Assert.Equal(activeId, vm.ActiveWorkspace.Id);
                CaptureVisual(notebookMenu, 244, (int)Math.Ceiling(notebookMenu.ActualHeight), "win_11_notebook_menu.png");
                notebookMenu.IsOpen = false;

                // Reuse this WPF window: a second Application/window lifetime can shut down
                // the shared test dispatcher and break later real-window assertions.
                vm.SelectToolFromToolbar("shape-default", false);
                vm.IsToolFlyoutOpen = true;
                var shapePopup = Assert.IsType<System.Windows.Controls.Primitives.Popup>(window.FindName("ToolFlyoutPopup"));
                shapePopup.PlacementTarget = window;
                shapePopup.SetCurrentValue(System.Windows.Controls.Primitives.Popup.IsOpenProperty, true);
                window.UpdateLayout();
                System.Windows.Threading.Dispatcher.CurrentDispatcher.Invoke(() => { }, System.Windows.Threading.DispatcherPriority.Render);
                var shapeChooser = Assert.IsType<ComboBox>(window.FindName("ShapeKindChooser"));
                Assert.True(shapeChooser.IsVisible);
                Assert.Equal(7, shapeChooser.Items.Count);
                shapeChooser.SelectedItem = ShapeKind.Rectangle;
                var shapeDelay = Assert.IsType<Slider>(window.FindName("StraightenDelaySlider"));
                Assert.True(shapeDelay.IsVisible);
                Assert.Equal(1000, shapeDelay.Value);
                shapeDelay.Value = 1250;
                vm.SaveToolSettings();
                var restoredShapes = new MainViewModel(testRoot, new PreferencesStore(Path.Combine(testRoot, "preferences.json")));
                Assert.Equal(ShapeKind.Rectangle, restoredShapes.ShapeSettings.ShapeKind);
                Assert.Equal(1250, restoredShapes.ShapeSettings.StraightenDelayMillis);
                var shapePanel = Assert.IsAssignableFrom<FrameworkElement>(shapePopup.Child);
                shapePanel.Measure(new Size(316, double.PositiveInfinity));
                CaptureVisual(shapePanel, 316, (int)Math.Ceiling(shapePanel.DesiredSize.Height), "win_12_shapes.png");
                shapePopup.IsOpen = false;
                vm.SelectToolFromToolbar("eraser-stroke", false);
                vm.IsToolFlyoutOpen = true;
                shapePopup.SetCurrentValue(System.Windows.Controls.Primitives.Popup.IsOpenProperty, true);
                window.UpdateLayout();
                var travelSlider = Assert.IsType<Slider>(window.FindName("EraserTravelLimitSlider"));
                Assert.True(travelSlider.IsVisible);
                Assert.Equal(.1, travelSlider.Minimum); Assert.Equal(10, travelSlider.Maximum);
                Assert.Equal(1, travelSlider.Value); travelSlider.Value = 2.3;
                vm.SaveToolSettings();
                var restoredEraser = new MainViewModel(testRoot, new PreferencesStore(Path.Combine(testRoot, "preferences.json")));
                Assert.Equal(2.3f, restoredEraser.PressureEraserTool.PressureEraseTravelLimitMm);
                shapePanel.Measure(new Size(316, double.PositiveInfinity));
                CaptureVisual(shapePanel, 316, (int)Math.Ceiling(shapePanel.DesiredSize.Height), "win_13_eraser_travel.png");
                shapePopup.IsOpen = false;
                window.Close();
            }
            catch (Exception ex)
            {
                string outDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Temp", ".agents", "ui_compare");
                Directory.CreateDirectory(outDir);
                File.WriteAllText(Path.Combine(outDir, "render_error.txt"), ex.ToString());
            }
        });


        if (File.Exists(errorFile))
        {
            string err = File.ReadAllText(errorFile);
            File.Delete(errorFile);
            Assert.Fail("Render error: " + err);
        }
    }

    private static IEnumerable<DependencyObject> VisualDescendants(DependencyObject root)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(root); i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            yield return child;
            foreach (var descendant in VisualDescendants(child)) yield return descendant;
        }
    }

    [DllImport("user32.dll")]
    private static extern IntPtr SendMessage(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam);

    // App-drawn caption buttons: visible in the top-right 34 px row in every mode, glyphs actually
    // rasterize, and the maximize button reports HTMAXBUTTON so Windows 11 Snap Layouts appear.
    private static void AssertCaptionButtons(Window window)
    {
        window.UpdateLayout();
        var root = (FrameworkElement)window.Content;
        var buttons = new[] { "MinimizeCaptionButton", "MaximizeCaptionButton", "CloseCaptionButton" }
            .Select(name => Assert.IsType<Button>(window.FindName(name))).ToArray();
        for (var i = 0; i < buttons.Length; i++)
        {
            var button = buttons[i];
            Assert.True(button.IsVisible);
            Assert.True(WindowChrome.GetIsHitTestVisibleInChrome(button));
            Assert.Equal(46, button.ActualWidth);
            Assert.Equal(34, button.ActualHeight);
            var origin = button.TranslatePoint(new Point(0, 0), root);
            Assert.Equal(root.ActualWidth - 46 * (buttons.Length - i), origin.X, 1);
            Assert.Equal(0, origin.Y, 1);
            Assert.True(CountLightPixels(button) > 4, $"{button.Name} glyph did not rasterize");
        }

        var handle = new WindowInteropHelper(window).Handle;
        Assert.Equal(1, NonClientHitTest(handle, buttons[0]));
        Assert.Equal(9, NonClientHitTest(handle, buttons[1]));
        Assert.Equal(1, NonClientHitTest(handle, buttons[2]));
    }

    private static int NonClientHitTest(IntPtr handle, FrameworkElement element)
    {
        var point = element.PointToScreen(new Point(element.ActualWidth / 2, element.ActualHeight / 2));
        var lParam = ((int)Math.Round(point.Y) << 16) | ((int)Math.Round(point.X) & 0xFFFF);
        return SendMessage(handle, 0x0084, IntPtr.Zero, new IntPtr(lParam)).ToInt32();
    }

    private static int CountLightPixels(FrameworkElement element)
    {
        var width = (int)Math.Round(element.ActualWidth);
        var height = (int)Math.Round(element.ActualHeight);
        var visual = new DrawingVisual();
        using (var drawing = visual.RenderOpen())
            drawing.DrawRectangle(new VisualBrush(element), null, new Rect(0, 0, width, height));
        var bitmap = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
        bitmap.Render(visual);
        var pixels = new byte[width * height * 4];
        bitmap.CopyPixels(pixels, width * 4, 0);
        var count = 0;
        for (var i = 0; i < pixels.Length; i += 4)
            if (pixels[i + 3] > 128 && pixels[i] > 160 && pixels[i + 1] > 160 && pixels[i + 2] > 160) count++;
        return count;
    }

    private static void AssertRenderedIconIsCentered(Button button)
    {
        var width = (int)Math.Round(button.ActualWidth);
        var height = (int)Math.Round(button.ActualHeight);
        var visual = new DrawingVisual();
        using (var drawing = visual.RenderOpen())
            drawing.DrawRectangle(new VisualBrush(button), null, new Rect(0, 0, width, height));
        var bitmap = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
        bitmap.Render(visual);
        var pixels = new byte[width * height * 4];
        bitmap.CopyPixels(pixels, width * 4, 0);
        var lit = new List<Point>();
        for (var y = 2; y < height - 2; y++)
        for (var x = 2; x < width - 2; x++)
        {
            var offset = (y * width + x) * 4;
            if (pixels[offset] > 100 && pixels[offset + 1] > 100 && pixels[offset + 2] > 100)
                lit.Add(new Point(x, y));
        }

        Assert.NotEmpty(lit);
        var iconCenter = new Point((lit.Min(p => p.X) + lit.Max(p => p.X)) / 2, (lit.Min(p => p.Y) + lit.Max(p => p.Y)) / 2);
        Assert.InRange(Math.Abs(iconCenter.X - (width - 1) / 2d), 0, 0.5);
        Assert.InRange(Math.Abs(iconCenter.Y - (height - 1) / 2d), 0, 0.5);
    }

}
