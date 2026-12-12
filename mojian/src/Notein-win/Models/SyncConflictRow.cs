using Notein_win.Services;

namespace Notein_win.Models;

/// <summary>A conflicted file as navigation and the review bar show it.</summary>
public sealed class SyncConflictRow
{
    public SyncConflictRow(NativeSyncConflictItem item, string label, string? notebookId, string? pageId, bool isSelected = false)
    {
        Item = item;
        Label = label;
        IsSelected = isSelected;
        Mark = SyncConflictReview.MarkOf(item.Action);
        NotebookId = notebookId;
        PageId = pageId;
    }

    public NativeSyncConflictItem Item { get; }
    public string Path => Item.Path;
    public string Label { get; }
    public bool IsSelected { get; }
    public string? NotebookId { get; }
    public string? PageId { get; }
    public ConflictMark Mark { get; }
    public string Letter => SyncConflictReview.Letter(Mark);
    public bool IsPage => SyncConflictReview.IsPageFile(Item.Path);
    /// <summary>"两边都要" needs both JSON versions (the engine refuses it otherwise).</summary>
    public bool CanKeepBoth => (IsPage || Item.Path.EndsWith(".json", StringComparison.Ordinal)) && Item.LocalFile != null && Item.RemoteFile != null;
    public string Summary => SyncConflictReview.SummaryText(Item.LocalOnly, Item.RemoteOnly, Item.Changed);
    public SyncConflictRow WithSelection(bool selected) => new(Item, Label, NotebookId, PageId, selected);
}
