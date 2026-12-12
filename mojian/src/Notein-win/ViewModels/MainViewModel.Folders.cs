using System.IO;
using System.Windows.Input;
using Notein_win.Models;
using Notein_win.Services;

namespace Notein_win.ViewModels;

public sealed partial class MainViewModel
{
    private string? _selectedFolderId;

    internal WorkspaceFolder? SelectedFolder => _library.FindFolder(_selectedFolderId)
        ?? _library.FindFolder(ActiveWorkspace.FocusedSectionId)
        ?? _library.FindFolder(ActiveWorkspace.Id);
    public string? SelectedFolderId => SelectedFolder?.Id;

    internal bool SelectFolder(string? id, bool reveal = false)
    {
        if (_library.FindFolder(id) == null) return false;
        _selectedFolderId = id;
        if (reveal) ExpandFolderPath(id!);
        SaveSettings();
        RefreshNavigation();
        return true;
    }

    private void ExpandFolderPath(string id)
    {
        if (_library.FindFolder(id) is not { } folder) return;
        folder.Root.Expanded = true;
        if (folder.Section != null)
            foreach (var ancestor in folder.Root.Breadcrumb(folder.Section.Id)) ancestor.Expanded = true;
    }

    private void ToggleFolderExpanded(string? id)
    {
        if (_library.FindFolder(id) is not { } folder) return;
        folder.Expanded = !folder.Expanded;
        SaveSettings();
        RefreshSectionRows();
    }

    internal void AddFolder(string title, string? parentId)
    {
        string? created = null;
        if (ChangeFolderStructure(candidate => (created = candidate.AddFolder(title, parentId)) != null))
            SelectFolder(created, reveal: true);
    }

    internal bool RenameFolder(string id, string title) => CommitRename(title, library => library.FindFolder(id),
        (folder, name) =>
        {
            if (folder.Section is { } section) section.Title = name;
            else
            {
                folder.Root.Title = name;
                folder.Root.RootPagesSection();
            }
        });

    internal bool DeleteFolder(string id) => ChangeFolderStructure(candidate => candidate.RemoveFolder(id), deleting: true);

    internal bool MoveFolder(string sourceId, string? parentId)
        => ChangeFolderStructure(candidate => candidate.MoveFolder(sourceId, parentId));

    internal bool CopyFolder(string sourceId, string? parentId)
    {
        var copies = new Dictionary<string, string>();
        return ChangeFolderStructure(candidate => candidate.CopyFolder(sourceId, parentId, out copies) != null, () => copies);
    }

    internal bool MergeFolder(string sourceId, string targetId)
    {
        var sourceWasSelected = SelectedFolderId == sourceId;
        var merged = ChangeFolderStructure(candidate => candidate.MergeFolder(sourceId, targetId));
        if (merged && sourceWasSelected) SelectFolder(targetId, reveal: true);
        return merged;
    }

    private NotePage? ChangePageFolder(string sourceSectionId, string pageId, string targetFolderId, bool copy, int? targetIndex)
    {
        NotePage? result = null;
        ChangeFolderStructure(candidate =>
        {
            var target = candidate.FindFolder(targetFolderId);
            var source = candidate.FindPageLocation(pageId);
            if (target == null || source is not { } entry || entry.Folder.Id != sourceSectionId) return false;
            var page = copy ? NotebookWorkspace.ClonePage(entry.Page, keepTitle: true) : entry.Page;
            if (!copy) entry.Folder.Pages.Remove(entry.Page);
            var pages = target.EditablePages;
            pages.Insert(Math.Clamp(targetIndex ?? pages.Count, 0, pages.Count), page);
            result = page;
            return true;
        }, copy ? () => new Dictionary<string, string> { [pageId] = result!.Id } : null);
        return result;
    }

