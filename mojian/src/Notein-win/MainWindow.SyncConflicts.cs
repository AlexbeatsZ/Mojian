using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using Notein_win.Controls;
using Notein_win.Models;
using Notein_win.Services;
using Notein_win.ViewModels;

namespace Notein_win;

/// <summary>Sync conflict review (docs/design/native-sync.md "Conflict review"): navigation group, review bar, canvas preview.</summary>
public partial class MainWindow
{
    private (string Path, long Length, DateTime Written)? _conflictRecordStamp;
    private readonly Dictionary<NoteCanvas, string> _conflictPreviewKeys = new();
    /// <summary>Asks before taking the server's version would drop this device's content.</summary>
    internal Func<string, bool> ConfirmSyncChoice { get; set; } = _ => true;
    internal Task ConflictPreviewsReady { get; private set; } = Task.CompletedTask;
    private DispatcherTimer? _conflictNoticeTimer;

    private void ShowConflictNotice(string message)
    {
        ViewModel.SyncConflictNotice = message;
        _conflictNoticeTimer ??= new DispatcherTimer(TimeSpan.FromSeconds(4), DispatcherPriority.Normal, (_, _) =>
        {
            _conflictNoticeTimer!.Stop();
            ViewModel.SyncConflictNotice = string.Empty;
        }, Dispatcher);
        _conflictNoticeTimer.Stop();
        _conflictNoticeTimer.Start();
    }

    private void InitializeSyncConflictReview()
    {
        ConfirmSyncChoice = message => ConfirmAction("解决同步冲突", message, "确定");
        ViewModel.SyncConflictsChanged += RefreshConflictPreviews;
        ViewModel.PropertyChanged += (_, args) =>
        {
            if (args.PropertyName is nameof(MainViewModel.PrimaryDocument) or nameof(MainViewModel.SecondaryDocument)) RefreshConflictPreviews();
        };
        ViewModel.SyncConflictDialogRequested += ShowSyncConflictDialog;
        ViewModel.SyncConflictResolutionRequested += (row, choice) => _ = ResolveSyncConflictAsync(row, choice);
        ViewModel.SyncConflictsRevealRequested += () => SectionScroll.ScrollToTop();
    }

    /// <summary>Reads the conflict list once per change of the conflict record (it parses both copies of every file).</summary>
    private async Task RefreshSyncConflictsAsync(NativeSyncClient? client, WorkspaceStore store)
    {
        var record = client?.Snapshot.ConflictDirectory is { } folder ? Path.Combine(folder, "conflicts.json") : null;
        var synced = record != null && File.Exists(record);
        // Versions an editor save displaced are reviewed in the same list (docs/design/folder-library.md "Editor save conflicts").
        var editor = store.EditorConflicts.Signature();
        (string, long, DateTime)? stamp = synced ? (record + "|" + editor, new FileInfo(record!).Length, File.GetLastWriteTimeUtc(record!))
            : editor.Length > 0 ? ("|" + editor, 0, default) : null;
        if (stamp == _conflictRecordStamp) return;
        var items = stamp == null ? [] : await Task.Run(() => (synced ? client!.ConflictReview() : []).Concat(store.EditorConflicts.Items()).ToList());
        if (!ReferenceEquals(store, ViewModel.Store)) return;
        _conflictRecordStamp = stamp;
        ViewModel.SetSyncConflicts(items);
    }

    private void ClearSyncConflicts()
    {
        _conflictRecordStamp = null;
        ViewModel.SetSyncConflicts([]);
    }

    private void RefreshConflictPreviews()
    {
        var pending = new List<Task>();
        foreach (var (canvas, document) in new[] { (LeftCanvas, ViewModel.PrimaryDocument), (RightCanvas, ViewModel.SecondaryDocument) })
        {
            var row = ViewModel.SyncConflictFor(document);
            if (row == null || document == null)
            {
                _conflictPreviewKeys.Remove(canvas);
                canvas.ConflictPreview = null;
                continue;
            }
            var item = row.Item;
            var key = string.Join("|", item.Path, FileKey(item.LocalFile), FileKey(item.RemoteFile));
            if (_conflictPreviewKeys.GetValueOrDefault(canvas) == key && canvas.ConflictPreview?.Matches(document) == true) continue;
            _conflictPreviewKeys[canvas] = key;
            var (notebookId, pageId) = (document.NotebookId, document.PageId);
            // Lock the page at once; the colored strokes follow when both copies are parsed.
            canvas.ConflictPreview = new SyncConflictPreview(notebookId, pageId, StrokeDiff.Empty);
            pending.Add(Task.Run(() => SyncConflictReview.StrokeDiff(SyncConflictReview.ReadObject(item.LocalFile),
                    SyncConflictReview.ReadObject(item.RemoteFile), WorkspaceStore.PageSerializerOptions))
                .ContinueWith(task =>
                {
                    if (_conflictPreviewKeys.GetValueOrDefault(canvas) != key) return;
                    if (task.IsCompletedSuccessfully) canvas.ConflictPreview = new SyncConflictPreview(notebookId, pageId, task.Result);
                }, TaskScheduler.FromCurrentSynchronizationContext()));
        }
        if (pending.Count > 0) ConflictPreviewsReady = Task.WhenAll(pending);
    }

    private static string FileKey(string? path) =>
        path != null && File.Exists(path) ? $"{new FileInfo(path).Length}:{File.GetLastWriteTimeUtc(path).Ticks}" : "-";

