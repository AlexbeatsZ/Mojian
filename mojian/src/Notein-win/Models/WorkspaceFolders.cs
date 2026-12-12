namespace Notein_win.Models;

/// <summary>One visible v3 folder. The top-level direct-page adapter never becomes another folder.</summary>
internal sealed class WorkspaceFolder(NotebookWorkspace root, SectionNode? section)
{
    public NotebookWorkspace Root { get; } = root;
    public SectionNode? Section { get; } = section;
    public string Id => Section?.Id ?? Root.Id;
    public string Title => Section?.Title ?? Root.Title;
    public IEnumerable<SectionNode> Children => Section?.Children ?? Root.Sections.Where(node => node.Id != Root.Id);
    public IReadOnlyList<NotePage> Pages => (Section ?? Root.RootPagesSection())?.Pages ?? [];
    public List<NotePage> EditablePages => (Section ?? Root.RootPagesSection(true)!).Pages;
    public string Path => Section == null ? Root.Title : string.Join(" / ", new[] { Root.Title }.Concat(Root.Breadcrumb(Id).Select(node => node.Title)));

    public bool Expanded
    {
        get => Section?.Expanded ?? Root.Expanded;
        set { if (Section != null) Section.Expanded = value; else Root.Expanded = value; }
    }

    public bool Contains(string id) => Id == id || Children.Any(child => ContainsNode(child, id));

    private static bool ContainsNode(SectionNode node, string id) => node.Id == id || node.Children.Any(child => ContainsNode(child, id));

    public IEnumerable<NotePage> AllPages() => Pages.Concat(Children.SelectMany(PagesIn));

    private static IEnumerable<NotePage> PagesIn(SectionNode section) => section.Pages.Concat(section.Children.SelectMany(PagesIn));

    public SectionNode AsSection() => Section ?? new SectionNode(Root.Id, Root.Title)
    {
        AdditionalData = Root.AdditionalData,
        Pages = Root.RootPagesSection()?.Pages ?? [],
        Children = Children.ToList(),
        Expanded = Root.Expanded,
    };
}

public sealed partial class NotebookLibrary
{
    internal IEnumerable<WorkspaceFolder> Folders()
    {
        foreach (var root in Notebooks)
        {
            yield return new WorkspaceFolder(root, null);
            foreach (var section in root.FlattenAllSections())
                if (section.Id != root.Id) yield return new WorkspaceFolder(root, section);
        }
    }

    internal WorkspaceFolder? FindFolder(string? id)
    {
        if (string.IsNullOrEmpty(id)) return null;
        foreach (var root in Notebooks)
        {
            if (root.Id == id) return new WorkspaceFolder(root, null);
            if (root.FindSection(id) is { } section) return new WorkspaceFolder(root, section);
        }
        return null;
    }

    internal (NotebookWorkspace Notebook, SectionNode Folder, NotePage Page)? FindPageLocation(string? pageId, string? notebookHint = null)
    {
        if (string.IsNullOrEmpty(pageId)) return null;
        var hint = Notebooks.FirstOrDefault(notebook => notebook.Id == notebookHint);
        if (hint?.FindPage(pageId, out var hintedFolder) is { } hinted && hintedFolder != null)
            return (hint, hintedFolder, hinted);
        foreach (var notebook in Notebooks)
            if (notebook != hint && notebook.FindPage(pageId, out var folder) is { } page && folder != null)
                return (notebook, folder, page);
        return null;
    }

    internal string? AddFolder(string title, string? parentId)
    {
        if (parentId != null && FindFolder(parentId) == null) return null;
        var node = new SectionNode(IdFactory.New("section"), string.IsNullOrWhiteSpace(title) ? "新文件夹" : title.Trim());
        InsertFolder(node, FindFolder(parentId));
        return node.Id;
    }

    internal bool MoveFolder(string sourceId, string? parentId)
    {
        var source = FindFolder(sourceId);
        var parent = FindFolder(parentId);
        if (!CanPlace(source, parent, parentId)) return false;
        if (source!.Section == null && parent == null) return false;
        var moved = source.AsSection();
        DetachFolder(source);
        InsertFolder(moved, parent);
        return true;
    }

    internal string? CopyFolder(string sourceId, string? parentId, out Dictionary<string, string> pageIds)
    {
        pageIds = new();
        var source = FindFolder(sourceId);
        var parent = FindFolder(parentId);
        if (!CanPlace(source, parent, parentId)) return null;
        var copy = NotebookWorkspace.CloneSection(source!.AsSection(), pageIds, keepTitles: true);
        InsertFolder(copy, parent);
        return copy.Id;
    }

    internal bool MergeFolder(string sourceId, string targetId)
    {
        var source = FindFolder(sourceId);
        var target = FindFolder(targetId);
        if (!CanPlace(source, target, targetId)) return false;
        var children = source!.Children.ToList();
        var pages = source.Pages.ToList();
        DetachFolder(source);
        target!.EditablePages.AddRange(pages);
        var destination = target.Section?.Children ?? target.Root.Sections;
        destination.AddRange(children);
        target.Expanded = true;
        return true;
    }

    private static bool CanPlace(WorkspaceFolder? source, WorkspaceFolder? parent, string? parentId) =>
        source != null && (parentId == null || (parent != null && !source.Contains(parentId)));

    internal bool RemoveFolder(string id)
    {
        if (FindFolder(id) is not { } folder) return false;
        DetachFolder(folder);
        return true;
    }

    private void DetachFolder(WorkspaceFolder source)
    {
        if (source.Section == null) { DeleteNotebook(source.Id); return; }
        var breadcrumb = source.Root.Breadcrumb(source.Id);
        var siblings = breadcrumb.Count > 1 ? breadcrumb[^2].Children : source.Root.Sections;
        siblings.Remove(source.Section);
    }

    private void InsertFolder(SectionNode folder, WorkspaceFolder? parent)
    {
        if (parent != null)
        {
            (parent.Section?.Children ?? parent.Root.Sections).Add(folder);
            parent.Expanded = true;
            return;
        }
        var root = new NotebookWorkspace
        {
            Id = folder.Id, Title = folder.Title, AdditionalData = folder.AdditionalData,
            Expanded = folder.Expanded, Sections = folder.Children.ToList(),
        };
        if (folder.Pages.Count > 0) root.RootPagesSection(true)!.Pages = folder.Pages;
        Notebooks.Add(root);
        if (string.IsNullOrEmpty(ActiveNotebookId)) ActiveNotebookId = root.Id;
    }
}
