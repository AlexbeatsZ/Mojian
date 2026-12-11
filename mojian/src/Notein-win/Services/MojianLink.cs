using System.Text.RegularExpressions;

namespace Notein_win.Services;

/// <summary>A folder in a notebook, or a stable page identity with a folder location hint.</summary>
internal sealed record MojianLink(string NotebookId, string SectionId, string? PageId = null)
{
    private const string Id = "[A-Za-z0-9_-](?:[A-Za-z0-9._-]{0,237}[A-Za-z0-9_-])?";
    private static readonly Regex Pattern = new(
        $@"\Amojian://(?:open/notebook|notebook)/({Id})/section/({Id})(?:/page/({Id}))?\z",
        RegexOptions.CultureInvariant);

    public string Encode() => $"mojian://open/notebook/{NotebookId}/section/{SectionId}" +
        (PageId == null ? string.Empty : $"/page/{PageId}");

    public static MojianLink? Parse(string? value)
    {
        if (value == null || value.Length > 800) return null;
        var match = Pattern.Match(value);
        return match.Success ? new MojianLink(match.Groups[1].Value, match.Groups[2].Value,
            match.Groups[3].Success ? match.Groups[3].Value : null) : null;
    }
}