    internal async Task ResolveSyncConflictAsync(SyncConflictRow row, NativeSyncChoice choice)
    {
        var discarded = row.Item.LocalOnly ?? 0;
        if (choice == NativeSyncChoice.Remote && (discarded > 0 || row.Mark == ConflictMark.Delete) &&
            !ConfirmSyncChoice(row.Mark == ConflictMark.Delete ? $"删除「{row.Label}」？" : $"移除本机独有的 {discarded} 项？")) return;
        if (_nativeSyncRunning) { ShowConflictNotice("同步进行中，稍后再试"); return; }
        if (!ViewModel.CanApplyNativeSync) { ShowConflictNotice("正在保存，稍后再试"); return; }
        var store = ViewModel.Store;
        if (store.EditorConflicts.Contains(row.Path))
        {
            // Resolved locally inside the incoming-application barrier, which reloads the open page.
            try
            {
                if (!ViewModel.TryApplyNativeSync(() => store.EditorConflicts.Resolve(row.Path, choice), () => !_pageMetadataSavePending))
                    ShowConflictNotice("正在保存，稍后再试");
            }
            catch (Exception error) { ShowConflictNotice(error.Message); }
            await RefreshSyncConflictsAsync(_nativeSyncClient, store);
            if (_nativeSyncClient != null && !_nativeSyncLifetime.IsCancellationRequested) _ = RunNativeSync();
            return;
        }
        if (_nativeSyncClient is not { } client) { ShowConflictNotice("同步未连接"); return; }
        _nativeSyncRunning = true;
        ViewModel.IsResolvingSyncConflict = true;
        try
        {
            var choices = new Dictionary<string, NativeSyncChoice>(StringComparer.Ordinal) { [row.Path] = choice };
            var applied = await Task.Run(() => client.ResolveConflictsAsync(choices, action => Dispatcher.InvokeAsync(() =>
                ReferenceEquals(store, ViewModel.Store) && ViewModel.TryApplyNativeSync(action, () => ReferenceEquals(store, ViewModel.Store) && !_pageMetadataSavePending)).Task,
                _nativeSyncLifetime.Token));
            if (ReferenceEquals(store, ViewModel.Store))
            {
                ViewModel.NativeSyncStatus = NativeSyncDisplayStatus(client.Snapshot);
                if (!applied) ShowConflictNotice("已选择，等待空闲时写入");
            }
            await RefreshSyncConflictsAsync(client, store);
        }
        catch (OperationCanceledException) { }
        catch (Exception error)
        {
            if (ReferenceEquals(store, ViewModel.Store)) ShowConflictNotice(error.Message);
        }
        finally
        {
            _nativeSyncRunning = false;
            ViewModel.IsResolvingSyncConflict = false;
        }
        if (_nativeSyncLifetime.IsCancellationRequested) ResetNativeSyncClient();
        else _ = RunNativeSync();
    }

    /// <summary>Library, assets and pages that cannot be opened here: a short list of both sides' changes.</summary>
    private void ShowSyncConflictDialog(SyncConflictRow row)
    {
        var window = BuildSyncConflictDialog(row);
        window.Owner = this;
        window.ShowDialog();
    }

    internal Window BuildSyncConflictDialog(SyncConflictRow row)
    {
        var panel = new StackPanel();
        var title = new TextBlock { FontSize = UiTypography.DialogTitle, TextWrapping = TextWrapping.Wrap, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 0, 0, 6) };
        title.SetResourceReference(TextBlock.ForegroundProperty, "TextPrimary");
        var mark = new System.Windows.Documents.Run(row.Letter + "  ");
        mark.SetResourceReference(System.Windows.Documents.Run.ForegroundProperty, row.Mark switch
        {
            ConflictMark.Add => "ConflictAddText",
            ConflictMark.Delete => "ConflictDeleteText",
            _ => "ConflictModifyText",
        });
        title.Inlines.Add(mark);
        title.Inlines.Add(new System.Windows.Documents.Run(row.Label));
        panel.Children.Add(title);
        if (row.Summary.Length > 0)
        {
            var summary = new TextBlock { Text = row.Summary, FontSize = UiTypography.Body, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 8) };
            summary.SetResourceReference(TextBlock.ForegroundProperty, "TextSecondary");
            panel.Children.Add(summary);
        }
        var dialog = new Window
        {
            Title = "同步冲突", Width = 460, SizeToContent = SizeToContent.Height, ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner, ShowInTaskbar = false,
        };
        dialog.Resources.MergedDictionaries.Add(_chromeColors);
        dialog.SetResourceReference(BackgroundProperty, "ToolbarBackground");
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 14, 0, 0) };
        void Add(string text, NativeSyncChoice choice)
        {
            var button = new Button { Content = text, Margin = new Thickness(4, 0, 0, 0), Tag = choice };
            button.SetResourceReference(StyleProperty, "MaterialSupportingAction");
            button.Click += (_, _) => { dialog.Close(); ViewModel.RequestSyncConflictResolution(row, choice); };
            buttons.Children.Add(button);
        }
        Add("保留本机", NativeSyncChoice.Local);
        Add("采用服务器", NativeSyncChoice.Remote);
        if (row.CanKeepBoth) Add("两边都要", NativeSyncChoice.Both);
        panel.Children.Add(buttons);
        dialog.Content = new Border { Padding = new Thickness(20, 16, 20, 14), Child = panel };
        return dialog;
    }
}
