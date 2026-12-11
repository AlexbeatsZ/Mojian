using System.Collections.ObjectModel;
using System.IO;
using System.Windows.Input;
using Notein_win.Models;
using Notein_win.Services;

namespace Notein_win.ViewModels;

public enum CanvasSlot { Left, Right }

public sealed partial class MainViewModel : ObservableObject
{
    public const double MinimumPanoramaSensitivity = 0.25d;
    public const double MaximumPanoramaSensitivity = 3d;
    public const int MinimumUndoDoubleTapIntervalMillis = 150;
    public const int MaximumUndoDoubleTapIntervalMillis = 800;

    private readonly PreferencesStore _preferencesStore;
    private readonly PageSaveQueue _pageSaves = new();
    private readonly StrokePointSnapshotCache _strokePointSnapshots = new();
    private readonly WorkspaceUiMutationGate _workspaceUiGate = new();
    private AppPreferences _preferences;
    private WorkspaceStore _store;
    private WorkspaceSettings _settings;
    private NotebookLibrary _library;
    private ToolShelf _toolShelf;
    private FullPageToolbarConfig _fullPageConfig;

    private PageDocument? _primaryDocument;
    private PageDocument? _secondaryDocument;
    private PageAppearance _activePageAppearance = new();
    private CanvasSlot _focusedSlot = CanvasSlot.Left;
    private RibbonTab _activeRibbonTab = RibbonTab.Draw;
    private bool _isFullPageMode;
    private bool _isFullPageSectionPaneOpen;
    private bool _isFullPagePagePaneOpen;
    private bool _isSplitView;
    private bool _isFloatingToolbarVisible = true;
    private bool _isToolFlyoutOpen;
    private bool _singleFingerPanEnabled;
    private bool _insertSpaceModeEnabled;
    private bool _readingViewEnabled;
    private SpringLoadedToolKind? _springLoadedToolKind;
    private ToolPreset? _springLoadedEraserTool;
    private bool _springLoadedRestorePan;
    private bool _springLoadedRestoreInsertSpace;
    private CanvasTagKind? _pendingTagKind;
    private bool _isBackstageOpen;
    private string _backstageTab = "Info";
    private string _searchQuery = string.Empty;
    private string _saveStateText = "已保存";

    public ObservableCollection<INotebookTreeRow> NotebookTreeRows { get; } = new();
    public ObservableCollection<PagePaneRow> PagePaneRows { get; } = new();
    public ObservableCollection<ToolPreset> Tools { get; } = new();
    public ObservableCollection<ToolPreset> LassoTools { get; } = new();
    public ObservableCollection<ToolPreset> EraserTools { get; } = new();
    public ObservableCollection<ToolPreset> HighlighterTools { get; } = new();
    public ObservableCollection<ToolPreset> PenTools { get; } = new();
    public ObservableCollection<ToolPreset> ShapeTools { get; } = new();
    public ToolPreset ShapeSettings => _toolShelf.Tools.First(t => t.Id == "shape-default");
    public bool SelectedToolIsShape => SelectedTool.Kind == DrawingToolKind.Shape;
    public IReadOnlyList<ShapeKind> ShapeKinds => Enum.GetValues<ShapeKind>();
    public ObservableCollection<SearchResult> SearchResults { get; } = new();
    public ObservableCollection<FullPageToolDescriptor> FullPageToolbarItems { get; } = new();
    public ObservableCollection<FullPageToolDescriptor> FullPageToolbarAvailableItems { get; } = new();
    public ObservableCollection<ShortcutActionGroup> ShortcutGroups { get; } = new();

    public NotebookLibrary Library => _library;
    public NotebookWorkspace ActiveWorkspace => _library.ActiveNotebook;
    public NotebookWorkspace? NotebookForSection(string sectionId) => _library.FindNotebookForSection(sectionId);
    public WorkspaceStore Store => _store;
    public string WorkspaceRoot => _store.RootDirectory;
    public ToolShelf ToolShelf => _toolShelf;
    public FullPageToolbarConfig FullPageConfig => _fullPageConfig;
    public ToolPreset SelectedTool => _springLoadedEraserTool ?? _toolShelf.Selected;
    public bool IsSpringLoadedEraserActive => _springLoadedEraserTool != null;
    public ToolPreset PressureEraserTool =>
        _toolShelf.Tools.FirstOrDefault(tool =>
            tool.Kind == DrawingToolKind.Eraser &&
            tool.Id == _settings.PressureEraserToolId) ??
        _toolShelf.Tools.First(tool => tool.Kind == DrawingToolKind.Eraser);
    public bool SelectedToolIsInk => SelectedTool.Kind is DrawingToolKind.Pen or DrawingToolKind.Highlighter;
    public bool SelectedToolIsPen => SelectedTool.Kind == DrawingToolKind.Pen;
    public bool SelectedToolIsHighlighter => SelectedTool.Kind == DrawingToolKind.Highlighter;
    public bool SelectedToolIsEraser => SelectedTool.Kind == DrawingToolKind.Eraser;
    public bool SelectedToolIsLasso => SelectedTool.Kind == DrawingToolKind.Lasso;
    public bool SelectedLassoIsFreeform => SelectedToolIsLasso && SelectedTool.LassoShape == LassoShape.Freeform;
    public bool SelectedLassoIsRectangle => SelectedToolIsLasso && SelectedTool.LassoShape == LassoShape.Rectangle;
    public PageAppearance LastPageAppearance
    {
        get
        {
            var appearance = DisplayAppearance(_preferences.LastPageTemplate ?? _settings.LastPageAppearance);
            appearance.SheetCount = 1;
            return appearance;
        }
    }
    public IReadOnlyList<KeyValuePair<CanvasBackgroundFormat, string>> BackgroundChoices { get; } =
        Enum.GetValues<CanvasBackgroundFormat>().Select(value => KeyValuePair.Create(value, value.GetLabel())).ToArray();
    public CanvasBackgroundFormat DefaultPageBackground
    {
        get => _preferences.DefaultPageBackground ?? _settings.LastPageAppearance.Background;
        set
        {
            if (!Enum.IsDefined(value) || DefaultPageBackground == value) return;
            _preferences.DefaultPageBackground = value;
            _settings.LastPageAppearance.Background = value;
            (_preferences.LastPageTemplate ??= _settings.LastPageAppearance.Clone()).Background = value;
            SaveSettings();
            _preferencesStore.Save(_preferences);
            OnPropertyChanged();
            OnPropertyChanged(nameof(DefaultPageBackgroundLabel));
        }
    }
    public string DefaultPageBackgroundLabel => DefaultPageBackground.GetLabel();
    public ExportOptions LastPrintOptions => (_preferences.LastPrintOptions ?? new()).Restore();
    public void RememberPrintOptions(ExportOptions options)
    {
        _preferences.LastPrintOptions = PrintPreferences.From(options);
        _preferencesStore.Save(_preferences);
    }
    public PageAppearance DisplayAppearance(PageAppearance appearance) =>
        PageThemeAppearance.Apply(appearance, _preferences.PageTheme ?? PageTheme.Dark);

    public PageDocument? PrimaryDocument
    {
        get => _primaryDocument;
        private set
        {
            RestoreLocalViewport(value);
            if (!SetField(ref _primaryDocument, value)) return;
            OnPropertyChanged(nameof(PrimaryPageAppearance));
            OnPropertyChanged(nameof(PrimaryPageTitle));
        }
    }

    public PageDocument? SecondaryDocument
    {
        get => _secondaryDocument;
        private set
        {
            RestoreLocalViewport(value);
            if (!SetField(ref _secondaryDocument, value)) return;
            OnPropertyChanged(nameof(SecondaryPageAppearance));
            OnPropertyChanged(nameof(SecondaryPageTitle));
        }
    }

    public PageDocument? FocusedDocument => FocusedSlot == CanvasSlot.Right ? SecondaryDocument : PrimaryDocument;
    public PageAppearance PrimaryPageAppearance => AppearanceForDocument(PrimaryDocument);
    public PageAppearance SecondaryPageAppearance => AppearanceForDocument(SecondaryDocument);
    public string PrimaryPageTitle => TitleForDocument(PrimaryDocument);
    public string SecondaryPageTitle => TitleForDocument(SecondaryDocument);

    public PageAppearance ActivePageAppearance
    {
        get => _activePageAppearance;
        private set => SetField(ref _activePageAppearance, value);
    }

    public bool IsPageTitleHidden => !ActivePageAppearance.ShowTitle;
    public bool IsDarkPageBackground => _preferences.PageTheme == PageTheme.Dark;
    public string PageThemeButtonText => IsDarkPageBackground ? "开启" : "关闭";

    public CanvasSlot FocusedSlot
    {
        get => _focusedSlot;
        private set
        {
            if (SetField(ref _focusedSlot, value))
            {
                OnPropertyChanged(nameof(IsLeftCanvasFocused));
                OnPropertyChanged(nameof(IsRightCanvasFocused));
                OnPropertyChanged(nameof(FocusedDocument));
            }
        }
    }

    public bool IsLeftCanvasFocused => FocusedSlot == CanvasSlot.Left;
    public bool IsRightCanvasFocused => FocusedSlot == CanvasSlot.Right;

    public string ActiveNotebookTitle => ActiveWorkspace.Title;
    public string ActiveSectionTitle => ActiveWorkspace.SelectedSection()?.Title ?? "笔记本根目录";
    public string ActivePageTitle
    {
        get => ActiveWorkspace.SelectedPage()?.Title ?? "未选择页面";
        set
        {
            var page = ActiveWorkspace.SelectedPage();
            var normalized = value?.Trim();
            if (page == null || string.IsNullOrWhiteSpace(normalized) || page.Title == normalized) return;
            page.Title = normalized;
            page.UpdatedAt = DateTime.UtcNow;
            SaveLibrary();
            RefreshNavigation();
            OnPropertyChanged();
        }
    }