    private bool ChangeFolderStructure(Func<NotebookLibrary, bool> change,
        Func<IReadOnlyDictionary<string, string>>? copies = null, bool deleting = false)
        => _workspaceUiGate.Run(() =>
        {
            SaveOpenDocuments();
            var candidate = _library.CopyForSave();
            if (!change(candidate)) return false;
            using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
            var staged = new List<string>();
            try
            {
                if (copies != null)
                    foreach (var (source, target) in copies())
                    {
                        var original = _library.FindPageLocation(source)!.Value;
                        var destination = candidate.FindPageLocation(target)!.Value;
                        _store.CopyPageData(original.Notebook.Id, source, destination.Notebook.Id, destination.Page);
                        staged.Add(target);
                    }
                SaveFolderStructure(candidate);
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                if (!StructureRecoveryRequired)
                    foreach (var target in staged) _store.DeletePageData(string.Empty, target);
                SaveStateText = deleting ? "删除失败，内容已保留，请重试" : "保存失败，请重试";
                throw;
            }
            AdoptFolderStructure(candidate);
            SaveSettings();
            SaveStateText = "已保存";
            LocalSaveCompleted?.Invoke();
            RefreshNavigation();
            NotifyAllWorkspaceProperties();
            return true;
        });

    private (NotebookWorkspace Notebook, NotePage Page) CreatePage(NotebookLibrary candidate, string title, PageAppearance appearance)
    {
        var folder = candidate.FindFolder(SelectedFolderId)!;
        var page = new NotePage(IdFactory.New("page"), string.IsNullOrWhiteSpace(title) ? "无标题页" : title.Trim())
        {
            Appearance = appearance.Clone()
        };
        folder.EditablePages.Add(page);
        return (folder.Root, page);
    }

    private void BindCreatedPage(PageDocument document)
    {
        SelectLibraryLocation(document.NotebookId, document.PageId);
        ExpandFolderPath(SelectedFolderId!);
        AssignFocusedDocument(document);
        _store.ForgetInactivePages(PrimaryDocument, SecondaryDocument);
        LocalSaveCompleted?.Invoke();
        RefreshNavigation();
        OnPropertyChanged(nameof(HasActivePage));
        CommandManager.InvalidateRequerySuggested();
    }

    private void AdoptFolderStructure(NotebookLibrary candidate)
    {
        // Canvas undo callbacks can retain NotePage references across a directory operation.
        var pages = _library.Notebooks.SelectMany(book => book.FlattenAllSections())
            .SelectMany(section => section.Pages).ToDictionary(page => page.Id);
        foreach (var section in candidate.Notebooks.SelectMany(book => book.FlattenAllSections()))
            for (var index = 0; index < section.Pages.Count; index++)
            {
                var published = section.Pages[index];
                if (!pages.TryGetValue(published.Id, out var live)) continue;
                live.Title = published.Title;
                section.Pages[index] = live;
            }

        var primary = RebaseDocument(PrimaryDocument);
        var secondary = RebaseDocument(SecondaryDocument);
        _library = candidate;
        if (primary == null && PrimaryDocument != null) PrimaryDocument = null;
        if (secondary == null && SecondaryDocument != null) SecondaryDocument = null;
        UpdateEditorLocationAfterStructureChange();
        if (_library.FindFolder(_selectedFolderId) == null) _selectedFolderId = null;
        _store.ForgetInactivePages(PrimaryDocument, SecondaryDocument);
        OnPropertyChanged(nameof(FocusedDocument));
        OnPropertyChanged(nameof(HasActivePage));
        CommandManager.InvalidateRequerySuggested();

        PageDocument? RebaseDocument(PageDocument? document)
        {
            if (document == null || candidate.FindPageLocation(document.PageId, document.NotebookId) is not { } target)
                return null;
            if (target.Notebook.Id != document.NotebookId)
            {
                document.NotebookId = target.Notebook.Id;
                RememberViewport(document);
            }
            return document;
        }
    }

    private void UpdateEditorLocationAfterStructureChange()
    {
        if (FocusedSlot == CanvasSlot.Right && SecondaryDocument == null && PrimaryDocument != null) FocusedSlot = CanvasSlot.Left;
        else if (FocusedSlot == CanvasSlot.Left && PrimaryDocument == null && SecondaryDocument != null) FocusedSlot = CanvasSlot.Right;
        if (FocusedDocument is { } focused) SelectLibraryLocation(focused.NotebookId, focused.PageId);
        else
        {
            ActiveWorkspace.SelectedPageId = string.Empty;
            ActiveWorkspace.SelectedPageSectionId = string.Empty;
        }
    }

    private PageDocument LoadRelocatedPage(PageDocument previous, string notebookId)
    {
        var document = _store.LoadPage(notebookId, previous.PageId);
        if (notebookId != previous.NotebookId)
        {
            document.Viewport = previous.Viewport;
            RememberViewport(document);
        }
        return document;
    }
}
