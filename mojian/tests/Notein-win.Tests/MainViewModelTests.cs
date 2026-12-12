using System.IO;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;
using Xunit;

namespace Notein_win.Tests;

public class MainViewModelTests
{
    [Fact]
    public void FullPageMode_UsesTransientTreeAndPreservesNormalTreePreference()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences)
        {
            IsSectionPaneVisible = true,
        };

        var document = viewModel.FocusedDocument;
        viewModel.IsFullPageMode = true;

        Assert.False(viewModel.IsSectionPaneOpen);
        viewModel.ToggleSectionPaneCommand.Execute(null);
        Assert.True(viewModel.IsSectionPaneOpen);

        viewModel.IsFullPageMode = false;

        Assert.Same(document, viewModel.FocusedDocument);
        Assert.True(viewModel.IsSectionPaneVisible);
        Assert.True(viewModel.IsSectionPaneOpen);
    }

    [Fact]
    public void RememberedMissingWorkspace_IsNotRecreatedAsSampleLibrary()
    {
        using var temp = new TemporaryDirectory();
        var missing = Path.Combine(temp.Path, "deleted-workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        preferences.Save(new AppPreferences { WorkspaceRoot = missing });

        var error = Assert.Throws<WorkspaceLibraryMissingException>(() => new MainViewModel(null, preferences));
        Assert.Equal(missing, error.Root);
        Assert.False(Directory.Exists(missing));
        Assert.Equal(missing, preferences.Load().WorkspaceRoot);
    }

    [Fact]
    public void NotebookPaneRow_UsesAndroidExpansionAndRootFocusContract()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences);

        var notebookRow = Assert.Single(viewModel.NotebookTreeRows.OfType<NotebookPaneRow>());
        Assert.False(notebookRow.IsActive);
        Assert.Equal("#7719AA", notebookRow.AccentHex);
        Assert.NotEmpty(viewModel.NotebookTreeRows.OfType<SectionRow>());

        viewModel.ToggleFolderExpandCommand.Execute(notebookRow.Id);
        Assert.Empty(viewModel.NotebookTreeRows.OfType<SectionRow>());
        var document = viewModel.FocusedDocument;
        viewModel.SelectFolderCommand.Execute(notebookRow.Id);

        Assert.Equal(notebookRow.Id, viewModel.SelectedFolderId);
        Assert.Same(document, viewModel.FocusedDocument);
        Assert.Empty(viewModel.NotebookTreeRows.OfType<PageTreeRow>());
    }

    [Fact]
    public void ExpandedTopFoldersShowTheirDirectPagesBeforeTheNextFolder()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences);

        viewModel.AddNotebook("Middle");
        var middleId = viewModel.SelectedFolderId;
        viewModel.AddPage("Middle page", viewModel.LastPageAppearance);
        viewModel.AddNotebook("Last");
        var lastId = viewModel.SelectedFolderId;
        viewModel.AddPage("Last page", viewModel.LastPageAppearance);

        viewModel.SelectFolderCommand.Execute(middleId);

        var rows = viewModel.NotebookTreeRows.ToList();
        var middleIndex = rows.FindIndex(row => row is NotebookPaneRow notebook && notebook.Id == middleId);
        Assert.True(middleIndex >= 0);
        Assert.Equal(middleId, Assert.IsType<PageTreeRow>(rows[middleIndex + 1]).SectionId);
        Assert.Equal(lastId, Assert.IsType<NotebookPaneRow>(rows[middleIndex + 2]).Id);
        Assert.IsType<PageTreeRow>(rows[middleIndex + 3]);
        Assert.Single(rows.OfType<NotebookPaneRow>(), row => row.IsActive);
        Assert.All(rows.OfType<SectionRow>(), row => Assert.False(row.IsSelected));
    }

    [Fact]
    public void ExpandingInactiveNotebookAndNestedSectionsPreservesFocusedPage()
    {
        using var temp = new TemporaryDirectory();
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(Path.Combine(temp.Path, "workspace"), preferences);
        var inactive = viewModel.ActiveWorkspace;
        var section = inactive.Sections[0];
        viewModel.AddChildSection(section.Id, "Nested");
        var childId = viewModel.SelectedFolderId!;
        viewModel.AddChildSection(childId, "Grandchild");
        viewModel.SelectFolderCommand.Execute(section.Id);
        viewModel.AddNotebook("Focused");
        viewModel.AddPage("Focused page", viewModel.LastPageAppearance);
        var activeId = viewModel.ActiveWorkspace.Id;
        var document = viewModel.FocusedDocument;
        var pageRows = viewModel.NotebookTreeRows.OfType<PageTreeRow>().Select(row => (row.NotebookId, row.SectionId, row.Page.Id)).ToArray();

        viewModel.ToggleFolderExpandCommand.Execute(inactive.Id);
        Assert.DoesNotContain(viewModel.NotebookTreeRows.OfType<SectionRow>(), row => row.Section.Id == section.Id);
        viewModel.ToggleFolderExpandCommand.Execute(inactive.Id);
        Assert.Contains(viewModel.NotebookTreeRows.OfType<SectionRow>(), row => row.Section.Id == section.Id);
        viewModel.ToggleFolderExpandCommand.Execute(section.Id);
        Assert.DoesNotContain(viewModel.NotebookTreeRows.OfType<SectionRow>(), row => row.Section.Id == childId);
        viewModel.ToggleFolderExpandCommand.Execute(section.Id);
        Assert.Contains(viewModel.NotebookTreeRows.OfType<SectionRow>(), row => row.Section.Id == childId);

        Assert.Equal(activeId, viewModel.ActiveWorkspace.Id);
        Assert.Same(document, viewModel.FocusedDocument);
        Assert.Equal(pageRows, viewModel.NotebookTreeRows.OfType<PageTreeRow>().Select(row => (row.NotebookId, row.SectionId, row.Page.Id)).ToArray());
        Assert.True(Assert.Single(viewModel.NotebookTreeRows.OfType<NotebookPaneRow>(), row => row.Id == activeId).IsFocused);
        Assert.DoesNotContain(viewModel.NotebookTreeRows.OfType<SectionRow>(), row => row.IsSelected);
        Assert.Equal(document!.PageId, Assert.Single(viewModel.NotebookTreeRows.OfType<PageTreeRow>(), row => row.IsSelected).Page!.Id);
    }

    [Fact]
    public void SelectingInactiveFolderChangesManagementTargetAndKeepsFocusedCanvas()
    {
        using var temp = new TemporaryDirectory();
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(Path.Combine(temp.Path, "workspace"), preferences);
        var inactive = viewModel.ActiveWorkspace;
        var section = inactive.Sections[0];
        viewModel.AddNotebook("Focused");
        viewModel.AddPage("Focused page", viewModel.LastPageAppearance);
        var document = viewModel.FocusedDocument!;
        var editorRoot = viewModel.ActiveWorkspace.Id;

        viewModel.SelectFolderCommand.Execute(section.Id);

        Assert.Equal(section.Id, viewModel.SelectedFolderId);
        Assert.Equal(editorRoot, viewModel.ActiveWorkspace.Id);
        Assert.Same(document, viewModel.FocusedDocument);
        Assert.Equal(section.Id, Assert.Single(viewModel.NotebookTreeRows.OfType<SectionRow>(), row => row.IsSelected).Section.Id);
        var reloaded = new MainViewModel(viewModel.WorkspaceRoot, preferences);
        Assert.Equal(section.Id, reloaded.SelectedFolderId);
        Assert.Equal(document.PageId, reloaded.FocusedDocument!.PageId);
    }

    [Fact]
    public void AddPdfPage_PreservesNormalPageTemplateAndPersistsSourceGeometry()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences);
        var normalAppearance = new PageAppearance
        {
            PaperKind = PaperKind.A4,
            Theme = PageTheme.Light,
            Background = CanvasBackgroundFormat.GridStandard,
            PageColor = "#E2EDF8",
        };
        viewModel.TogglePageTheme(); // New pages follow the application-wide theme.
        Assert.NotNull(viewModel.AddPage("模板页", normalAppearance));

        var sourcePath = Path.Combine(temp.Path, "source.pdf");
        File.WriteAllBytes(sourcePath, "%PDF-test"u8.ToArray());
        var rendered = new RenderedPdfPage(2, 3, 612, 792, new byte[] { 137, 80, 78, 71 });

        var document = viewModel.AddPdfPage("来源 2", rendered, sourcePath, invert: true);

        Assert.NotNull(document);
        Assert.Equal(PaperKind.A4, viewModel.LastPageAppearance.PaperKind);
        Assert.Equal("#E2EDF8", viewModel.LastPageAppearance.PageColor);
        Assert.Equal(612, viewModel.ActiveWorkspace.SelectedPage()!.PdfWidthPoints);
        Assert.Equal(792, viewModel.ActiveWorkspace.SelectedPage()!.PdfHeightPoints);
        Assert.Equal("source.pdf", viewModel.ActiveWorkspace.SelectedPage()!.PdfSourceDocumentName);
        var background = Assert.Single(document!.Objects);
        Assert.True(background.IsPageBackground);
        Assert.True(background.ViewInverted);
        Assert.Equal(background.SourceAssetName, viewModel.ActiveWorkspace.SelectedPage()!.PdfSourceAssetName);
        var reloadedStore = new WorkspaceStore(workspace);
        Assert.True(File.Exists(reloadedStore.ResolveAsset(document.NotebookId, document.PageId, background.AssetName!)));

        var reloaded = reloadedStore.LoadPage(document.NotebookId, document.PageId);
        Assert.True(Assert.Single(reloaded.Objects).IsPageBackground);
    }

    [Fact]
    public void SpringLoadedEraserAndPanoramaExposeRealToolbarStateThenRestoreSelection()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences);
        Assert.True(viewModel.SelectToolImmediate("highlighter-blue"));
        var original = viewModel.SelectedTool;
        var eraser = viewModel.PressureEraserTool;
        eraser.EraserRadiusMm = ToolPreset.MinimumEraserRadiusMm;

        Assert.Same(eraser, viewModel.BeginSpringLoadedTool(SpringLoadedToolKind.Eraser));
        Assert.Same(eraser, viewModel.SelectedTool);
        Assert.True(eraser.IsSelected);
        viewModel.EndSpringLoadedTool(SpringLoadedToolKind.Eraser);
        Assert.Same(original, viewModel.SelectedTool);

        Assert.Null(viewModel.BeginSpringLoadedTool(SpringLoadedToolKind.PanoramaHand));
        Assert.True(viewModel.SingleFingerPanEnabled);
        Assert.DoesNotContain(viewModel.Tools, tool => tool.IsSelected);
        viewModel.EndSpringLoadedTool(SpringLoadedToolKind.PanoramaHand);
        Assert.False(viewModel.SingleFingerPanEnabled);
        Assert.Same(original, viewModel.SelectedTool);
    }

    [Fact]
    public void SpringLoadedEraserOnlyFlipsSelectionWithoutRebuildingToolCollections()
    {
        using var temp = new TemporaryDirectory();
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(Path.Combine(temp.Path, "workspace"), preferences);
        var original = viewModel.SelectedTool;
        var eraser = viewModel.PressureEraserTool;
        var resets = 0;
        foreach (var collection in new System.Collections.Specialized.INotifyCollectionChanged[]
            { viewModel.Tools, viewModel.PenTools, viewModel.EraserTools, viewModel.HighlighterTools, viewModel.LassoTools, viewModel.ShapeTools })
            collection.CollectionChanged += (_, args) => { if (args.Action == System.Collections.Specialized.NotifyCollectionChangedAction.Reset) resets++; };
        var notified = new List<string>();
        original.PropertyChanged += (_, args) => notified.Add("original:" + args.PropertyName);
        eraser.PropertyChanged += (_, args) => notified.Add("eraser:" + args.PropertyName);

        viewModel.BeginSpringLoadedTool(SpringLoadedToolKind.Eraser);
        Assert.True(viewModel.IsSpringLoadedEraserActive);
        Assert.True(eraser.IsSelected); Assert.False(original.IsSelected);
        viewModel.EndSpringLoadedTool(SpringLoadedToolKind.Eraser);
        Assert.False(viewModel.IsSpringLoadedEraserActive);
        Assert.True(original.IsSelected); Assert.False(eraser.IsSelected);

        Assert.Equal(0, resets);
        Assert.Equal(new[] { "eraser:IsSelected", "original:IsSelected", "eraser:IsSelected", "original:IsSelected" }.Order(), notified.Order());
        Assert.Contains(viewModel.FullPageToolbarItems.Concat(viewModel.FullPageToolbarAvailableItems), item => item.Id == "tool:" + original.Id && item.IsSelected);
        Assert.DoesNotContain(viewModel.FullPageToolbarItems.Concat(viewModel.FullPageToolbarAvailableItems), item => item.Id == "tool:" + eraser.Id && item.IsSelected);
    }

    [Fact]
    public void ReadingViewIsExclusiveWithPenModesAndExitsOnToolOrTagSelection()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences);
        var tool = viewModel.SelectedTool;

        viewModel.InsertSpaceModeEnabled = true;
        viewModel.ReadingViewEnabled = true;
        Assert.False(viewModel.InsertSpaceModeEnabled);
        Assert.False(viewModel.SingleFingerPanEnabled);
        Assert.DoesNotContain(viewModel.Tools, item => item.IsSelected);
        Assert.Contains(viewModel.FullPageToolbarAvailableItems.Concat(viewModel.FullPageToolbarItems), item => item.Id == "draw:reading" && item.IsSelected);

        viewModel.SingleFingerPanEnabled = true;
        Assert.False(viewModel.ReadingViewEnabled);

        viewModel.ReadingViewEnabled = true;
        viewModel.SelectToolFromToolbar(tool.Id, flyoutWasOpenAtPointerDown: false);
        Assert.False(viewModel.ReadingViewEnabled);
        Assert.False(viewModel.IsToolFlyoutOpen);
        Assert.True(tool.IsSelected);

        viewModel.ReadingViewEnabled = true;
        viewModel.PendingTagKind = CanvasTagKind.Important;
        Assert.False(viewModel.ReadingViewEnabled);
    }

    [Fact]
    public void ToolFlyoutRequiresASecondClickAndAnOpenFlyoutConsumesTheNextToolClick()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var viewModel = new MainViewModel(workspace, preferences);
        var first = viewModel.SelectedTool;
        var second = viewModel.ToolShelf.Tools.First(tool => tool.Id != first.Id);

        viewModel.SingleFingerPanEnabled = true;
        viewModel.SelectToolFromToolbar(first.Id, flyoutWasOpenAtPointerDown: false);
        Assert.False(viewModel.SingleFingerPanEnabled);
        Assert.False(viewModel.IsToolFlyoutOpen);

        viewModel.SelectToolFromToolbar(second.Id, flyoutWasOpenAtPointerDown: false);
        Assert.Same(second, viewModel.SelectedTool);
        Assert.False(viewModel.IsToolFlyoutOpen);

        viewModel.SelectToolFromToolbar(second.Id, flyoutWasOpenAtPointerDown: false);
        Assert.True(viewModel.IsToolFlyoutOpen);

        viewModel.SelectToolFromToolbar(first.Id, flyoutWasOpenAtPointerDown: true);
        Assert.Same(first, viewModel.SelectedTool);
        Assert.False(viewModel.IsToolFlyoutOpen);

        viewModel.SelectToolFromToolbar(first.Id, flyoutWasOpenAtPointerDown: false);
        Assert.True(viewModel.IsToolFlyoutOpen);
        viewModel.SelectToolFromToolbar(first.Id, flyoutWasOpenAtPointerDown: true);
        Assert.False(viewModel.IsToolFlyoutOpen);
    }

    [Fact]
    public void LegacyPenPressureSettingsMigrateIntoEraserAndPanoramaSensitivityPersists()
    {
        using var temp = new TemporaryDirectory();
        var workspace = Path.Combine(temp.Path, "workspace");
        var store = new WorkspaceStore(workspace);
        var shelf = new ToolShelf();
        var pen = shelf.Tools.First(tool => tool.Kind == DrawingToolKind.Pen);
        pen.PressureEraseEnabled = true;
        pen.PressureEraseThresholdPercent = 66;
        pen.PressureEraseDwellMilliseconds = 230;
        store.SaveSettings(new WorkspaceSettings { Version = 2, ToolShelfJson = shelf.ToJson() });
        var preferencesPath = Path.Combine(temp.Path, "preferences.json");

        var viewModel = new MainViewModel(workspace, new PreferencesStore(preferencesPath));
        Assert.True(viewModel.PressureEraserTool.PressureEraseEnabled);
        Assert.Equal(66, viewModel.PressureEraserTool.PressureEraseThresholdPercent);
        Assert.Equal(230, viewModel.PressureEraserTool.PressureEraseDwellMilliseconds);
        viewModel.PanoramaSensitivity = 2.25;
        viewModel.SaveAll();

        var reloaded = new MainViewModel(workspace, new PreferencesStore(preferencesPath));
        Assert.Equal(2.25, reloaded.PanoramaSensitivity, 3);
        Assert.Equal(3, new WorkspaceStore(workspace).LoadSettings().Version);
    }

    [Fact]
    public void DeleteNotebook_RemovesNestedPagesAndAssetsAndSurvivesRestart()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var vm = new MainViewModel(root, preferences);
        var keptId = vm.ActiveWorkspace.Id;
        var keptDocument = vm.PrimaryDocument!;
        vm.AddNotebook("Delete me");
        var deletedId = vm.SelectedFolderId!;
        vm.AddPage("Direct page", vm.LastPageAppearance);
        var deletedDocument = vm.PrimaryDocument!;
        var directory = Path.Combine(root, vm.ActiveWorkspace.Title);
        vm.Store.WriteAsset(deletedId, deletedDocument.PageId, ".bin", new byte[] { 1, 2, 3 });
        vm.AddChildSection(vm.ActiveWorkspace.Sections[0].Id, "Nested");
        vm.AddPage("Nested page", new PageAppearance());
        vm.ToggleSplitViewCommand.Execute(null);

        Assert.True(vm.DeleteNotebook(deletedId));
        vm.SaveDocument(deletedDocument); // A late canvas notification cannot resurrect deleted data.
        vm.SaveAll();

        Assert.False(Directory.Exists(directory));
        Assert.Equal(keptId, vm.ActiveWorkspace.Id);
        Assert.DoesNotContain(vm.Library.Notebooks, book => book.Id == deletedId);
        Assert.True(vm.PrimaryDocument?.NotebookId != deletedId);
        Assert.True(vm.SecondaryDocument?.NotebookId != deletedId);
        Assert.True(File.Exists(vm.Store.GetPageDocumentPath(keptId, keptDocument.PageId)));
        var restored = new MainViewModel(root, preferences);
        Assert.Equal(keptId, Assert.Single(restored.Library.Notebooks).Id);
        Assert.False(Directory.Exists(directory));
    }

    [Fact]
    public void DeleteInactiveNotebook_PreservesFocusedPageAndOtherSplitSlot()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var deletedId = vm.ActiveWorkspace.Id;
        vm.ToggleSplitViewCommand.Execute(null);
        vm.FocusCanvas(CanvasSlot.Right);
        vm.AddNotebook("Keep me");
        vm.AddPage("Keep page", vm.LastPageAppearance);
        var keptDocument = vm.SecondaryDocument;

        Assert.True(vm.DeleteNotebook(deletedId));

        Assert.Same(keptDocument, vm.SecondaryDocument);
        Assert.Same(keptDocument, vm.FocusedDocument);
        Assert.Null(vm.PrimaryDocument);
        Assert.Equal(keptDocument!.NotebookId, vm.ActiveWorkspace.Id);
        vm.SaveAll();
        Assert.False(Directory.Exists(Path.Combine(vm.WorkspaceRoot, "notebooks", deletedId)));
    }

    [Fact]
    public void DeleteLastFolderLeavesEmptyLibraryAcrossRestart()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var vm = new MainViewModel(root, preferences);
        var deletedId = vm.ActiveWorkspace.Id;

        Assert.True(vm.DeleteNotebook(deletedId));
        vm.SaveAll();

        Assert.Empty(vm.Library.Notebooks);
        Assert.Null(vm.FocusedDocument);
        Assert.False(vm.CanAddPage);
        Assert.False(vm.DeleteNotebook("missing"));
        var reopened = new MainViewModel(root, preferences);
        Assert.Empty(reopened.Library.Notebooks);
        reopened.AddNotebook("New folder");
        Assert.Empty(Assert.Single(reopened.Library.Notebooks).Sections);
        Assert.False(File.Exists(NativeSyncStorage.EmptyLibraryMarker(root)));
        reopened.AddPage("First page", reopened.LastPageAppearance);
        Assert.NotNull(reopened.FocusedDocument);
    }

    [Fact]
    public void RenameInactiveNotebook_PersistsWithoutChangingFocus()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var vm = new MainViewModel(root, preferences);
        var renamedId = vm.ActiveWorkspace.Id;
        vm.AddNotebook("Focused");
        vm.AddPage("Focused page", vm.LastPageAppearance);
        var focusedId = vm.ActiveWorkspace.Id;

        Assert.True(vm.RenameNotebook(renamedId, "  Renamed  "));
        Assert.False(vm.RenameNotebook(renamedId, "  "));
        Assert.Equal(focusedId, vm.ActiveWorkspace.Id);
        Assert.Equal("Renamed", new WorkspaceStore(root).LoadLibrary().Notebooks.Single(book => book.Id == renamedId).Title);
    }

    [Fact]
    public void LastSuccessfulTemplateSurvivesPageEditsNotebookAndWorkspaceSwitchAndRestart()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var vm = new MainViewModel(root, preferences);
        vm.DefaultPageBackground = CanvasBackgroundFormat.RuledTwoColumnNarrow;
        var page = vm.AddPage("one-off", new PageAppearance { Background = CanvasBackgroundFormat.DotsWide })!;
        vm.SetBackgroundFormat(CanvasBackgroundFormat.Blank);
        Assert.Equal(CanvasBackgroundFormat.Blank, page.Appearance.Background);
        Assert.Equal(CanvasBackgroundFormat.DotsWide, vm.LastPageAppearance.Background);
        var previous = vm.FocusedDocument;
        vm.AddNotebook("another");
        Assert.Same(previous, vm.FocusedDocument);
        vm.AddPage("Next page", vm.LastPageAppearance);
        Assert.Equal(CanvasBackgroundFormat.DotsWide, vm.ActivePageAppearance.Background);
        vm.SwitchWorkspace(Path.Combine(temp.Path, "other"));
        Assert.Equal(CanvasBackgroundFormat.DotsWide, vm.LastPageAppearance.Background);
        vm.SaveAll();
        var restored = new MainViewModel(root, preferences);
        restored.AddPageCommand.Execute(null);
        Assert.Equal(CanvasBackgroundFormat.DotsWide, restored.ActivePageAppearance.Background);
        Assert.Equal(CanvasBackgroundFormat.Blank, restored.Library.Notebooks[0].FindPage(page.Id, out _)!.Appearance.Background);
        restored.SaveAll();
    }

    [Fact]
    public void GlobalTheme_CoversBothSplitSlotsExistingPagesNewPagesAndRestartWithoutRewritingNotes()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var vm = new MainViewModel(root, preferences);
        var first = vm.ActiveWorkspace.SelectedPage()!;
        vm.ToggleSplitViewCommand.Execute(null);
        vm.AddPage("second", new PageAppearance { PageColor = "#302A21" });
        var secondId = vm.FocusedDocument!.PageId;
        var before = FolderLibraryFixture.State(vm.Store.RootDirectory);
        vm.TogglePageTheme();
        Assert.False(vm.IsDarkPageBackground);
        Assert.Equal(PageTheme.Light, vm.PrimaryPageAppearance.Theme);
        Assert.Equal(PageTheme.Light, vm.SecondaryPageAppearance.Theme);
        Assert.Equal("#F3E9D2", vm.ActivePageAppearance.PageColor);
        Assert.Equal(before, FolderLibraryFixture.State(vm.Store.RootDirectory));
        Assert.Equal(PageTheme.Dark, first.Appearance.Theme);
        vm.NavigateToPage(vm.ActiveWorkspace.Id, first.Id);
        Assert.Equal(PageTheme.Light, vm.ActivePageAppearance.Theme);
        vm.SaveAll();
        var restored = new MainViewModel(root, preferences);
        restored.NavigateToPage(restored.ActiveWorkspace.Id, secondId);
        Assert.Equal(PageTheme.Light, restored.ActivePageAppearance.Theme);
        restored.AddPageCommand.Execute(null);
        Assert.Equal(PageTheme.Light, restored.ActivePageAppearance.Theme);
        restored.TogglePageTheme();
        Assert.Equal(PageTheme.Dark, restored.ActivePageAppearance.Theme);
        Assert.Equal("#302A21", restored.ActivePageAppearance.PageColor);
        restored.SaveAll();
    }

    [Fact]
    public void NavigateToLink_FollowsMovedPageAndOpensEmptyFolder()
    {
        using var temp = new TemporaryDirectory();
        var vm = new MainViewModel(Path.Combine(temp.Path, "workspace"), new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var book = vm.ActiveWorkspace;
        var pageId = book.SelectedPageId;
        var oldSectionId = book.SelectedPageSectionId;
        vm.AddFolder("Destination", book.Id);
        var destinationId = vm.SelectedFolderId!;
        vm.AddFolder("Empty", book.Id);
        var emptyId = vm.SelectedFolderId!;
        Assert.True(vm.MovePage(oldSectionId, pageId, destinationId));

        var historicalLink = MojianLink.Parse($"mojian://notebook/{book.Id}/section/{oldSectionId}/page/{pageId}")!;
        Assert.True(vm.NavigateToLink(historicalLink));
        Assert.Equal(destinationId, vm.ActiveWorkspace.SelectedPageSectionId);
        Assert.Equal(pageId, vm.FocusedDocument!.PageId);

        Assert.False(vm.NavigateToLink(new MojianLink(book.Id, emptyId, "missing")));
        Assert.Equal(pageId, vm.FocusedDocument!.PageId);
        Assert.True(vm.NavigateToLink(new MojianLink(book.Id, emptyId)));
        Assert.Equal(emptyId, vm.SelectedFolderId);
        Assert.Equal(pageId, vm.FocusedDocument!.PageId);
    }

    [Fact]
    public void DisplayPageGrowth_PersistsGeometryWithoutPersistingTheThemeOverride()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var vm = new MainViewModel(root, new PreferencesStore(Path.Combine(temp.Path, "preferences.json")));
        var page = vm.ActiveWorkspace.SelectedPage()!;
        vm.TogglePageTheme();
        var display = vm.PrimaryPageAppearance;
        display.SheetCount = 7;
        display.InfiniteWidth *= 2;
        display.InfiniteHeight *= 3;
        vm.UpdatePageExtent(vm.PrimaryDocument, display);
        vm.SavePageMetadata();
        var saved = new WorkspaceStore(root).LoadLibrary().ActiveNotebook.SelectedPage()!.Appearance;
        Assert.Equal(7, saved.SheetCount);
        Assert.Equal(display.InfiniteWidth, saved.InfiniteWidth);
        Assert.Equal(display.InfiniteHeight, saved.InfiniteHeight);
        Assert.Equal(PageTheme.Dark, saved.Theme);
        Assert.Equal(page.Appearance.Background, saved.Background);
        vm.SaveAll();
    }

    [Fact]
    public void PrintChoices_RestoreAcrossRestartAndIgnoreDocumentSpecificImageIds()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        var vm = new MainViewModel(root, preferences);
        vm.RememberPrintOptions(new ExportOptions(Scope: ExportScope.Notebook, Paper: ExportPaper.A3,
            Landscape: true, MarginMm: 12, TrimTrailingBlank: false, PageRange: "2-3", Printing: true,
            InvertedImageIds: new HashSet<string> { "old-image" }, HideBackgroundFormat: true));
        var restored = new MainViewModel(root, preferences).LastPrintOptions;
        Assert.Equal(ExportScope.Notebook, restored.Scope);
        Assert.Equal(ExportPaper.A3, restored.Paper);
        Assert.True(restored.Landscape);
        Assert.Equal(0, restored.MarginMm);
        Assert.False(restored.TrimTrailingBlank);
        Assert.Equal("2-3", restored.PageRange);
        Assert.True(restored.HideBackgroundFormat);
        Assert.Null(restored.InvertedImageIds);
        Assert.True(restored.Printing);
    }

    [Fact]
    public void LegacyPrintGuidesMigrateAndExplicitOptInSurvivesRestart()
    {
        using var temp = new TemporaryDirectory();
        var root = Path.Combine(temp.Path, "workspace");
        var preferences = new PreferencesStore(Path.Combine(temp.Path, "preferences.json"));
        preferences.Save(new AppPreferences { LastPrintOptions = new PrintPreferences(
            Scope: ExportScope.Notebook, Paper: ExportPaper.A3, Landscape: true,
            PageRange: "2-3", HideBackgroundFormat: false) });
        var model = new MainViewModel(root, preferences);
        var migrated = model.LastPrintOptions;
        Assert.True(migrated.HideBackgroundFormat);
        Assert.Equal(ExportScope.Notebook, migrated.Scope);
        Assert.Equal(ExportPaper.A3, migrated.Paper);
        Assert.True(migrated.Landscape);
        Assert.Equal("2-3", migrated.PageRange);
        model.RememberPrintOptions(migrated with { HideBackgroundFormat = false });
        Assert.False(new MainViewModel(root, preferences).LastPrintOptions.HideBackgroundFormat);
    }

    private sealed class TemporaryDirectory : IDisposable
    {
        public string Path { get; } = System.IO.Path.Combine(System.IO.Path.GetTempPath(), ".agents", "mojian-win-tests", Guid.NewGuid().ToString("N"));

        public TemporaryDirectory() => Directory.CreateDirectory(Path);

        public void Dispose()
        {
            if (Directory.Exists(Path)) Directory.Delete(Path, recursive: true);
        }
    }
}