    public string BreadcrumbText => string.Join("  /  ", ActiveWorkspace.Breadcrumb().Select(section => section.Title));
    public string SaveStateText
    {
        get => _saveStateText;
        private set { if (SetField(ref _saveStateText, value)) OnPropertyChanged(nameof(HasSaveError)); }
    }
    public bool HasSaveError => SaveStateText.StartsWith("保存失败", StringComparison.Ordinal) || SaveStateText.StartsWith("删除失败", StringComparison.Ordinal);
    private bool _nativeSyncRecoveryRequired;
    private bool _structureRecoveryRequired;
    internal bool StructureRecoveryRequired => _structureRecoveryRequired || WorkspaceFolderMutation.RecoveryRequired(_store.RootDirectory);
    public bool NativeSyncRecoveryRequired { get => _nativeSyncRecoveryRequired; private set => SetField(ref _nativeSyncRecoveryRequired, value); }
    private bool HasPendingContentChanges => PrimaryDocument?.HasPendingContentChanges == true || SecondaryDocument?.HasPendingContentChanges == true;
    public bool CanApplyNativeSync => !StructureRecoveryRequired && !NativeSyncRecoveryRequired && !HasPendingContentChanges && _pageSaves.IsIdle && !_pageSaves.HasFailures && !HasSaveError && SaveStateText != "正在保存…";
    public bool TryApplyNativeSync(Action apply, Func<bool> editorIdle) => _workspaceUiGate.TryRun(
        () => CanApplyNativeSync && editorIdle(),
        () =>
        {
            try
            {
                using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
                lock (WorkspaceFileGate.ForRoot(_store.RootDirectory))
                {
                    apply();
                    if (!RefreshSharedWorkspace(force: true)) throw new IOException("接收内容尚未完整重新加载，编辑保持锁定。");
                }
            }
            catch { NativeSyncRecoveryRequired = true; throw; }
        });
    public bool TryRecoverNativeSync(Action recover) => _workspaceUiGate.TryRun(() => NativeSyncRecoveryRequired, () =>
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
        lock (WorkspaceFileGate.ForRoot(_store.RootDirectory))
        {
            recover();
            if (!RefreshSharedWorkspace(force: true)) throw new IOException("本地接收尚未完整重新加载，编辑保持锁定。");
            _structureRecoveryRequired = false;
            NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).SetRecoveryReloadPending(false);
            NativeSyncRecoveryRequired = false;
        }
    });
    internal bool TryRecoverFolderStructure()
    {
        LockIfStructureRecoveryRequired();
        return _workspaceUiGate.TryRun(() => _structureRecoveryRequired, () =>
        {
            var epoch = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory);
            using var mutation = epoch.BeginMutation();
            lock (WorkspaceFileGate.ForRoot(_store.RootDirectory))
            {
                _store.RecoverFolderStructure();
                // Incoming recovery owns the editor lock and reload when both journals are pending.
                if (File.Exists(Path.Combine(_store.RootDirectory, ".mojian-sync", "incoming.json")))
                {
                    _structureRecoveryRequired = false;
                    return;
                }
                if (!RefreshSharedWorkspace(force: true)) throw new IOException("笔记目录尚未完整重新加载，编辑保持锁定。");
                _structureRecoveryRequired = false;
                epoch.SetRecoveryReloadPending(false);
                NativeSyncRecoveryRequired = false;
            }
        });
    }
    private void LockIfStructureRecoveryRequired()
    {
        if (!StructureRecoveryRequired) return;
        _structureRecoveryRequired = true;
        NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).SetRecoveryReloadPending(true);
        NativeSyncRecoveryRequired = true;
    }
    private void RequireRecoveredWorkspace()
    {
        LockIfStructureRecoveryRequired();
        if (NativeSyncRecoveryRequired) throw new IOException("笔记库尚未完整恢复，已暂停编辑和保存。");
    }
    public event Action? LocalSaveCompleted;
    private string _nativeSyncStatus = "原生同步未启用";
    public string NativeSyncStatus { get => _nativeSyncStatus; set => SetField(ref _nativeSyncStatus, value); }
    public bool HasActivePage => FocusedDocument != null;

    public bool IsSectionPaneVisible
    {
        get => _settings.SectionPaneVisible;
        set
        {
            if (_settings.SectionPaneVisible == value) return;
            _settings.SectionPaneVisible = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(IsSectionPaneOpen));
            SaveSettings();
        }
    }

    public bool IsSectionPaneOpen
    {
        get => IsFullPageMode ? _isFullPageSectionPaneOpen : IsSectionPaneVisible;
        set
        {
            if (!IsFullPageMode)
            {
                IsSectionPaneVisible = value;
                return;
            }

            SetField(ref _isFullPageSectionPaneOpen, value);
        }
    }

    public bool IsPagePaneVisible
    {
        get => _settings.PagePaneVisible;
        set
        {
            if (_settings.PagePaneVisible == value) return;
            _settings.PagePaneVisible = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(IsPagePaneOpen));
            SaveSettings();
        }
    }

    public bool IsPagePaneOpen
    {
        get => IsFullPageMode ? _isFullPagePagePaneOpen : IsPagePaneVisible;
        set
        {
            if (!IsFullPageMode)
            {
                IsPagePaneVisible = value;
                return;
            }

            SetField(ref _isFullPagePagePaneOpen, value);
        }
    }

    public bool ZoomLocked
    {
        get => _settings.ZoomLocked;
        set
        {
            if (_settings.ZoomLocked == value) return;
            _settings.ZoomLocked = value;
            OnPropertyChanged();
            SaveSettings();
        }
    }

    public bool PredictionEnabled
    {
        get => _settings.PredictionEnabled;
        set
        {
            if (_settings.PredictionEnabled == value) return;
            _settings.PredictionEnabled = value;
            OnPropertyChanged();
            SaveSettings();
        }
    }

    /// <summary>Window for the second undo-shortcut press that turns it into redo (device-local).</summary>
    public int UndoDoubleTapIntervalMillis
    {
        get => Math.Clamp(_settings.UndoDoubleTapIntervalMillis, MinimumUndoDoubleTapIntervalMillis, MaximumUndoDoubleTapIntervalMillis);
        set
        {
            var normalized = Math.Clamp(value, MinimumUndoDoubleTapIntervalMillis, MaximumUndoDoubleTapIntervalMillis);
            if (_settings.UndoDoubleTapIntervalMillis == normalized) return;
            _settings.UndoDoubleTapIntervalMillis = normalized;
            OnPropertyChanged();
            SaveSettings();
        }
    }

    /// <summary>Two quick presses of the undo shortcut (e.g. a tablet express key) redo (device-local).</summary>
    public bool UndoDoubleTapRedoEnabled
    {
        get => _settings.UndoDoubleTapRedoEnabled;
        set
        {
            if (_settings.UndoDoubleTapRedoEnabled == value) return;
            _settings.UndoDoubleTapRedoEnabled = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(UndoDoubleTapRedoButtonText));
            SaveSettings();
        }
    }

    /// <summary>Desktop two-finger touch pan direction: camera (down shows lower content) vs page (down shows upper content). Pen Hand/middle drag always moves the page.</summary>
    public bool TwoFingerPanFollowsCamera
    {
        get => _settings.TwoFingerPanFollowsCamera;
        set
        {
            if (_settings.TwoFingerPanFollowsCamera == value) return;
            _settings.TwoFingerPanFollowsCamera = value;
            OnPropertyChanged();
            OnPropertyChanged(nameof(TwoFingerPanDirectionButtonText));
            SaveSettings();
        }
    }

    public ImageImportDisplayMode ImageDisplayMode
    {
        get => _settings.ImageDisplayMode;
        set
        {
            if (_settings.ImageDisplayMode == value) return;
            _settings.ImageDisplayMode = value;
            OnPropertyChanged();
            SaveSettings();
        }
    }

    public ImageImportDisplayMode PdfDisplayMode
    {
        get => _settings.PdfDisplayMode;
        set
        {
            if (_settings.PdfDisplayMode == value) return;
            _settings.PdfDisplayMode = value;
            OnPropertyChanged();
            SaveSettings();
        }
    }

    public PagePaneMode PagePaneMode
    {
        get => _settings.PagePaneMode;
        set
        {
            if (_settings.PagePaneMode == value) return;
            SaveFocusedDocument();
            _settings.PagePaneMode = value;
            ActiveWorkspace.SelectFirstPage(value);
            LoadSelectedIntoFocusedSlot();
            OnPropertyChanged();
            OnPropertyChanged(nameof(PagePaneModeButtonText));
            SaveSettings();
            SaveLibrary();
            RefreshNavigation();
        }
    }

    public string PredictionButtonText => PredictionEnabled ? "开启" : "关闭";
    public string UndoDoubleTapRedoButtonText => UndoDoubleTapRedoEnabled ? "开启" : "关闭";
    public string TwoFingerPanDirectionButtonText => TwoFingerPanFollowsCamera ? "操作镜头" : "操作页面";
    public string PagePaneModeButtonText => PagePaneMode == PagePaneMode.CurrentSection ? "本层" : "递归";
    public string ImageDisplayModeButtonText => ImageDisplayMode switch
    {
        ImageImportDisplayMode.Invert => "自动反色",
        ImageImportDisplayMode.Original => "保持原图",
        _ => "导入时询问"
    };
    public string PdfDisplayModeButtonText => PdfDisplayMode switch
    {
        ImageImportDisplayMode.Invert => "自动反色",
        ImageImportDisplayMode.Original => "保持原图",
        _ => "导入时询问"
    };

    public ICommand TogglePredictionCommand => new RelayCommand(() =>
    {
        PredictionEnabled = !PredictionEnabled;
        OnPropertyChanged(nameof(PredictionButtonText));
    });

    public ICommand ToggleUndoDoubleTapRedoCommand => new RelayCommand(() => UndoDoubleTapRedoEnabled = !UndoDoubleTapRedoEnabled);
    public ICommand ToggleTwoFingerPanDirectionCommand => new RelayCommand(() => TwoFingerPanFollowsCamera = !TwoFingerPanFollowsCamera);

    public ICommand TogglePagePaneModeCommand => new RelayCommand(() =>
    {
        PagePaneMode = PagePaneMode == PagePaneMode.CurrentSection ? PagePaneMode.Recursive : PagePaneMode.CurrentSection;
        OnPropertyChanged(nameof(PagePaneModeButtonText));
    });

    public ICommand CycleImageDisplayModeCommand => new RelayCommand(() =>
    {
        ImageDisplayMode = (ImageImportDisplayMode)(((int)ImageDisplayMode + 1) % 3);
        OnPropertyChanged(nameof(ImageDisplayModeButtonText));
    });

    public ICommand CyclePdfDisplayModeCommand => new RelayCommand(() =>
    {
        PdfDisplayMode = (ImageImportDisplayMode)(((int)PdfDisplayMode + 1) % 3);
        OnPropertyChanged(nameof(PdfDisplayModeButtonText));
    });

    public bool CanAddPage => ActiveWorkspace.HasSelectedSection();

    public RibbonTab ActiveRibbonTab
    {
        get => _activeRibbonTab;
        set
        {
            if (!SetField(ref _activeRibbonTab, value)) return;
            OnPropertyChanged(nameof(IsHomeRibbonVisible));
            OnPropertyChanged(nameof(IsInsertRibbonVisible));
            OnPropertyChanged(nameof(IsDrawRibbonVisible));
            OnPropertyChanged(nameof(IsViewRibbonVisible));
        }
    }

    public bool IsHomeRibbonVisible => ActiveRibbonTab == RibbonTab.Home;
    public bool IsInsertRibbonVisible => ActiveRibbonTab == RibbonTab.Insert;
    public bool IsDrawRibbonVisible => ActiveRibbonTab == RibbonTab.Draw;
    public bool IsViewRibbonVisible => ActiveRibbonTab == RibbonTab.View;

    public bool IsFullPageMode
    {
        get => _isFullPageMode;
        set
        {
            if (!SetField(ref _isFullPageMode, value)) return;
            if (value)
            {
                _isFullPageSectionPaneOpen = false;
                _isFullPagePagePaneOpen = false;
            }
            OnPropertyChanged(nameof(IsNormalChromeVisible));
            OnPropertyChanged(nameof(IsSectionPaneOpen));
            OnPropertyChanged(nameof(IsPagePaneOpen));
        }
    }

    public bool IsNormalChromeVisible => !IsFullPageMode;

    public bool IsSplitView
    {
        get => _isSplitView;
        private set => SetField(ref _isSplitView, value);
    }

    public bool IsFloatingToolbarVisible { get => _isFloatingToolbarVisible; set => SetField(ref _isFloatingToolbarVisible, value); }
    public bool IsToolFlyoutOpen { get => _isToolFlyoutOpen; set => SetField(ref _isToolFlyoutOpen, value); }

    public bool SingleFingerPanEnabled
    {
        get => _singleFingerPanEnabled;
        set
        {
            if (!SetField(ref _singleFingerPanEnabled, value)) return;
            if (value)
            {
                InsertSpaceModeEnabled = false;
                ReadingViewEnabled = false;
            }
            RefreshTools();
        }
    }

    public bool InsertSpaceModeEnabled
    {
        get => _insertSpaceModeEnabled;
        set
        {
            if (!SetField(ref _insertSpaceModeEnabled, value)) return;
            if (value)
            {
                SingleFingerPanEnabled = false;
                ReadingViewEnabled = false;
            }
            RefreshTools();
        }
    }

    /// <summary>Reading view: finger, pen and left-mouse drags only pan, so no content can be selected.</summary>
    public bool ReadingViewEnabled
    {
        get => _readingViewEnabled;
        set
        {
            if (!SetField(ref _readingViewEnabled, value)) return;
            if (value)
            {
                CancelSpringLoadedTool();
                IsToolFlyoutOpen = false;
                SingleFingerPanEnabled = false;
                InsertSpaceModeEnabled = false;
            }
            RefreshTools();
        }
    }

    public double PanoramaSensitivity
    {
        get => Math.Clamp(_settings.PanoramaSensitivity, MinimumPanoramaSensitivity, MaximumPanoramaSensitivity);
        set
        {
            var normalized = Math.Clamp(value, MinimumPanoramaSensitivity, MaximumPanoramaSensitivity);
            if (Math.Abs(_settings.PanoramaSensitivity - normalized) < 0.0001d) return;
            _settings.PanoramaSensitivity = normalized;
            OnPropertyChanged();
            SaveSettings();
        }
    }

    public CanvasTagKind? PendingTagKind
    {
        get => _pendingTagKind;
        set
        {
            if (!SetField(ref _pendingTagKind, value)) return;
            // Placing a tag is a content edit; reading view would swallow the placement tap.
            if (value.HasValue) ReadingViewEnabled = false;
        }
    }
    public bool IsBackstageOpen
    {
        get => _isBackstageOpen;
        set
        {
            if (!SetField(ref _isBackstageOpen, value)) return;
            OnPropertyChanged(nameof(IsNotesDestination));
        }
    }
    public bool IsNotesDestination => !IsBackstageOpen;

    public string BackstageTab
    {
        get => _backstageTab;
        set
        {
            if (!SetField(ref _backstageTab, value)) return;
            OnPropertyChanged(nameof(IsBackstageInfo));
            OnPropertyChanged(nameof(IsBackstageNew));
            OnPropertyChanged(nameof(IsBackstageOpenPage));
            OnPropertyChanged(nameof(IsBackstageSaveCopy));
            OnPropertyChanged(nameof(IsBackstagePrint));
            OnPropertyChanged(nameof(IsBackstageShare));
            OnPropertyChanged(nameof(IsBackstageExport));
            OnPropertyChanged(nameof(IsBackstageToolbar));
            OnPropertyChanged(nameof(IsBackstageAccount));
            OnPropertyChanged(nameof(IsBackstageOptions));
            OnPropertyChanged(nameof(IsBackstageAppearance));
            OnPropertyChanged(nameof(IsBackstageShortcuts));
        }
    }

    public bool IsBackstageInfo => BackstageTab == "Info";
    public bool IsBackstageNew => BackstageTab == "New";
    public bool IsBackstageOpenPage => BackstageTab == "Open";
    public bool IsBackstageSaveCopy => BackstageTab == "SaveCopy";
    public bool IsBackstagePrint => BackstageTab == "Print";
    public bool IsBackstageShare => BackstageTab == "Share";
    public bool IsBackstageExport => BackstageTab == "Export";
    public bool IsBackstageToolbar => BackstageTab == "Toolbar";
    public bool IsBackstageAccount => BackstageTab == "Account";
    public bool IsBackstageAppearance => BackstageTab == "Appearance";
    public bool IsBackstageOptions => BackstageTab == "Options";
    public bool IsBackstageShortcuts => BackstageTab == "Shortcuts";

    public string SearchQuery
    {
        get => _searchQuery;
        set
        {
            if (!SetField(ref _searchQuery, value)) return;
            _ = RunSearchAsync(value);
            OnPropertyChanged(nameof(IsSearchOpen));
        }
    }

    public bool IsSearchOpen => SearchResults.Count > 0;

    public event Action? RequestUndo;
    public event Action? RequestRedo;
    public event Action? RequestClearPage;
    public event Action<float?>? RequestZoom;
    public event Action? RequestFitPageWidth;
    public event Action? RequestAppearanceRefresh;
    public event Action<Action, Action>? RequestRecordDocumentEdit;

    public ICommand ToggleSectionPaneCommand { get; }
    public ICommand TogglePagePaneCommand { get; }
    public ICommand ToggleFullPageCommand { get; }
    public ICommand ToggleFloatingToolbarCommand { get; }
    public ICommand ToggleSplitViewCommand { get; }
    public ICommand SelectNotebookCommand { get; }
    public ICommand ToggleNotebookExpandCommand { get; }
    public ICommand AddNotebookCommand { get; }
    public ICommand SelectSectionCommand { get; }
    public ICommand FocusNotebookRootCommand { get; }
    public ICommand AddSectionCommand { get; }
    public ICommand ToggleSectionExpandCommand { get; }
    public ICommand SelectPageCommand { get; }
    public ICommand AddPageCommand { get; }
    public ICommand SetPagePaneModeCommand { get; }
    public ICommand SelectRibbonTabCommand { get; }
    public ICommand SelectToolCommand { get; }
    public ICommand AddToolCommand { get; }
    public ICommand ArmTagPlacementCommand { get; }
    public ICommand SetBackgroundFormatCommand { get; }
    public ICommand TogglePageThemeCommand { get; }
    public ICommand SetPaperKindCommand { get; }
    public ICommand SetImageDisplayModeCommand { get; }
    public ICommand SetPdfDisplayModeCommand { get; }
    public ICommand ShowNotesCommand { get; }
    public ICommand OpenBackstageCommand { get; }
    public ICommand CloseBackstageCommand { get; }
    public ICommand SelectBackstageTabCommand { get; }
    public ICommand UndoCommand { get; }
    public ICommand RedoCommand { get; }
    public ICommand ClearPageCommand { get; }
    public ICommand ZoomCommand { get; }
    public ICommand FitPageWidthCommand { get; }
    public ICommand NavigateSearchResultCommand { get; }
    public ICommand ToggleFullPageToolCommand { get; }

    public MainViewModel() : this(null, null) { }

    public MainViewModel(string? workspaceRoot, PreferencesStore? preferencesStore)
    {
        _preferencesStore = preferencesStore ?? new PreferencesStore();
        _preferences = _preferencesStore.Load();
        var root = workspaceRoot ?? (string.IsNullOrWhiteSpace(_preferences.WorkspaceRoot) ? WorkspaceStore.DefaultRoot : _preferences.WorkspaceRoot);
        // WorkspaceStore creates its root; a remembered folder that disappeared must not come back as a sample.
        if (workspaceRoot == null && !string.IsNullOrWhiteSpace(_preferences.WorkspaceRoot) && !Directory.Exists(root))
            throw new WorkspaceLibraryMissingException(root, $"上次使用的笔记目录已不存在，已停止加载，不会在原路径新建笔记库：{root}");
        _store = new WorkspaceStore(root);
        _store.RecoverFolderStructure();
        RecoverNativeSyncBeforeOpen(_store.RootDirectory);
        RetireLegacyLayoutBeforeOpen(_store.RootDirectory);
        try { _library = _store.LoadLibrary(); }
        catch (WorkspaceLibraryMissingException) when (File.Exists(Path.Combine(_store.RootDirectory, ".mojian-sync", "state.json")) &&
                                                      NativeSyncConfiguration.Load(_store.RootDirectory).Enabled)
        {
            // Right after the v2 layout is retired the folder library has not arrived yet: receive it before opening.
            throw new FirstReceiveRequiredException(_store.RootDirectory);
        }
        _settings = _store.LoadSettings();
        _settings.Navigation?.Restore(_library, _settings.PagePaneMode);
        if (_preferences.PageTheme is not { } theme || !Enum.IsDefined(theme))
            _preferences.PageTheme = _library.ActiveNotebook.SelectedPage()?.Appearance.Theme ?? PageTheme.Dark;
        if (_preferences.DefaultPageBackground is not { } background || !Enum.IsDefined(background))
            _preferences.DefaultPageBackground = _settings.LastPageAppearance.Background;
        _preferences.LastPageTemplate ??= _settings.LastPageAppearance.Clone();
        _settings.ShortcutBindings ??= ShortcutActionCatalog.DefaultBindings();
        _toolShelf = ToolShelf.FromJson(_settings.ToolShelfJson) ?? new ToolShelf();
        var settingsMigrated = MigrateWorkspaceSettings();
        _fullPageConfig = new FullPageToolbarConfig(_settings.QuickToolbarIds);
        if (settingsMigrated) SaveSettings();
        _preferences.WorkspaceRoot = _store.RootDirectory;
        _preferencesStore.Save(_preferences);

        ToggleSectionPaneCommand = new RelayCommand(() => IsSectionPaneOpen = !IsSectionPaneOpen);
        TogglePagePaneCommand = new RelayCommand(() => IsPagePaneOpen = !IsPagePaneOpen);
        ToggleFullPageCommand = new RelayCommand(() => IsFullPageMode = !IsFullPageMode);
        ToggleFloatingToolbarCommand = new RelayCommand(() => IsFloatingToolbarVisible = !IsFloatingToolbarVisible);
        ToggleSplitViewCommand = new RelayCommand(ToggleSplitView);
        SelectNotebookCommand = new RelayCommand<string>(SelectNotebook);
        ToggleNotebookExpandCommand = new RelayCommand<string>(ToggleNotebookExpanded);
        AddNotebookCommand = new RelayCommand(() => AddNotebook("新笔记本"));
        SelectSectionCommand = new RelayCommand<string>(SelectSection);
        FocusNotebookRootCommand = new RelayCommand(FocusNotebookRoot);
        AddSectionCommand = new RelayCommand(() => AddSection("新分区"));
        ToggleSectionExpandCommand = new RelayCommand<string>(ToggleSectionExpanded);
        SelectPageCommand = new RelayCommand<PagePaneRow>(SelectPage);
        AddPageCommand = new RelayCommand(() => AddPage("无标题页", LastPageAppearance), () => CanAddPage);
        SetPagePaneModeCommand = new RelayCommand<PagePaneMode>(mode => PagePaneMode = mode);
        SelectRibbonTabCommand = new RelayCommand<RibbonTab>(SelectRibbonTab);
        SelectToolCommand = new RelayCommand<string>(SelectTool);
        AddToolCommand = new RelayCommand<DrawingToolKind>(AddTool);
        ArmTagPlacementCommand = new RelayCommand<CanvasTagKind>(kind => PendingTagKind = kind);
        SetBackgroundFormatCommand = new RelayCommand<CanvasBackgroundFormat>(SetBackgroundFormat);
        TogglePageThemeCommand = new RelayCommand(TogglePageTheme);
        SetPaperKindCommand = new RelayCommand<PaperKind>(SetPaperKind);
        SetImageDisplayModeCommand = new RelayCommand<ImageImportDisplayMode>(mode => ImageDisplayMode = mode);
        SetPdfDisplayModeCommand = new RelayCommand<ImageImportDisplayMode>(mode => PdfDisplayMode = mode);
        ShowNotesCommand = new RelayCommand(() =>
        {
            if (IsBackstageOpen) IsBackstageOpen = false;
            else ToggleSectionPaneCommand.Execute(null);
        });
        OpenBackstageCommand = new RelayCommand(() => IsBackstageOpen = true);
        CloseBackstageCommand = new RelayCommand(() => IsBackstageOpen = false);
        SelectBackstageTabCommand = new RelayCommand<string>(tab => BackstageTab = tab ?? "Info");
        UndoCommand = new RelayCommand(() => RequestUndo?.Invoke(), () => HasActivePage);
        RedoCommand = new RelayCommand(() => RequestRedo?.Invoke(), () => HasActivePage);
        ClearPageCommand = new RelayCommand(() => RequestClearPage?.Invoke(), () => HasActivePage);
        ZoomCommand = new RelayCommand<float>(scale => RequestZoom?.Invoke(scale));
        FitPageWidthCommand = new RelayCommand(() => RequestFitPageWidth?.Invoke());
        NavigateSearchResultCommand = new RelayCommand<SearchResult>(NavigateToSearchResult);
        ToggleFullPageToolCommand = new RelayCommand<string>(ToggleFullPageTool);

        LoadSelectedIntoFocusedSlot();
        RefreshNavigation();
        RefreshTools();
    }

    public void AddNotebook(string title)
    {
        SaveFocusedDocument();
        var notebook = _library.AddNotebook(title);
        notebook.FocusNotebook(PagePaneMode);
        var page = notebook.AddPage("无标题页", LastPageAppearance);
        _store.SavePage(new PageDocument(notebook.Id, page.Id));
        SaveLibrary();
        LoadSelectedIntoFocusedSlot();
        RefreshNavigation();
    }

    public bool RenameNotebook(string notebookId, string title) => CommitRename(title,
        library => library.Notebooks.FirstOrDefault(book => book.Id == notebookId),
        (book, name) =>
        {
            book.Title = name;
            book.RootPagesSection();
        });

    public bool DeleteNotebook(string notebookId)
        => _workspaceUiGate.Run(() => DeleteNotebookCore(notebookId));

    private bool DeleteNotebookCore(string notebookId)
    {
        if (_library.Notebooks.All(notebook => notebook.Id != notebookId)) return false;
        SaveAll();
        var candidate = _library.CopyForSave();
        candidate.DeleteNotebook(notebookId);
        CommitDeletion(candidate, notebookId);
        // Detach both split slots before any later autosave or shutdown can recreate deleted pages.
        if (PrimaryDocument?.NotebookId == notebookId) PrimaryDocument = null;
        if (SecondaryDocument?.NotebookId == notebookId) SecondaryDocument = null;
        if (FocusedSlot == CanvasSlot.Right && SecondaryDocument == null) FocusedSlot = CanvasSlot.Left;
        if (FocusedDocument == null) LoadSelectedIntoFocusedSlot();
        if (FocusedDocument is { } remaining) SelectLibraryLocation(remaining.NotebookId, remaining.PageId);
        SearchResults.Clear();
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
        return true;
    }

    public void AddSection(string title)
    {
        SaveFocusedDocument();
        ActiveWorkspace.AddSectionAtFocus(title);
        SaveLibrary();
        LoadSelectedIntoFocusedSlot();
        RefreshNavigation();
    }

    public NotePage? AddPage(string title, PageAppearance appearance)
    {
        if (!CanAddPage) return null;
        SaveFocusedDocument();
        using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
        appearance = DisplayAppearance(appearance);
        var page = ActiveWorkspace.AddPage(title, appearance);
        var document = new PageDocument(ActiveWorkspace.Id, page.Id);
        _store.SavePage(document);
        AssignFocusedDocument(document);
        SaveLibrary();
        _settings.LastPageAppearance = appearance.Clone();
        _preferences.LastPageTemplate = appearance.Clone();
        _preferencesStore.Save(_preferences);
        SaveSettings();
        RefreshNavigation();
        return page;
    }

    public PageDocument? AddPdfPage(string title, RenderedPdfPage sourcePage, string sourcePath, bool invert)
        => AddPdfDocument(title, [sourcePage], sourcePath, invert);

    public PageDocument? AddPdfDocument(string title, IReadOnlyList<RenderedPdfPage> sourcePages, string sourcePath, bool invert)
    {
        if (!CanAddPage) return null;
        if (sourcePages.Count == 0) throw new InvalidDataException("PDF 没有可导入的页面。");
        if (sourcePages.Any(source => !double.IsFinite(source.WidthPoints) || source.WidthPoints <= 0 ||
            !double.IsFinite(source.HeightPoints) || source.HeightPoints <= 0))
            throw new InvalidDataException("PDF 页面尺寸无效。");
        SaveAll();
        using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
        var appearance = DisplayAppearance(new PageAppearance
        {
            PaperKind = PaperKind.Pdf,
            Theme = PageTheme.Dark,
            Background = CanvasBackgroundFormat.Blank,
            PageColor = "#1B1B1B",
            ShowTitle = false,
            SheetCount = 1,
            Width = sourcePages.Max(source => source.WidthPoints) * 96d / 72d,
            Height = sourcePages.Sum(source => source.HeightPoints) * 96d / 72d,
        });
        // Publish the index only after the complete document and its page-owned assets exist.
        var candidate = _library.CopyForSave();
        var page = candidate.ActiveNotebook.AddPage(title, appearance);
        var document = new PageDocument(candidate.ActiveNotebook.Id, page.Id);
        var sourcePage = sourcePages[0];

        page.IsPdfPage = true;
        page.PdfPageNumber = sourcePage.PageNumber;
        page.PdfPageCount = sourcePage.PageCount;
        page.PdfWidthPoints = sourcePage.WidthPoints;
        page.PdfHeightPoints = sourcePage.HeightPoints;
        try
        {
            var sourceAsset = _store.ImportAsset(document.NotebookId, document.PageId, sourcePath);
            page.PdfSourceAssetName = sourceAsset;
            page.PdfSourceDocumentName = Path.GetFileName(sourcePath);
            var y = 0f;
            foreach (var source in sourcePages)
            {
                var height = (float)(source.HeightPoints * 96d / 72d);
                document.Objects.Add(new PageObject
                {
                    Kind = PageObjectKind.PdfPrintout,
                    X = 0, Y = y,
                    Width = (float)(source.WidthPoints * 96d / 72d), Height = height,
                    DisplayName = $"{Path.GetFileName(sourcePath)} · {source.PageNumber}/{source.PageCount}",
                    AssetName = source.PreviewPath is { } preview
                        ? _store.ImportAsset(document.NotebookId, document.PageId, preview)
                        : _store.WriteAsset(document.NotebookId, document.PageId, ".png", source.PngBytes),
                    MimeType = "image/png", ViewInverted = invert,
                    SourceAssetName = sourceAsset, SourcePageNumber = source.PageNumber,
                    IsPageBackground = true,
                });
                y += height;
            }
            _store.SavePage(document);
            SaveFolderStructure(candidate);
        }
        catch
        {
            if (!StructureRecoveryRequired) _store.DeletePageData(document.NotebookId, document.PageId);
            throw;
        }
        _library = candidate;
        AssignFocusedDocument(document);
        LocalSaveCompleted?.Invoke();
        RefreshNavigation();
        return document;
    }

    public bool RenameSection(string sectionId, string title) => CommitRename(title,
        library => library.Notebooks.SelectMany(book => book.FlattenAllSections().Where(section => section.Id != book.Id))
            .FirstOrDefault(section => section.Id == sectionId),
        (section, name) => section.Title = name);

    public bool DeleteSection(string sectionId)
        => _workspaceUiGate.Run(() => DeleteSectionCore(sectionId));

    private bool DeleteSectionCore(string sectionId)
    {
        SaveAll();
        var notebook = _library.FindNotebookForSection(sectionId);
        if (notebook == null) return false;
        var section = notebook.FindSection(sectionId);
        if (section == null) return false;
        var pageIds = PagesInTree(section).Select(page => page.Id).ToList();
        var candidate = _library.CopyForSave();
        if (candidate.FindNotebookForSection(sectionId)?.DeleteSection(sectionId, PagePaneMode) == null) return false;
        CommitDeletion(candidate, notebook.Id, pageIds);
        FinishDeletionMutation(notebook.Id);
        return true;
    }

    public bool MoveSection(string sectionId, string? targetParentId)
    {
        SaveFocusedDocument();
        var notebook = _library.FindNotebookForSection(sectionId);
        if (notebook == null || !notebook.MoveSectionToParent(sectionId, targetParentId)) return false;
        FinishNavigationMutation(notebook);
        return true;
    }

    public bool CopySection(string sectionId, string? targetParentId)
    {
        SaveFocusedDocument();
        using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
        var candidate = _library.CopyForSave();
        var notebook = candidate.FindNotebookForSection(sectionId);
        if (notebook == null || notebook.CopySectionToParent(sectionId, targetParentId, out var pageIds) == null) return false;
        CommitCopies(candidate, notebook.Id, pageIds);
        FinishNavigationMutation(notebook);
        return true;
    }

    public bool MergeSection(string sectionId, string targetSectionId)
    {
        SaveFocusedDocument();
        var notebook = _library.FindNotebookForSection(sectionId);
        if (notebook == null || !notebook.MergeSectionInto(sectionId, targetSectionId)) return false;
        FinishNavigationMutation(notebook);
        return true;
    }

    public void AddChildSection(string parentSectionId, string title)
    {
        var notebook = _library.FindNotebookForSection(parentSectionId);
        if (notebook == null) return;
        SaveFocusedDocument();
        notebook.AddSection(title, parentSectionId);
        FinishNavigationMutation(notebook);
    }

    public bool RenameDocumentTitle(PageDocument document, string title)
    {
        var notebook = _library.Notebooks.FirstOrDefault(value => value.Id == document.NotebookId);
        var section = notebook?.FlattenAllSections().FirstOrDefault(value => value.Pages.Any(page => page.Id == document.PageId));
        return section != null && RenamePage(section.Id, document.PageId, FolderNames.Storable(title));
    }

    public bool RenamePage(string sectionId, string pageId, string title)
    {
        var renamedAt = DateTime.UtcNow;
        return CommitRename(title,
            library => library.Notebooks.SelectMany(book => book.FlattenAllSections())
                .FirstOrDefault(section => section.Id == sectionId)?.Pages.FirstOrDefault(page => page.Id == pageId),
            (page, name) =>
            {
                page.Title = name;
                page.UpdatedAt = renamedAt;
            });
    }

    private bool CommitRename<T>(string title, Func<NotebookLibrary, T?> find, Action<T, string> rename) where T : class
        => _workspaceUiGate.Run(() =>
        {
            if (string.IsNullOrWhiteSpace(title) || find(_library) is not { } live) return false;
            var name = title.Trim();
            try
            {
                // Text edits can still be dirty on a canvas without a queued write. Save under
                // the old paths, then publish the rename without swapping either document.
                SaveOpenDocuments();
                SaveSettings();
                var candidate = _library.CopyForSave();
                rename(find(candidate)!, name);
                var changed = SaveFolderStructure(candidate);
                rename(live, name);
                if (changed) LocalSaveCompleted?.Invoke();
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                SaveStateText = "重命名失败，请重试";
                return false;
            }
            RefreshNavigation();
            return true;
        });

    public bool DeletePage(string sectionId, string pageId)
        => _workspaceUiGate.Run(() => DeletePageCore(sectionId, pageId));

    private bool DeletePageCore(string sectionId, string pageId)
    {
        SaveAll();
        var notebook = _library.FindNotebookForSection(sectionId);
        if (notebook == null) return false;
        var candidate = _library.CopyForSave();
        if (candidate.FindNotebookForSection(sectionId)?.DeletePage(sectionId, pageId, PagePaneMode) == null) return false;
        CommitDeletion(candidate, notebook.Id, new[] { pageId });
        FinishDeletionMutation(notebook.Id);
        return true;
    }

    public bool MovePage(string sourceSectionId, string pageId, string targetSectionId, int? targetIndex = null)
    {
        SaveFocusedDocument();
        var notebook = _library.FindNotebookForSection(sourceSectionId);
        if (notebook == null || !notebook.MovePage(sourceSectionId, pageId, targetSectionId, targetIndex)) return false;
        FinishNavigationMutation(notebook);
        return true;
    }

    public bool MovePageAdjacent(string sourceSectionId, string pageId, string targetSectionId, string targetPageId, bool after)
    {
        SaveFocusedDocument();
        var notebook = _library.FindNotebookForSection(sourceSectionId);
        if (notebook == null || !notebook.MovePageAdjacent(sourceSectionId, pageId, targetSectionId, targetPageId, after)) return false;
        FinishNavigationMutation(notebook);
        return true;
    }

    public NotePage? CopyPage(string sourceSectionId, string pageId, string targetSectionId, int? targetIndex = null)
    {
        SaveFocusedDocument();
        using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
        var candidate = _library.CopyForSave();
        var notebook = candidate.FindNotebookForSection(sourceSectionId);
        if (notebook == null) return null;
        var copy = notebook.CopyPage(sourceSectionId, pageId, targetSectionId, targetIndex);
        if (copy == null) return null;
        CommitCopies(candidate, notebook.Id, new Dictionary<string, string> { [pageId] = copy.Id });
        FinishNavigationMutation(notebook);
        return copy;
    }

    private void CommitCopies(NotebookLibrary candidate, string notebookId, IReadOnlyDictionary<string, string> pageIds)
    {
        var copied = new List<string>();
        try
        {
            foreach (var (source, target) in pageIds)
            {
                _store.CopyPageData(notebookId, source, notebookId, target);
                copied.Add(target);
            }
            SaveFolderStructure(candidate);
        }
        catch
        {
            if (!StructureRecoveryRequired)
                foreach (var target in copied) _store.DeletePageData(notebookId, target);
            throw;
        }
        var published = candidate.Notebooks.Single(notebook => notebook.Id == notebookId);
        var live = _library.Notebooks.Single(notebook => notebook.Id == notebookId);
        live.Sections = ReconcileCopiedSections(live.Sections, published.Sections);
        live.SelectedPageId = published.SelectedPageId;
        live.SelectedPageSectionId = published.SelectedPageSectionId;
        LocalSaveCompleted?.Invoke();
    }

    private static List<SectionNode> ReconcileCopiedSections(List<SectionNode> existing, List<SectionNode> published)
    {
        var byId = existing.ToDictionary(section => section.Id);
        return published.Select(section =>
        {
            if (!byId.TryGetValue(section.Id, out var live)) return section;
            live.Expanded = section.Expanded;
            live.Children = ReconcileCopiedSections(live.Children, section.Children);
            var pages = live.Pages.ToDictionary(page => page.Id);
            live.Pages = section.Pages.Select(page => pages.GetValueOrDefault(page.Id) ?? page).ToList();
            return live;
        }).ToList();
    }

    public void FocusCanvas(CanvasSlot slot)
    {
        // PreviewMouseDown also runs for repeated/promoted pen contacts. Only a
        // real split-slot change may flush the page writer or rebuild bindings.
        if (slot == FocusedSlot) return;
        if (slot == CanvasSlot.Right && (!IsSplitView || SecondaryDocument == null)) return;
        SaveFocusedDocument();
        FocusedSlot = slot;
        var doc = FocusedDocument;
        if (doc != null) SelectLibraryLocation(doc.NotebookId, doc.PageId);
        RefreshNavigation();
        RefreshPageAppearance();
    }

    private void FinishNavigationMutation(NotebookWorkspace? notebook = null)
    {
        SaveLibrary();
        if (notebook == null || notebook.Id == ActiveWorkspace.Id) LoadSelectedIntoFocusedSlot();
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
    }

    private void CommitDeletion(NotebookLibrary candidate, string notebookId, IReadOnlyCollection<string>? pages = null)
    {
        try { _store.CommitDeletion(candidate, notebookId, pages); }
        catch
        {
            LockIfStructureRecoveryRequired();
            SaveStateText = "删除失败，内容已保留，请重试";
            throw;
        }
        _library = candidate;
        if (PrimaryDocument is { } primary && candidate.Notebooks.FirstOrDefault(item => item.Id == primary.NotebookId)?.FindPage(primary.PageId, out _) == null) PrimaryDocument = null;
        if (SecondaryDocument is { } secondary && candidate.Notebooks.FirstOrDefault(item => item.Id == secondary.NotebookId)?.FindPage(secondary.PageId, out _) == null) SecondaryDocument = null;
        LocalSaveCompleted?.Invoke();
    }

    private void FinishDeletionMutation(string? notebookId = null)
    {
        if (FocusedSlot == CanvasSlot.Right && SecondaryDocument == null) FocusedSlot = CanvasSlot.Left;
        if (notebookId == null || notebookId == ActiveWorkspace.Id) LoadSelectedIntoFocusedSlot();
        _store.ForgetInactivePages(PrimaryDocument, SecondaryDocument);
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
    }

    private static IEnumerable<NotePage> PagesInTree(SectionNode section)
    {
        foreach (var page in section.Pages) yield return page;
        foreach (var child in section.Children)
            foreach (var page in PagesInTree(child))
                yield return page;
    }

    public void SaveDocument(PageDocument? document)
    {
        RequireRecoveredWorkspace();
        _pageSaves.Flush();
        if (document == null || string.IsNullOrWhiteSpace(document.PageId)) return;
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == document.NotebookId);
        var page = notebook?.FindPage(document.PageId, out _);
        if (page == null) return;
        UpdatePageExtent(document, AppearanceForDocument(document));
        SaveStateText = "正在保存…";
        try
        {
            using var mutation = NativeSyncMutationEpoch.ForRoot(_store.RootDirectory).BeginMutation();
            lock (WorkspaceFileGate.ForRoot(_store.RootDirectory))
            {
                _store.SavePage(document);
                page.ContentUpdatedAt = document.UpdatedAt;
                // Content timestamps belong to the page, so autosave leaves library.json alone.
            }
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            // Rethrow so the caller's navigation stops and the unsaved page stays in memory.
            SaveStateText = "保存失败，请重试";
            throw;
        }
        SaveStateText = "已保存";
        document.HasPendingContentChanges = false;
        LocalSaveCompleted?.Invoke();
        RefreshPagePaneRows();
    }

    public void QueueSaveDocument(PageDocument? document)
    {
        RequireRecoveredWorkspace();
        if (document == null) return;
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == document.NotebookId);
        var page = notebook?.FindPage(document.PageId, out _);
        if (page == null) return;
        document.UpdatedAt = DateTime.UtcNow;
        page.ContentUpdatedAt = document.UpdatedAt;
        document.Revision++;
        var snapshotClock = System.Diagnostics.Stopwatch.StartNew();
        var snapshot = document.CopyForSave(_strokePointSnapshots);
        System.Diagnostics.Trace.TraceInformation($"MojianSave snapshot {snapshotClock.Elapsed.TotalMilliseconds:F1} ms, {snapshot.Strokes.Count} strokes");
        SaveStateText = "正在保存…";
        _pageSaves.Enqueue(_store, snapshot);
        document.HasPendingContentChanges = false;
    }

    public void ObserveSaveCompletion(System.Windows.Threading.Dispatcher dispatcher)
    {
        _pageSaves.Completed += error => dispatcher.BeginInvoke(() =>
        {
            SaveStateText = error != null ? "保存失败，请重试" : _pageSaves.IsIdle ? "已保存" : "正在保存…";
            if (error == null && _pageSaves.IsIdle) LocalSaveCompleted?.Invoke();
        });
    }

    // Content-driven paper growth must surface save failures without escaping input handling.
    public void SavePageMetadata()
    {
        try { SaveLibrary(); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            SaveStateText = "保存失败，请重试";
        }
    }

    public void SaveAll()
    {
        RequireRecoveredWorkspace();
        try
        {
            SaveOpenDocuments();
            _store.ValidateLibraryUnchanged();
            SaveSettings();
            SaveLibrary();
            _preferences.WorkspaceRoot = _store.RootDirectory;
            _preferencesStore.Save(_preferences);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            SaveStateText = "保存失败，请重试";
            throw;
        }
    }

    private void SaveOpenDocuments()
    {
        RequireRecoveredWorkspace();
        var documents = new[] { PrimaryDocument, SecondaryDocument }
            .OfType<PageDocument>().DistinctBy(document => (document.NotebookId, document.PageId));
        foreach (var document in documents) SaveDocumentIfChanged(document);
        _pageSaves.Flush();
    }

    public string PreserveUnsavedChanges()
    {
        var directory = Path.Combine(_store.RootDirectory, ".mojian-unsaved.previous", Guid.NewGuid().ToString("N"));
        _pageSaves.PreserveFailedSnapshots(directory);
        foreach (var document in new[] { PrimaryDocument, SecondaryDocument }.OfType<PageDocument>())
            WorkspaceStore.WriteRecoverySnapshot(Path.Combine(directory, "current", WorkspaceStore.SafeId(document.NotebookId),
                WorkspaceStore.SafeId(document.PageId) + ".json"), document.CopyForSave());
        WorkspaceStore.AtomicWrite(Path.Combine(directory, "library.json"), System.Text.Json.JsonSerializer.Serialize(_library,
            new System.Text.Json.JsonSerializerOptions { PropertyNamingPolicy = System.Text.Json.JsonNamingPolicy.CamelCase }));
        return directory;
    }

    public void SaveToolSettings()
    {
        if (SelectedToolIsEraser) _settings.PressureEraserToolId = SelectedTool.Id;
        SaveSettings();
        OnPropertyChanged(nameof(SelectedTool));
        OnPropertyChanged(nameof(SelectedToolIsInk));
        OnPropertyChanged(nameof(SelectedToolIsPen));
        OnPropertyChanged(nameof(SelectedToolIsHighlighter));
        OnPropertyChanged(nameof(SelectedToolIsEraser));
        OnPropertyChanged(nameof(SelectedToolIsShape));
        OnPropertyChanged(nameof(SelectedToolIsLasso));
        OnPropertyChanged(nameof(SelectedLassoIsFreeform));
        OnPropertyChanged(nameof(SelectedLassoIsRectangle));
    }

    public void SwitchWorkspace(string rootDirectory)
    {
        SaveAll();
        _searchCancellation?.Cancel();
        SearchResults.Clear();
        var nextStore = new WorkspaceStore(rootDirectory);
        nextStore.RecoverFolderStructure();
        RecoverNativeSyncBeforeOpen(nextStore.RootDirectory);
        var nextLibrary = nextStore.LoadLibrary();
        var nextSettings = nextStore.LoadSettings();
        _store = nextStore;
        _library = nextLibrary;
        _settings = nextSettings;
        _settings.Navigation?.Restore(_library, _settings.PagePaneMode);
        _settings.ShortcutBindings ??= ShortcutActionCatalog.DefaultBindings();
        _toolShelf = ToolShelf.FromJson(_settings.ToolShelfJson) ?? new ToolShelf();
        var settingsMigrated = MigrateWorkspaceSettings();
        _fullPageConfig = new FullPageToolbarConfig(_settings.QuickToolbarIds);
        if (settingsMigrated) SaveSettings();
        _preferences.WorkspaceRoot = _store.RootDirectory;
        _preferencesStore.Save(_preferences);
        FocusedSlot = CanvasSlot.Left;
        IsSplitView = false;
        SecondaryDocument = null;
        LoadSelectedIntoFocusedSlot();
        RefreshNavigation();
        RefreshTools();
        NotifyAllWorkspaceProperties();
    }

    private static void RetireLegacyLayoutBeforeOpen(string root)
    {
        if (!File.Exists(Path.Combine(root, "library.json")) &&
            !(Directory.Exists(Path.Combine(root, "notebooks")) && !File.Exists(Path.Combine(root, "notebooks", FolderNames.Descriptor))) &&
            !NativeSyncClient.HasLegacySettings(root)) return;
        if (!File.Exists(Path.Combine(root, ".mojian-sync", "state.json")))
            throw new IOException("旧格式笔记库没有同步记录，无法确认已上传；请先用 tools/folder-library 转换：" + root);
        using var client = NativeSyncClient.ForLocalRecovery(root);
        var unsynced = client.RetireLegacyLayout();
        if (unsynced.Count > 0)
            File.WriteAllText(Path.Combine(root, FolderNames.HiddenRoot, "legacy-v2-notice.txt"),
                $"旧格式中有 {unsynced.Count} 个文件的修改未同步，已保存在 .mojian/legacy-v2：{string.Join("、", unsynced.Take(3))}");
    }

    private void RecoverNativeSyncBeforeOpen(string root)
    {
        if (!File.Exists(Path.Combine(root, ".mojian-sync", "incoming.json"))) return;
        using var client = NativeSyncClient.ForLocalRecovery(root);
        if (!_workspaceUiGate.Run(client.RecoverPendingIncoming) || client.HasPendingIncoming)
            throw new IOException("接收恢复尚未完成，已阻止打开此副本。请保留 .mojian-sync 恢复目录：" + client.Status);
    }

    public bool RefreshSharedWorkspace(bool force = false)
    {
        if (!force)
        {
            LockIfStructureRecoveryRequired();
            if (NativeSyncRecoveryRequired) return false;
        }
        if ((!force && !_store.HasExternalChanges) || HasPendingContentChanges || !_pageSaves.IsIdle || _pageSaves.HasFailures) return false;
        var notebookId = ActiveWorkspace.Id;
        var primaryId = PrimaryDocument?.PageId;
        var secondaryId = SecondaryDocument?.PageId;
        var primaryNotebookId = PrimaryDocument?.NotebookId;
        var secondaryNotebookId = SecondaryDocument?.NotebookId;
        var localNavigation = WorkspaceNavigation.Capture(_library);
        NotebookLibrary fresh;
        try { fresh = _store.LoadLibrary(); }
        catch { LockIfStructureRecoveryRequired(); throw; }
        localNavigation.Restore(fresh, PagePaneMode);
        _library = fresh;
        if (fresh.Notebooks.Any(item => item.Id == notebookId)) fresh.ActiveNotebookId = notebookId;
        if (primaryId != null && fresh.Notebooks.FirstOrDefault(item => item.Id == primaryNotebookId)?.FindPage(primaryId, out _) != null)
        {
            PrimaryDocument = _store.LoadPage(primaryNotebookId!, primaryId);
        }
        else PrimaryDocument = null;
        SecondaryDocument = secondaryId != null && fresh.Notebooks.FirstOrDefault(item => item.Id == secondaryNotebookId)?.FindPage(secondaryId, out _) != null
            ? secondaryId == primaryId && secondaryNotebookId == primaryNotebookId ? PrimaryDocument : _store.LoadPage(secondaryNotebookId!, secondaryId) : null;
        if (FocusedDocument is { } focused) SelectLibraryLocation(focused.NotebookId, focused.PageId);
        _store.ForgetInactivePages(PrimaryDocument, SecondaryDocument);
        RefreshNavigation();
        RefreshPageAppearance();
        NotifyAllWorkspaceProperties();
        OnPropertyChanged(nameof(FocusedDocument));
        SaveStateText = "已同步";
        return true;
    }

    public string ImportAsset(string sourcePath)
    {
        var document = FocusedDocument ?? throw new InvalidOperationException("请先打开一个页面。");
        if (SyncConflictFor(document) != null) throw new InvalidOperationException("请先处理该页的同步冲突。");
        return _store.ImportAsset(document.NotebookId, document.PageId, sourcePath);
    }

    public string WriteAsset(string extension, ReadOnlySpan<byte> bytes)
    {
        var document = FocusedDocument ?? throw new InvalidOperationException("请先打开一个页面。");
        if (SyncConflictFor(document) != null) throw new InvalidOperationException("请先处理该页的同步冲突。");
        return _store.WriteAsset(document.NotebookId, document.PageId, extension, bytes);
    }

    public string ResolveAsset(PageDocument document, string assetName) => _store.ResolveAsset(document.NotebookId, document.PageId, assetName);
    public string ActiveAssetDirectory => FocusedDocument == null ? string.Empty : _store.GetAssetDirectory(FocusedDocument.NotebookId, FocusedDocument.PageId);

    public bool NavigateToPage(string notebookId, string pageId)
    {
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == notebookId);
        if (notebook == null) return false;
        var page = notebook.FindPage(pageId, out var owner);
        if (page == null || owner == null) return false;
        SaveFocusedDocument();
        _library.SelectNotebook(notebookId);
        notebook.FocusedSectionId = owner.Id;
        notebook.SelectedPageSectionId = owner.Id;
        notebook.SelectedPageId = page.Id;
        LoadSelectedIntoFocusedSlot();
        SaveLibrary();
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
        return true;
    }

    internal bool NavigateToLink(MojianLink link)
    {
        if (link.PageId is { } pageId) return NavigateToPage(link.NotebookId, pageId);
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == link.NotebookId);
        if (notebook == null || (link.SectionId != notebook.Id && notebook.FindSection(link.SectionId) == null)) return false;
        if (link.SectionId == notebook.Id) SelectNotebook(notebook.Id);
        else SelectSection(link.SectionId);
        return true;
    }

    public void SetBackgroundFormat(CanvasBackgroundFormat format) =>
        EditPageAppearance(appearance => appearance.Background = format);

    public void SetPaperKind(PaperKind kind) => EditPageAppearance(appearance =>
    {
        appearance.PaperKind = kind;
        appearance.SheetCount = Math.Max(1, appearance.SheetCount);
        if (FocusedDocument is { } document) InfinitePageLayout.EnsureCapacity(appearance, document);
    });

    public void SetPageColor(string color, PageTheme theme) => EditPageAppearance(appearance =>
    {
        appearance.PageColor = color;
        appearance.Theme = theme;
    });

    public void TogglePageTitle() => EditPageAppearance(appearance => appearance.ShowTitle = !appearance.ShowTitle);

    private void EditPageAppearance(Action<PageAppearance> change)
    {
        var page = ActiveWorkspace.SelectedPage();
        if (page == null || SyncConflictFor(FocusedDocument) != null) return;
        var before = page.Appearance.Clone();
        var after = before.Clone();
        change(after);
        if (System.Text.Json.JsonSerializer.Serialize(before) == System.Text.Json.JsonSerializer.Serialize(after)) return;
        void Apply(PageAppearance value)
        {
            var restored = value.Clone();
            // Automatic paper growth remains monotonic across undo, just like content edits.
            restored.SheetCount = Math.Max(restored.SheetCount, page.Appearance.SheetCount);
            restored.InfiniteWidth = Math.Max(restored.InfiniteWidth, page.Appearance.InfiniteWidth);
            restored.InfiniteHeight = Math.Max(restored.InfiniteHeight, page.Appearance.InfiniteHeight);
            page.Appearance = restored;
            RefreshPageAppearance();
            SaveLibrary();
            OnPropertyChanged(nameof(IsPageTitleHidden));
            RequestAppearanceRefresh?.Invoke();
        }
        Apply(after);
        RequestRecordDocumentEdit?.Invoke(() => Apply(before), () => Apply(after));
    }

    public void TogglePageTheme()
    {
        _preferences.PageTheme = IsDarkPageBackground ? PageTheme.Light : PageTheme.Dark;
        _preferencesStore.Save(_preferences);
        RefreshPageAppearance();
        RequestAppearanceRefresh?.Invoke();
    }

    private void SelectRibbonTab(RibbonTab tab)
    {
        ActiveRibbonTab = tab;
    }

    private void SelectNotebook(string? id)
    {
        if (string.IsNullOrWhiteSpace(id)) return;
        SaveFocusedDocument();
        if (!_library.SelectNotebook(id)) return;
        ActiveWorkspace.FocusNotebook(PagePaneMode);
        LoadSelectedIntoFocusedSlot();
        SaveLibrary();
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
    }

    private void SelectSection(string? id)
    {
        if (string.IsNullOrWhiteSpace(id)) return;
        var notebook = _library.FindNotebookForSection(id);
        if (notebook == null) return;
        SaveFocusedDocument();
        if (!notebook.SelectSection(id, PagePaneMode)) return;
        _library.SelectNotebook(notebook.Id);
        LoadSelectedIntoFocusedSlot();
        SaveLibrary();
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
    }

    private void FocusNotebookRoot()
    {
        SaveFocusedDocument();
        ActiveWorkspace.FocusNotebook(PagePaneMode);
        LoadSelectedIntoFocusedSlot();
        SaveLibrary();
        RefreshNavigation();
    }

    private void ToggleSectionExpanded(string? id)
    {
        if (string.IsNullOrWhiteSpace(id)) return;
        var notebook = _library.FindNotebookForSection(id);
        if (notebook == null || !notebook.ToggleExpanded(id)) return;
        SaveLibrary();
        RefreshSectionRows();
    }

    private void ToggleNotebookExpanded(string? id)
    {
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == id);
        if (notebook == null) return;
        notebook.Expanded = !notebook.Expanded;
        SaveLibrary();
        RefreshSectionRows();
    }

    private void SelectPage(PagePaneRow? row)
    {
        if (row?.Page == null || row.IsHeader) return;
        SaveFocusedDocument();
        var notebook = _library.FindNotebookForSection(row.SectionId);
        if (notebook == null) return;
        _library.SelectNotebook(notebook.Id);
        notebook.FocusedSectionId = row.SectionId;
        if (!ActiveWorkspace.SelectPage(row.SectionId, row.Page.Id, PagePaneMode)) return;
        LoadSelectedIntoFocusedSlot();
        SaveLibrary();
        RefreshNavigation();
    }

    private void SelectTool(string? id)
    {
        SelectToolFromToolbar(id, flyoutWasOpenAtPointerDown: false);
    }

    public void SelectToolFromToolbar(string? id, bool flyoutWasOpenAtPointerDown)
    {
        if (string.IsNullOrWhiteSpace(id)) return;
        CancelSpringLoadedTool();
        var wasActiveSelection = _toolShelf.SelectedId == id && !SingleFingerPanEnabled && !InsertSpaceModeEnabled && !ReadingViewEnabled;
        if (!wasActiveSelection && _toolShelf.Select(id))
        {
            if (_toolShelf.Selected.Kind == DrawingToolKind.Eraser)
                _settings.PressureEraserToolId = _toolShelf.Selected.Id;
            IsToolFlyoutOpen = false;
            SingleFingerPanEnabled = false;
            InsertSpaceModeEnabled = false;
            ReadingViewEnabled = false;
            OnPropertyChanged(nameof(SelectedTool));
            NotifySelectedToolProperties();
            SaveSettings();
        }
        else if (wasActiveSelection)
        {
            IsToolFlyoutOpen = !flyoutWasOpenAtPointerDown;
        }
        RefreshTools();
    }

    public bool SelectToolImmediate(string id)
    {
        CancelSpringLoadedTool();
        if (!_toolShelf.Select(id)) return false;
        if (_toolShelf.Selected.Kind == DrawingToolKind.Eraser)
            _settings.PressureEraserToolId = _toolShelf.Selected.Id;
        IsToolFlyoutOpen = false;
        SingleFingerPanEnabled = false;
        InsertSpaceModeEnabled = false;
        ReadingViewEnabled = false;
        RefreshTools();
        SaveSettings();
        return true;
    }

    public bool CycleDrawingTool(int direction)
    {
        var ordered = _toolShelf.Tools
            .OrderBy(tool => tool.Kind switch
            {
                DrawingToolKind.Lasso => 0,
                DrawingToolKind.Eraser => 1,
                DrawingToolKind.Highlighter => 2,
                DrawingToolKind.Shape => 4,
                _ => 3,
            })
            .ToList();
        if (ordered.Count == 0) return false;
        var index = ordered.FindIndex(tool => tool.Id == _toolShelf.SelectedId);
        var next = (Math.Max(0, index) + Math.Sign(direction) + ordered.Count) % ordered.Count;
        return SelectToolImmediate(ordered[next].Id);
    }

    public bool CyclePage(int direction)
    {
        var pages = ActiveWorkspace.GetPagePaneRows(PagePaneMode)
            .Where(row => !row.IsHeader && row.Page != null)
            .ToList();
        if (pages.Count == 0) return false;
        var current = pages.FindIndex(row => row.Page!.Id == ActiveWorkspace.SelectedPageId);
        var next = (Math.Max(0, current) + Math.Sign(direction) + pages.Count) % pages.Count;
        SaveFocusedDocument();
        if (!ActiveWorkspace.SelectPage(pages[next].SectionId, pages[next].Page!.Id, PagePaneMode)) return false;
        LoadSelectedIntoFocusedSlot();
        SaveLibrary();
        RefreshNavigation();
        return true;
    }

    public string? FindShortcutAction(ShortcutGesture gesture)
    {
        if (!gesture.IsValid) return null;
        return _settings.ShortcutBindings.FirstOrDefault(binding =>
            ShortcutGesture.TryParse(binding.Value, out var parsed) && parsed == gesture).Key;
    }

    public void SetShortcut(string actionId, ShortcutGesture gesture)
    {
        if (!gesture.IsValid) return;
        foreach (var conflict in _settings.ShortcutBindings
                     .Where(binding => ShortcutGesture.TryParse(binding.Value, out var parsed) && parsed == gesture)
                     .Select(binding => binding.Key)
                     .ToList())
            _settings.ShortcutBindings.Remove(conflict);
        _settings.ShortcutBindings[actionId] = gesture.Serialize();
        SaveSettings();
        RefreshShortcutCatalog();
    }

    public void ClearShortcut(string actionId)
    {
        if (!_settings.ShortcutBindings.Remove(actionId)) return;
        SaveSettings();
        RefreshShortcutCatalog();
    }

    private void AddTool(DrawingToolKind kind)
    {
        var added = _toolShelf.Add(kind);
        if (kind == DrawingToolKind.Eraser) _settings.PressureEraserToolId = added.Id;
        RefreshTools();
        OnPropertyChanged(nameof(SelectedTool));
        NotifySelectedToolProperties();
        SaveSettings();
    }

    public void SetSelectedToolColor(InkPalette color)
    {
        if (SelectedTool.Kind is not DrawingToolKind.Pen and not DrawingToolKind.Highlighter and not DrawingToolKind.Shape) return;
        SelectedTool.Color = color;
        SaveSettings();
        RefreshTools();
        OnPropertyChanged(nameof(SelectedTool));
    }

    public void SetSelectedLassoShape(LassoShape shape)
    {
        if (!SelectedToolIsLasso || SelectedTool.LassoShape == shape) return;
        SelectedTool.LassoShape = shape;
        SaveSettings();
        NotifySelectedToolProperties();
    }

    public ToolPreset? BeginSpringLoadedTool(SpringLoadedToolKind kind)
    {
        if (_springLoadedToolKind == kind)
            return kind == SpringLoadedToolKind.Eraser ? _springLoadedEraserTool : null;
        CancelSpringLoadedTool();

        _springLoadedRestorePan = SingleFingerPanEnabled;
        _springLoadedRestoreInsertSpace = InsertSpaceModeEnabled;
        _springLoadedToolKind = kind;
        _springLoadedEraserTool = kind == SpringLoadedToolKind.Eraser ? PressureEraserTool : null;
        _singleFingerPanEnabled = kind == SpringLoadedToolKind.PanoramaHand;
        _insertSpaceModeEnabled = false;
        IsToolFlyoutOpen = false;
        OnPropertyChanged(nameof(SingleFingerPanEnabled));
        OnPropertyChanged(nameof(InsertSpaceModeEnabled));
        RefreshToolSelection();
        return _springLoadedEraserTool;
    }

    public void EndSpringLoadedTool(SpringLoadedToolKind kind)
    {
        if (_springLoadedToolKind != kind) return;
        _springLoadedToolKind = null;
        _springLoadedEraserTool = null;
        _singleFingerPanEnabled = _springLoadedRestorePan;
        _insertSpaceModeEnabled = _springLoadedRestoreInsertSpace;
        OnPropertyChanged(nameof(SingleFingerPanEnabled));
        OnPropertyChanged(nameof(InsertSpaceModeEnabled));
        RefreshToolSelection();
    }

    // Spring-loaded tools change only which tool is active. Rebuilding the tool collections,
    // full-page toolbar and shortcut catalogs here regenerated the whole ribbon on every
    // pen-button erase contact and stalled the UI thread at pen-down and pen-up.
    private void RefreshToolSelection()
    {
        var selectable = !SingleFingerPanEnabled && !InsertSpaceModeEnabled && !ReadingViewEnabled;
        foreach (var tool in _toolShelf.Tools) tool.IsSelected = selectable && tool.Id == SelectedTool.Id;
        bool Selected(string id) => id switch
        {
            "draw:pan" => SingleFingerPanEnabled,
            "draw:reading" => ReadingViewEnabled,
            "draw:insert_space" => InsertSpaceModeEnabled,
            _ => id.StartsWith("tool:", StringComparison.Ordinal) && selectable && id == "tool:" + SelectedTool.Id,
        };
        foreach (var items in new[] { FullPageToolbarItems, FullPageToolbarAvailableItems })
            for (var i = 0; i < items.Count; i++)
                if (!items[i].Id.StartsWith("home:", StringComparison.Ordinal) && items[i].Id is not ("draw:undo" or "draw:redo" or "draw:add" or "draw:rule_lines" or "draw:clear") &&
                    items[i].IsSelected != Selected(items[i].Id))
                    items[i] = items[i] with { IsSelected = Selected(items[i].Id) };
        NotifySelectedToolProperties();
    }

    private void CancelSpringLoadedTool()
    {
        if (_springLoadedToolKind is { } kind) EndSpringLoadedTool(kind);
    }

    private void ToggleSplitView()
    {
        SaveFocusedDocument();
        if (!IsSplitView)
        {
            var current = PrimaryDocument;
            if (current == null) return;
            var pages = ActiveWorkspace.FlattenAllSections().SelectMany(section => section.Pages.Select(page => (section, page))).ToList();
            var index = pages.FindIndex(entry => entry.page.Id == current.PageId);
            var next = pages.Count > 1 ? pages[(Math.Max(0, index) + 1) % pages.Count] : default;
            SecondaryDocument = next.page == null ? current : _store.LoadPage(ActiveWorkspace.Id, next.page.Id);
            IsSplitView = true;
            FocusedSlot = CanvasSlot.Left;
        }
        else
        {
            if (SecondaryDocument != null)
            {
                SaveDocumentIfChanged(SecondaryDocument);
                PrimaryDocument = SecondaryDocument;
                SelectLibraryLocation(SecondaryDocument.NotebookId, SecondaryDocument.PageId);
            }
            SecondaryDocument = null;
            IsSplitView = false;
            FocusedSlot = CanvasSlot.Left;
            RefreshNavigation();
            RefreshPageAppearance();
        }
    }

    private void NavigateToSearchResult(SearchResult? result)
    {
        if (result == null) return;
        SaveFocusedDocument();
        if (!_library.SelectNotebook(result.NotebookId)) return;
        var workspace = _library.ActiveNotebook;
        workspace.FocusedSectionId = result.SectionId;
        if (!workspace.SelectPage(result.SectionId, result.PageId, PagePaneMode)) return;
        LoadSelectedIntoFocusedSlot();
        SearchQuery = string.Empty;
        SaveLibrary();
        RefreshNavigation();
        NotifyAllWorkspaceProperties();
    }

    private void LoadSelectedIntoFocusedSlot()
    {
        var page = ActiveWorkspace.SelectedPage();
        var other = FocusedSlot == CanvasSlot.Right ? PrimaryDocument : SecondaryDocument;
        try
        {
            var document = page == null ? null :
                other?.NotebookId == ActiveWorkspace.Id && other.PageId == page.Id ? other :
                _store.LoadPage(ActiveWorkspace.Id, page.Id);
            if (page != null && document != null) page.ContentUpdatedAt = document.UpdatedAt;
            AssignFocusedDocument(document);
        }
        catch (PageContentMissingException error)
        {
            AssignFocusedDocument(null);
            SaveStateText = error.Message;
        }
        RefreshPageAppearance();
        OnPropertyChanged(nameof(HasActivePage));
        CommandManager.InvalidateRequerySuggested();
    }

    private void AssignFocusedDocument(PageDocument? document)
    {
        if (FocusedSlot == CanvasSlot.Right && IsSplitView) SecondaryDocument = document;
        else PrimaryDocument = document;
        OnPropertyChanged(nameof(FocusedDocument));
    }

    public void RememberViewport(PageDocument? document)
    {
        if (document == null) return;
        _settings.PageViewports ??= new();
        _settings.PageViewports[$"{document.NotebookId}/{document.PageId}"] = new PageViewport
        {
            Scale = document.Viewport.Scale, TranslationX = document.Viewport.TranslationX, TranslationY = document.Viewport.TranslationY,
        };
    }

    private void RestoreLocalViewport(PageDocument? document)
    {
        if (document != null && _settings.PageViewports?.TryGetValue($"{document.NotebookId}/{document.PageId}", out var local) == true)
            document.Viewport = new PageViewport { Scale = local.Scale, TranslationX = local.TranslationX, TranslationY = local.TranslationY };
    }

    private void SaveDocumentIfChanged(PageDocument? document)
    {
        RequireRecoveredWorkspace();
        _pageSaves.Flush();
        if (document == null) return;
        RememberViewport(document);
        if (document.HasPendingContentChanges) SaveDocument(document);
    }

    private void SaveFocusedDocument()
    {
        SaveDocumentIfChanged(FocusedDocument);
        SaveSettings();
    }

    private void SelectLibraryLocation(string notebookId, string pageId)
    {
        if (!_library.SelectNotebook(notebookId)) return;
        var notebook = _library.ActiveNotebook;
        var page = notebook.FindPage(pageId, out var owner);
        if (page == null || owner == null) return;
        notebook.FocusedSectionId = owner.Id;
        notebook.SelectedPageSectionId = owner.Id;
        notebook.SelectedPageId = page.Id;
    }

    private void RefreshPageAppearance()
    {
        ActivePageAppearance = DisplayAppearance(ActiveWorkspace.SelectedPage()?.Appearance ?? new PageAppearance());
        OnPropertyChanged(nameof(PrimaryPageAppearance));
        OnPropertyChanged(nameof(SecondaryPageAppearance));
        OnPropertyChanged(nameof(PrimaryPageTitle));
        OnPropertyChanged(nameof(SecondaryPageTitle));
        OnPropertyChanged(nameof(ActivePageTitle));
        OnPropertyChanged(nameof(ActiveSectionTitle));
        OnPropertyChanged(nameof(BreadcrumbText));
        OnPropertyChanged(nameof(IsPageTitleHidden));
        OnPropertyChanged(nameof(IsDarkPageBackground));
        OnPropertyChanged(nameof(PageThemeButtonText));
    }

    public void RefreshNavigation()
    {
        RefreshSectionRows();
        RefreshPagePaneRows();
        RefreshPageAppearance();
        OnPropertyChanged(nameof(ActiveWorkspace));
        OnPropertyChanged(nameof(ActiveNotebookTitle));
        OnPropertyChanged(nameof(CanAddPage));
        OnPropertyChanged(nameof(PagePaneMode));
    }

    private void RefreshSectionRows()
    {
        NotebookTreeRows.Clear();
        for (var index = 0; index < _library.Notebooks.Count; index++)
        {
            var notebook = _library.Notebooks[index];
            var isActive = notebook.Id == _library.ActiveNotebookId;
            NotebookTreeRows.Add(new NotebookPaneRow(notebook, index, isActive));
            if (!notebook.Expanded) continue;
            void Visit(SectionNode section, int depth)
            {
                NotebookTreeRows.Add(new SectionRow(section, depth, isActive && notebook.FocusedSectionId == section.Id));
                if (!section.Expanded) return;
                var pages = section.Pages.Select(page => new PagePaneRow
                {
                    NotebookId = notebook.Id, SectionId = section.Id, Page = page, Title = page.Title,
                    Depth = depth + 2, IsSelected = isActive && notebook.SelectedPageId == page.Id && notebook.SelectedPageSectionId == section.Id,
                }).ToList();
                MarkPageConflicts(pages);
                foreach (var page in pages) NotebookTreeRows.Add(page);
                foreach (var child in section.Children) Visit(child, depth + 1);
            }
            foreach (var section in notebook.Sections)
            {
                if (section.Id != notebook.Id) { Visit(section, 0); continue; }
                var directPages = section.Pages.Select(page => new PagePaneRow
                {
                    NotebookId = notebook.Id, SectionId = notebook.Id, Page = page, Title = page.Title,
                    Depth = 1, IsSelected = isActive && notebook.SelectedPageId == page.Id,
                }).ToList();
                MarkPageConflicts(directPages);
                foreach (var page in directPages) NotebookTreeRows.Add(page);
            }
        }
        RebuildSyncConflictRows();
    }

    private void RefreshPagePaneRows()
    {
        PagePaneRows.Clear();
        var rows = ActiveWorkspace.GetPagePaneRows(PagePaneMode).ToList();
        MarkPageConflicts(rows);
        foreach (var row in rows) PagePaneRows.Add(row);
    }

    private void RefreshTools()
    {
        Tools.Clear();
        LassoTools.Clear();
        EraserTools.Clear();
        HighlighterTools.Clear();
        PenTools.Clear();
        ShapeTools.Clear();
        foreach (var tool in _toolShelf.Tools)
        {
            tool.IsSelected = tool.Id == SelectedTool.Id && !SingleFingerPanEnabled && !InsertSpaceModeEnabled && !ReadingViewEnabled;
            switch (tool.Kind)
            {
                case DrawingToolKind.Lasso: LassoTools.Add(tool); break;
                case DrawingToolKind.Eraser: EraserTools.Add(tool); break;
                case DrawingToolKind.Highlighter: HighlighterTools.Add(tool); Tools.Add(tool); break;
                case DrawingToolKind.Pen: PenTools.Add(tool); Tools.Add(tool); break;
                case DrawingToolKind.Shape: ShapeTools.Add(tool); break;
            }
        }
        NotifySelectedToolProperties();
        RefreshFullPageToolbarCatalog();
        RefreshShortcutCatalog();
    }

    private void RefreshShortcutCatalog()
    {
        var labels = new Dictionary<ShortcutCategory, string>
        {
            [ShortcutCategory.File] = "文件",
            [ShortcutCategory.Home] = "开始",
            [ShortcutCategory.Insert] = "插入",
            [ShortcutCategory.Draw] = "绘图",
            [ShortcutCategory.View] = "视图",
        };
        var actions = ShortcutActionCatalog.Build(_toolShelf.Tools);
        foreach (var action in actions)
            action.GestureText = _settings.ShortcutBindings.TryGetValue(action.Id, out var value)
                && ShortcutGesture.TryParse(value, out var gesture) ? gesture.DisplayText : "未设置";
        ShortcutGroups.Clear();
        foreach (var category in Enum.GetValues<ShortcutCategory>())
            ShortcutGroups.Add(new ShortcutActionGroup(labels[category], actions.Where(action => action.Category == category).ToList()));
    }

    private void ToggleFullPageTool(string? id)
    {
        if (string.IsNullOrWhiteSpace(id)) return;
        if (_fullPageConfig.Contains(id)) _fullPageConfig.Remove(id);
        else _fullPageConfig.Add(id);
        SaveSettings();
        RefreshFullPageToolbarCatalog();
    }

    private void RefreshFullPageToolbarCatalog()
    {
        var catalog = new List<FullPageToolDescriptor>
        {
            new("draw:undo", "撤销", "arrow_undo"),
            new("draw:redo", "重做", "arrow_redo"),
        };
        catalog.AddRange(_toolShelf.Tools.Select(tool => new FullPageToolDescriptor(
            $"tool:{tool.Id}", tool.DisplayName,
            tool.Kind switch { DrawingToolKind.Pen => "pen", DrawingToolKind.Highlighter => "highlight", DrawingToolKind.Eraser => "eraser", DrawingToolKind.Shape => "shapes", _ => "lasso" },
            // Same tint as the drawing ribbon: colored ink keeps its color, black ink and other tools use the theme text.
            tool.Kind is DrawingToolKind.Pen or DrawingToolKind.Highlighter && tool.Color != InkPalette.Black ? tool.DisplayColorHex : null,
            IsSelected: tool.Id == SelectedTool.Id && !SingleFingerPanEnabled && !InsertSpaceModeEnabled && !ReadingViewEnabled)));
        catalog.AddRange(new[]
        {
            new FullPageToolDescriptor("draw:add", "添加绘图工具", "add"),
            new FullPageToolDescriptor("draw:pan", "触控笔抓手", "hand_left", IsSelected: SingleFingerPanEnabled),
            new FullPageToolDescriptor("draw:reading", "阅读视图", "book_open", IsSelected: ReadingViewEnabled),
            new FullPageToolDescriptor("draw:insert_space", "插入空白空间", "insert_space", PreserveColors: true, IsSelected: InsertSpaceModeEnabled),
            new FullPageToolDescriptor("draw:rule_lines", "设置背景格式", "rule_lines", PreserveColors: true),
            new FullPageToolDescriptor("draw:clear", "清纸", "delete_dismiss"),
        });
        catalog.AddRange(Enum.GetValues<HomeCommand>().Select(command => new FullPageToolDescriptor(
            $"home:{command.GetId()}", command.GetLabel(), command.GetIconKey(),
            UsesTagColor: command is HomeCommand.Tag or HomeCommand.FindTags)));

        FullPageToolbarItems.Clear();
        foreach (var id in _fullPageConfig.Ids)
            if (catalog.FirstOrDefault(item => item.Id == id) is { } descriptor) FullPageToolbarItems.Add(descriptor);
        FullPageToolbarAvailableItems.Clear();
        foreach (var descriptor in catalog.Where(item => !_fullPageConfig.Contains(item.Id))) FullPageToolbarAvailableItems.Add(descriptor);
    }

    private void NotifySelectedToolProperties()
    {
        OnPropertyChanged(nameof(ShapeSettings));
        OnPropertyChanged(nameof(SelectedTool));
        OnPropertyChanged(nameof(SelectedToolIsInk));
        OnPropertyChanged(nameof(SelectedToolIsPen));
        OnPropertyChanged(nameof(SelectedToolIsHighlighter));
        OnPropertyChanged(nameof(SelectedToolIsEraser));
        OnPropertyChanged(nameof(SelectedToolIsShape));
        OnPropertyChanged(nameof(SelectedToolIsLasso));
        OnPropertyChanged(nameof(SelectedLassoIsFreeform));
        OnPropertyChanged(nameof(SelectedLassoIsRectangle));
    }

    private void SaveLibrary()
    {
        RequireRecoveredWorkspace();
        SaveSettings();
        if (!_store.LibraryHasChanges(_library)) return;
        _pageSaves.Flush();
        if (SaveFolderStructure(_library)) LocalSaveCompleted?.Invoke();
    }

    private bool SaveFolderStructure(NotebookLibrary candidate)
    {
        try { return _store.SaveLibrary(candidate); }
        catch
        {
            LockIfStructureRecoveryRequired();
            throw;
        }
    }

    private bool MigrateWorkspaceSettings()
    {
        var changed = false;
        var eraser = _toolShelf.Tools.First(tool => tool.Kind == DrawingToolKind.Eraser);
        if (_settings.Version < 3)
        {
            var legacySource = _toolShelf.Tools
                .Where(tool => tool.Kind is DrawingToolKind.Pen or DrawingToolKind.Highlighter)
                .OrderByDescending(tool => tool.Id == _toolShelf.SelectedId)
                .FirstOrDefault(tool => tool.PressureEraseEnabled);
            if (legacySource != null)
            {
                eraser.PressureEraseEnabled = true;
                eraser.PressureEraseThresholdPercent = legacySource.PressureEraseThresholdPercent;
                eraser.PressureEraseDwellMilliseconds = legacySource.PressureEraseDwellMilliseconds;
            }
            _settings.Version = 3;
            changed = true;
        }
        if (_toolShelf.Tools.All(tool => tool.Id != _settings.PressureEraserToolId || tool.Kind != DrawingToolKind.Eraser))
        {
            _settings.PressureEraserToolId = eraser.Id;
            changed = true;
        }
        var sensitivity = Math.Clamp(_settings.PanoramaSensitivity, MinimumPanoramaSensitivity, MaximumPanoramaSensitivity);
        if (Math.Abs(sensitivity - _settings.PanoramaSensitivity) > 0.0001d)
        {
            _settings.PanoramaSensitivity = sensitivity;
            changed = true;
        }
        return changed;
    }

    private void SaveSettings()
    {
        _settings.Navigation = WorkspaceNavigation.Capture(_library);
        _settings.ToolShelfJson = _toolShelf.ToJson();
        _settings.QuickToolbarIds = _fullPageConfig.Ids.ToList();
        _store.SaveSettings(_settings);
    }

    private void NotifyAllWorkspaceProperties()
    {
        OnPropertyChanged(nameof(Library));
        OnPropertyChanged(nameof(WorkspaceRoot));
        OnPropertyChanged(nameof(ActiveWorkspace));
        OnPropertyChanged(nameof(ActiveNotebookTitle));
        OnPropertyChanged(nameof(ActiveSectionTitle));
        OnPropertyChanged(nameof(ActivePageTitle));
        OnPropertyChanged(nameof(BreadcrumbText));
        OnPropertyChanged(nameof(PagePaneMode));
        OnPropertyChanged(nameof(IsSectionPaneVisible));
        OnPropertyChanged(nameof(IsPagePaneVisible));
        OnPropertyChanged(nameof(IsSectionPaneOpen));
        OnPropertyChanged(nameof(IsPagePaneOpen));
        OnPropertyChanged(nameof(ZoomLocked));
        OnPropertyChanged(nameof(PredictionEnabled));
        OnPropertyChanged(nameof(UndoDoubleTapRedoEnabled));
        OnPropertyChanged(nameof(UndoDoubleTapRedoButtonText));
        OnPropertyChanged(nameof(UndoDoubleTapIntervalMillis));
        OnPropertyChanged(nameof(TwoFingerPanFollowsCamera));
        OnPropertyChanged(nameof(TwoFingerPanDirectionButtonText));
        OnPropertyChanged(nameof(ImageDisplayMode));
        OnPropertyChanged(nameof(PdfDisplayMode));
        OnPropertyChanged(nameof(PanoramaSensitivity));
        OnPropertyChanged(nameof(SelectedTool));
        OnPropertyChanged(nameof(PrimaryPageAppearance));
        OnPropertyChanged(nameof(SecondaryPageAppearance));
        OnPropertyChanged(nameof(PrimaryPageTitle));
        OnPropertyChanged(nameof(SecondaryPageTitle));
    }

    public void UpdatePageExtent(PageDocument? document, PageAppearance display)
    {
        if (document == null) return;
        var source = _library.Notebooks.FirstOrDefault(item => item.Id == document.NotebookId)?.FindPage(document.PageId, out _)?.Appearance;
        if (source == null) return;
        source.SheetCount = Math.Max(source.SheetCount, display.SheetCount);
        source.InfiniteWidth = Math.Max(source.InfiniteWidth, display.InfiniteWidth);
        source.InfiniteHeight = Math.Max(source.InfiniteHeight, display.InfiniteHeight);
        if (source.PaperKind == PaperKind.A4)
        {
            var bottom = InfinitePageLayout.ContentBounds(document).Select(bounds => bounds.Bottom).DefaultIfEmpty(0).Max();
            source.SheetCount = A4PageLayout.RequiredSheetCount(bottom, source.SheetCount, source.Height);
        }
    }

    private PageAppearance AppearanceForDocument(PageDocument? document)
    {
        if (document == null) return DisplayAppearance(new PageAppearance());
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == document.NotebookId);
        var appearance = DisplayAppearance(notebook?.FindPage(document.PageId, out _)?.Appearance ?? new PageAppearance());
        InfinitePageLayout.EnsureCapacity(appearance, document);
        return appearance;
    }

    private string TitleForDocument(PageDocument? document)
    {
        if (document == null) return "未选择页面";
        var notebook = _library.Notebooks.FirstOrDefault(item => item.Id == document.NotebookId);
        return notebook?.FindPage(document.PageId, out _)?.Title ?? "未选择页面";
    }
}
