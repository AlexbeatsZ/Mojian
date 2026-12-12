using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win.Controls;

public sealed class AppearancePanel : ContentControl
{
    private MainViewModel? _observedModel;

    public AppearancePanel()
    {
        Loaded += (_, _) => { ObserveModel(); Render(); };
        Unloaded += (_, _) => StopObserving();
        DataContextChanged += (_, _) => { if (IsLoaded) ObserveModel(); Render(); };
    }

    private void StopObserving()
    {
        if (_observedModel != null)
            PropertyChangedEventManager.RemoveHandler(_observedModel, OnAppearanceChanged, nameof(MainViewModel.ChromeAppearance));
        _observedModel = null;
    }

    private void ObserveModel()
    {
        StopObserving();
        _observedModel = DataContext as MainViewModel;
        if (_observedModel != null)
            PropertyChangedEventManager.AddHandler(_observedModel, OnAppearanceChanged, nameof(MainViewModel.ChromeAppearance));
    }

    private void OnAppearanceChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e) => Render();

    private void Render()
    {
        if (DataContext is not MainViewModel model) return;
        var appearance = model.ChromeAppearance;
        var stack = new StackPanel { MaxWidth = 640, HorizontalAlignment = HorizontalAlignment.Left };
        void Heading(string text, double size = UiTypography.Section)
        {
            var block = new TextBlock { Text = text, FontSize = size, Margin = new Thickness(0, 20, 0, 12) };
            block.SetResourceReference(TextBlock.ForegroundProperty, "TextPrimary");
            stack.Children.Add(block);
        }
        void Choice(string label, bool selected, Action action)
        {
            var button = new Button { Content = label, HorizontalContentAlignment = HorizontalAlignment.Left, Padding = new Thickness(20, 14, 20, 14), Margin = new Thickness(0, 3, 0, 3), MinWidth = 360 };
            button.SetResourceReference(StyleProperty, "MaterialSurfaceButtonStyle");
            button.SetResourceReference(ForegroundProperty, selected ? "MaterialOnSelected" : "TextPrimary");
            button.SetResourceReference(BackgroundProperty, selected ? "SelectedOverlay" : "ToolbarBackground");
            button.SetResourceReference(BorderBrushProperty, "BorderHairline");
            button.Click += (_, _) => action();
            System.Windows.Automation.AutomationProperties.SetName(button, label);
            stack.Children.Add(button);
        }
        Heading("外观", UiTypography.PageTitle);
        Heading("颜色来源");
        foreach (var (source, label) in new[] { ("system", "系统强调色"), ("custom", "自选主题色"), ("default", "墨紫") })
            Choice(label, appearance.Source == source, () => model.SetChromeAppearance(appearance with { Source = source }));
        if (appearance.Source == "custom")
        {
            Heading("主题色");
            var swatches = new StackPanel { Orientation = Orientation.Horizontal };
            foreach (var seed in new[] { "#6750A4", "#2872B5", "#307B62", "#A34865", "#B16C29" })
            {
                var swatch = new Button { Width = 44, Height = 44, Margin = new Thickness(0, 0, 10, 0), Background = new SolidColorBrush((Color)ColorConverter.ConvertFromString(seed)), ToolTip = seed };
                System.Windows.Automation.AutomationProperties.SetName(swatch, "主题色 " + seed);
                swatch.Click += (_, _) => model.SetChromeAppearance(appearance with { Seed = seed });
                swatches.Children.Add(swatch);
            }
            stack.Children.Add(swatches);
            var input = new TextBox { Text = appearance.Seed, FontSize = UiTypography.Body, Margin = new Thickness(0, 14, 0, 5), Padding = new Thickness(12), MaxLength = 7 };
            System.Windows.Automation.AutomationProperties.SetName(input, "主题色十六进制");
            input.SetResourceReference(ForegroundProperty, "TextPrimary"); input.SetResourceReference(BackgroundProperty, "ToolbarBackground");
            stack.Children.Add(input);
            var error = new TextBlock { Text = "请输入 #RRGGBB 格式的颜色", FontSize = UiTypography.Compact, Visibility = Visibility.Collapsed, Foreground = Brushes.IndianRed };
            stack.Children.Add(error);
            Choice("应用颜色", false, () =>
            {
                var value = input.Text.Trim();
                if (!System.Text.RegularExpressions.Regex.IsMatch(value, "^#[0-9a-fA-F]{6}$")) { error.Visibility = Visibility.Visible; return; }
                model.SetChromeAppearance(appearance with { Seed = value });
            });
        }
        Heading("明暗模式");
        foreach (var (mode, label) in new[] { ("system", "跟随系统"), ("light", "浅色"), ("dark", "深色") })
            Choice(label, appearance.Mode == mode, () => model.SetChromeAppearance(appearance with { Mode = mode }));
        Heading("加载动效");
        var indicator = new MaterialLoadingIndicator { HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 8) };
        indicator.SetResourceReference(MaterialLoadingIndicator.ForegroundProperty, "AccentPurple");
        stack.Children.Add(indicator);
        Content = stack;
    }
}
