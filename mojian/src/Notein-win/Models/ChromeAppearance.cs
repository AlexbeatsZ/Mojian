namespace Notein_win.Models;

/// <summary>Device-local application appearance; independent from every document's colors.</summary>
public sealed record ChromeAppearance(string Source = "default", string Seed = "#6750A4", string Mode = "dark")
{
    public ChromeAppearance Normalize() => new(
        Source is "custom" or "system" ? Source : "default",
        System.Text.RegularExpressions.Regex.IsMatch(Seed ?? "", "^#[0-9a-fA-F]{6}$") ? Seed!.ToUpperInvariant() : "#6750A4",
        Mode is "light" or "system" ? Mode : "dark");
}
