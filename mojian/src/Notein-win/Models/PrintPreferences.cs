namespace Notein_win.Models;

// Image IDs belong to the current output scope; only reusable dialog choices are remembered.
public sealed record PrintPreferences(ExportScope Scope = ExportScope.Page, ExportPaper Paper = ExportPaper.Auto,
    bool Landscape = false, double MarginMm = 0, bool TrimTrailingBlank = true,
    string PageRange = "", bool HideBackgroundFormat = true, int BackgroundFormatPolicyVersion = 0)
{
    public ExportOptions Restore() => new(
        Scope: Enum.IsDefined(Scope) ? Scope : ExportScope.Page,
        Paper: Enum.IsDefined(Paper) ? Paper : ExportPaper.Auto,
        Landscape: Landscape, MarginMm: 0,
        TrimTrailingBlank: TrimTrailingBlank, PageRange: PageRange ?? "", Printing: true,
        // Older releases saved their visible-guides default as an ordinary false value.
        HideBackgroundFormat: BackgroundFormatPolicyVersion < 1 || HideBackgroundFormat);

    public static PrintPreferences From(ExportOptions options) => new(options.Scope, options.Paper,
        options.Landscape, 0, options.TrimTrailingBlank, options.PageRange, options.HideBackgroundFormat, 1);
}
