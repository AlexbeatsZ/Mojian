using System.Windows;
using Notein_win.ViewModels;

namespace Notein_win.Models;

public interface INotebookTreeRow;

public sealed class SectionRow : INotebookTreeRow
{
    private static readonly string[] SectionColors = ["#7719AA", "#185ABD", "#C239B3", "#CA5010"];

    public SectionNode Section { get; }
    public int Depth { get; }
    public Thickness Indent => new(5 + (Depth + 1) * 12, 0, 6, 0);
    public bool HasChildren => Section.Children.Count > 0 || Section.Pages.Count > 0;
    public bool IsExpanded => HasChildren && Section.Expanded;
    public bool IsSelected { get; }
    public string SectionColorHex => SectionColors[Math.Abs(Depth + 1) % SectionColors.Length];
    public System.Windows.Media.Brush SectionColorBrush => new System.Windows.Media.SolidColorBrush((System.Windows.Media.Color)System.Windows.Media.ColorConverter.ConvertFromString(SectionColorHex));

    public SectionRow(SectionNode section, int depth, bool isSelected = false)
    {
        Section = section;
        Depth = depth;
        IsSelected = isSelected;
    }
}

public sealed class NotebookPaneRow : INotebookTreeRow
{
    private static readonly string[] SectionColors = ["#7719AA", "#185ABD", "#C239B3", "#CA5010"];

    public NotebookWorkspace Notebook { get; }
    public string Id => Notebook.Id;
    public string Title => Notebook.Title;
    public bool HasChildren => Notebook.Sections.Any(section => section.Id != Id || section.Pages.Count > 0);
    public bool IsExpanded => HasChildren && Notebook.Expanded;
    public bool IsActive { get; }
    public bool IsSelected => IsActive;
    public bool IsFocused { get; }
    public string AccentHex { get; }
    public System.Windows.Media.Brush AccentBrush { get; }

    public NotebookPaneRow(NotebookWorkspace notebook, int index, bool isActive)
    {
        Notebook = notebook;
        IsActive = isActive;
        IsFocused = isActive;
        AccentHex = SectionColors[Math.Abs(index) % SectionColors.Length];
        AccentBrush = new System.Windows.Media.SolidColorBrush(
            (System.Windows.Media.Color)System.Windows.Media.ColorConverter.ConvertFromString(AccentHex));
    }
}

public sealed class PageTreeRow : ObservableObject, INotebookTreeRow
{
    public string NotebookId { get; init; } = string.Empty;
    private static readonly string[] SectionColors = ["#7719AA", "#185ABD", "#C239B3", "#CA5010"];

    public string Title { get; init; } = string.Empty;
    public string SectionId { get; init; } = string.Empty;
    public required NotePage Page { get; init; }
    public int Depth { get; init; }
    public Thickness Indent => new(25 + Depth * 12, 0, 6, 0);
    public bool IsSelected { get; init; }
    public bool IsPdf => Page.IsPdfPage;
    /// <summary>Sync conflict letter/color for this page (native-sync.md "Conflict review").</summary>
    private Services.ConflictMark? _conflict;
    public Services.ConflictMark? Conflict
    {
        get => _conflict;
        set
        {
            if (!SetField(ref _conflict, value)) return;
            OnPropertyChanged(nameof(HasConflict));
            OnPropertyChanged(nameof(ConflictLetter));
        }
    }
    public bool HasConflict => Conflict != null;
    public string ConflictLetter => Conflict is { } mark ? Services.SyncConflictReview.Letter(mark) : string.Empty;
    public string SectionColorHex => SectionColors[Math.Abs(Depth + 1) % SectionColors.Length];
    public System.Windows.Media.Brush SectionColorBrush => new System.Windows.Media.SolidColorBrush(
        (System.Windows.Media.Color)System.Windows.Media.ColorConverter.ConvertFromString(SectionColorHex));
}

