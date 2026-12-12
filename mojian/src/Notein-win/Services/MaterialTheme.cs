using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Bdziam.UI.Theming.MaterialColors.ColorSpace;
using Bdziam.UI.Theming.MaterialColors.Scheme;
using Notein_win.Models;
using Windows.UI.ViewManagement;

namespace Notein_win.Services;

/// <summary>Google's tonal-spot algorithm via a pinned C# port. Application surfaces only.</summary>
public static class MaterialTheme
{
    public static bool IsDark(ChromeAppearance appearance)
    {
        if (appearance.Mode != "system") return appearance.Mode != "light";
        try
        {
            var background = new UISettings().GetColorValue(UIColorType.Background);
            return background.R * .2126 + background.G * .7152 + background.B * .0722 < 128;
        }
        catch { return true; }
    }

    public static uint ResolveSeed(ChromeAppearance appearance)
    {
        appearance = appearance.Normalize();
        if (appearance.Source == "system")
        {
            try
            {
                var accent = new UISettings().GetColorValue(UIColorType.Accent);
                return 0xFF000000u | (uint)accent.R << 16 | (uint)accent.G << 8 | accent.B;
            }
            catch { return 0xFF6750A4; }
        }
        return appearance.Source == "custom" ? 0xFF000000u | Convert.ToUInt32(appearance.Seed[1..], 16) : 0xFF6750A4;
    }

    public static IReadOnlyDictionary<string, Color> Colors(uint seed, bool dark)
    {
        var scheme = new TonalSpotScheme(Hct.FromInt(seed), dark, 0);
        var colors = new Dictionary<string, uint>
        {
            ["WindowBackground"] = scheme.Surface, ["TitleBarBackground"] = scheme.Surface,
            ["RibbonBackground"] = scheme.Surface, ["ToolbarBackground"] = scheme.SurfaceContainer,
            ["RibbonTabHover"] = scheme.SurfaceContainerHighest, ["RibbonTabSelected"] = scheme.SecondaryContainer,
            ["SectionPaneBackground"] = scheme.SurfaceContainerLow, ["MenuSurfaceBackground"] = scheme.SurfaceContainerLow,
            ["RailBackground"] = scheme.Surface, ["BorderHairline"] = scheme.OutlineVariant, ["BorderStrong"] = scheme.Outline,
            ["AccentPurple"] = scheme.Primary, ["AccentBlue"] = scheme.Primary,
            ["Md_on_primary"] = scheme.OnPrimary, ["Md_on_secondary_container"] = scheme.OnSecondaryContainer,
            ["Md_error"] = scheme.Error, ["Md_on_error"] = scheme.OnError,
            ["ConflictAddText"] = dark ? 0xFF8ED8A5 : 0xFF1A572E,
            ["ConflictModifyText"] = dark ? 0xFFF0CA88 : 0xFF654207,
            ["ConflictDeleteText"] = dark ? 0xFFFFB4AB : 0xFF862423,
            ["TextPrimary"] = scheme.OnSurface, ["TextSecondary"] = scheme.OnSurfaceVariant, ["TextMuted"] = scheme.Outline,
            ["SelectedOverlay"] = scheme.SecondaryContainer, ["SelectionFill"] = scheme.SecondaryContainer,
            ["SelectionStroke"] = scheme.Primary, ["MaterialHigh"] = scheme.SurfaceContainerHigh,
            ["MaterialHighest"] = scheme.SurfaceContainerHighest, ["MaterialOnSelected"] = scheme.OnSecondaryContainer,
        };
        return colors.ToDictionary(pair => pair.Key, pair => Color.FromRgb((byte)(pair.Value >> 16), (byte)(pair.Value >> 8), (byte)pair.Value));
    }

    internal static void AddMenuSeparator(ContextMenu menu)
    {
        var separator = new Separator();
        separator.SetResourceReference(FrameworkElement.StyleProperty, "MenuSeparatorStyle");
        menu.Items.Add(separator);
    }

    public static void Apply(ResourceDictionary resources, ChromeAppearance appearance)
    {
        foreach (var (key, color) in Colors(ResolveSeed(appearance), IsDark(appearance)))
        {
            resources[key] = new SolidColorBrush(color);
            resources[key + "Color"] = color;
        }
        var primary = ((SolidColorBrush)resources["AccentPurple"]).Color;
        resources["HoverOverlay"] = new SolidColorBrush(Color.FromArgb(20, primary.R, primary.G, primary.B));
    }
}

internal sealed class MaterialThemeWatcher : IDisposable
{
    private readonly Window _window;
    private readonly Func<ChromeAppearance> _appearance;
    private readonly Action _apply;
    private readonly UISettings? _settings;
    public MaterialThemeWatcher(Window window, Func<ChromeAppearance> appearance, Action apply)
    {
        _window = window; _appearance = appearance; _apply = apply;
        try { _settings = new UISettings(); _settings.ColorValuesChanged += OnChanged; }
        catch { /* The default/custom palette remains usable without a Windows color provider. */ }
    }
    private void OnChanged(UISettings sender, object args)
    {
        if (_window.Dispatcher.HasShutdownStarted) return;
        _window.Dispatcher.BeginInvoke(() =>
        {
            var appearance = _appearance();
            if (appearance.Source == "system" || appearance.Mode == "system") _apply();
        });
    }
    public void Dispose() { if (_settings != null) _settings.ColorValuesChanged -= OnChanged; }
}
