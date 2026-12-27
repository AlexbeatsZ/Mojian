using System.IO;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Notein_win.Services;

internal static class NativeSyncStorage
{
    internal static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { PropertyNameCaseInsensitive = true };
    // v2 layout: clients no longer create it, but its tombstones stay in the server manifest.
    /// <summary>v2 names retired by the folder library: a v3 client never uploads, receives or deletes them.</summary>
    public static bool IsLegacy(string path) => LegacyPath.IsMatch(path);
    private static readonly Regex LegacyPath = new(@"^(library\.json|notebooks/[A-Za-z0-9_-][A-Za-z0-9._-]*/(pages/[A-Za-z0-9_-][A-Za-z0-9._-]*\.json|assets/[A-Za-z0-9_-][A-Za-z0-9._-]*/[A-Za-z0-9_-][A-Za-z0-9._-]*))\z", RegexOptions.CultureInvariant);
    private static readonly Regex Reserved = new(@"^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(?:\.|$)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static bool StorableName(string part) => part.Length is > 0 and <= 240 && part is not ("." or "..") &&
        !part.Any(character => character < 0x20 || character == 0x7f || "\\:*?\"<>|".Contains(character)) &&
        !part.EndsWith('.') && !part.EndsWith(' ') && !Reserved.IsMatch(part);

    /// <summary>The folder-library v3 path policy, identical to sync-server/protocol.mjs.</summary>
    internal static bool ValidPath(string path)
    {
        if (string.IsNullOrEmpty(path) || path.Length >= 1000 || !path.IsNormalized(System.Text.NormalizationForm.FormC) ||
            path.Contains('\r') || path.Contains('\n') ||
            path.EndsWith(".previous", StringComparison.Ordinal) || path.EndsWith(".tmp", StringComparison.Ordinal) ||
            path.Contains(".tmp-", StringComparison.Ordinal) || path.Contains("-sync-conflict-", StringComparison.Ordinal)) return false;
        var parts = path.Split('/');
        if (!parts.All(StorableName)) return false;
        if (LegacyPath.IsMatch(path)) return true;
        if (parts[0] == ".mojian") return parts.Length <= 4 && (parts.Length < 2 || parts[1] == "assets");
        return parts.Take(parts.Length - 1).All(part => !part.StartsWith('.')) &&
            (!parts[^1].StartsWith('.') || parts[^1] == FolderNames.Descriptor);
    }

    /// <summary>Files that may exist on the server: pages, folder descriptors and page assets (legacy names only as tombstones).</summary>
    internal static bool IsLibraryFile(string path) => path.EndsWith(FolderNames.PageExtension, StringComparison.Ordinal) ||
        path.EndsWith("/" + FolderNames.Descriptor, StringComparison.Ordinal) ||
        (path.StartsWith(".mojian/assets/", StringComparison.Ordinal) && path.Split('/').Length == 4);

    internal static bool ValidHash(string? hash) => hash == null || hash == NativeSyncIdentity.Directory ||
        Regex.IsMatch(hash, "\\A[a-f0-9]{64}\\z", RegexOptions.CultureInvariant);

    /// <summary>Device-local or temporary names that never synchronize and are not reported (hidden state, copies in flight).</summary>
    internal static bool IsExcluded(string path)
    {
        var parts = path.Split('/');
        if (parts[0] == ".mojian" && (parts.Length < 2 || parts[1] != "assets")) return parts.Length > 1;
        return parts.Any(part => part is ".mojian-sync" or ".DS_Store" or "desktop.ini" or "Thumbs.db" ||
            (part.StartsWith('.') && part != FolderNames.Descriptor && part != ".mojian") ||
            part.EndsWith(".previous", StringComparison.OrdinalIgnoreCase) || part.EndsWith(".tmp", StringComparison.OrdinalIgnoreCase) ||
            part.Contains(".tmp-", StringComparison.Ordinal) || part.Contains("-sync-conflict-", StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>Why an item that is neither excluded nor valid cannot synchronize, or null when it can.</summary>
    internal static string? Failure(string path, bool directory)
    {
        if (IsExcluded(path)) return null;
        if (!ValidPath(path)) return "名称含有 \\ : * ? \" < > | 或以空格、句点结尾，其他设备无法保存";
        if (!directory && !IsLibraryFile(path)) return "不是墨笺页面或附件，未同步";
        return null;
    }

    internal static bool ValidId(string id) => !string.IsNullOrEmpty(id) && Regex.IsMatch(id, "\\A[A-Za-z0-9_-]{16,80}\\z", RegexOptions.CultureInvariant);
    internal static T Read<T>(string path)
    {
        try { return JsonSerializer.Deserialize<T>(File.ReadAllBytes(path), Json) ?? throw new IOException("同步记录损坏，请保留目录并恢复备份"); }
        catch (JsonException error) { throw new IOException("同步记录损坏，请保留目录并恢复备份", error); }
    }
    internal static void Save<T>(string path, T value) => Write(path, JsonSerializer.SerializeToUtf8Bytes(value, Json));
    internal static bool IsTransientLock(Exception error)
    {
        if (error is UnauthorizedAccessException) return true;
        var win32 = (error.InnerException as System.ComponentModel.Win32Exception)?.NativeErrorCode ?? (error.HResult & 0xFFFF);
        return win32 is 5 or 32 or 33 or 1175 or 1176 or 1177;
    }

    internal static void RetryLock(Action action, int budgetMs = 3000)
    {
        var clock = System.Diagnostics.Stopwatch.StartNew();
        for (var attempt = 0; ; attempt++)
        {
            try { action(); return; }
            catch (Exception error) when ((error is IOException or UnauthorizedAccessException) && IsTransientLock(error) && clock.ElapsedMilliseconds < budgetMs)
            { Thread.Sleep(Math.Min(250, 20 << Math.Min(attempt, 4))); }
        }
    }

    internal static void Write(string target, byte[] bytes)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        var temporary = Path.Combine(Path.GetDirectoryName(target)!, $".mojian-{Guid.NewGuid():N}.tmp");
        try
        {
            using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            { output.Write(bytes); output.Flush(true); }
            RetryLock(() => File.Move(temporary, target, true));
        }
        finally { if (File.Exists(temporary)) RetryLock(() => File.Delete(temporary)); }
    }
    internal static string? Hash(string path)
    {
        try
        {
            using var input = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            return Convert.ToHexString(SHA256.HashData(input)).ToLowerInvariant();
        }
        catch (FileNotFoundException) { return null; }
        catch (DirectoryNotFoundException) { return null; }
    }
    internal static void CopyDurable(string source, string target)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        var temporary = Path.Combine(Path.GetDirectoryName(target)!, $".mojian-{Guid.NewGuid():N}.tmp");
        try
        {
            using (var input = new FileStream(source, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
            using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            { input.CopyTo(output); output.Flush(true); }
            RetryLock(() => File.Move(temporary, target, true));
        }
        finally { if (File.Exists(temporary)) RetryLock(() => File.Delete(temporary)); }
    }
    internal static void NoLinks(string root)
    {
        for (var directory = new DirectoryInfo(root); directory != null; directory = directory.Parent)
            if (directory.Exists && (directory.Attributes & FileAttributes.ReparsePoint) != 0) throw new IOException("同步目录不能经过链接或目录联接");
    }
    internal const string EmptyLibraryMarkerName = "empty-library";
    internal const string EmptyLibraryMarkerContent = "empty-v3\n";
    internal static string EmptyLibraryMarker(string root) => Path.Combine(root, FolderNames.HiddenRoot, EmptyLibraryMarkerName);

    internal static bool HasVisibleFolders(string root) =>
        Directory.EnumerateDirectories(root).Any(path => !Path.GetFileName(path).StartsWith('.'));

    internal static void ClearEmptyMarker(string root)
    {
        var marker = EmptyLibraryMarker(root);
        if (File.Exists(marker))
        {
            NoLinks(Path.GetDirectoryName(marker)!);
            File.Delete(marker);
        }
    }

    internal static bool WasEmptiedLocally(string root)
    {
        var marker = EmptyLibraryMarker(root);
        NoLinks(Path.GetDirectoryName(marker)!);
        return File.Exists(marker) && !File.GetAttributes(marker).HasFlag(FileAttributes.ReparsePoint) &&
            new FileInfo(marker).Length == EmptyLibraryMarkerContent.Length && File.ReadAllText(marker) == EmptyLibraryMarkerContent;
    }

    internal static bool HasEmptyCheckpoint(string root)
    {
        var directory = Path.Combine(root, ".mojian-sync");
        var checkpoint = Path.Combine(directory, "state.json");
        if (!File.Exists(Path.Combine(root, ".mojian-native-workspace")) || !File.Exists(checkpoint) ||
            File.Exists(Path.Combine(directory, "incoming.json")) || File.Exists(Path.Combine(directory, "deferred-incoming.json"))) return false;
        try
        {
            NoLinks(directory);
            if (File.GetAttributes(checkpoint).HasFlag(FileAttributes.ReparsePoint) ||
                File.GetAttributes(Path.Combine(root, ".mojian-native-workspace")).HasFlag(FileAttributes.ReparsePoint)) return false;
            var state = Read<NativeSyncState>(checkpoint);
            if (state.Format != 1 || !ValidId(state.DeviceId) || string.IsNullOrEmpty(state.WorkspaceId) ||
                state.Files == null || state.ConflictDirectory != null) return false;
            ValidateEntries(state.Files, state.Revision);
            var paths = state.Files.Where(pair => !IsLegacy(pair.Key) && !pair.Key.StartsWith('.'));
            return paths.Any(pair => !pair.Key.Contains('/') && pair.Value.Hash == null) &&
                paths.All(pair => pair.Value.Hash == null);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException or ArgumentException)
        {
            return false;
        }
    }

    internal static string DeferredDuplicatePath(string root) =>
        Path.Combine(root, FolderNames.HiddenRoot, "deferred-duplicates.json");

    internal static Dictionary<string, string> ReadDeferredDuplicates(string root)
    {
        var path = DeferredDuplicatePath(root);
        return File.Exists(path) ? Read<Dictionary<string, string>>(path) : new();
    }

    /// <summary>One item below the library root; <c>Failure</c> explains why it is skipped (Syncthing's failed items).</summary>
    internal sealed record Item(string Path, bool Directory, string? Failure);

    /// <summary>
    /// Every library item, folders included. Links, nested Syncthing folders and unreadable entries are reported as
    /// failed items and skipped; they never stop the rest of the library from synchronizing.
    /// </summary>
    internal static IEnumerable<Item> EnumerateItems(string root, string relative = "", Dictionary<string, string>? deferredDuplicates = null)
    {
        if (relative.Length == 0) WorkspaceFolderMutation.RequireReady(root);
        deferredDuplicates ??= ReadDeferredDuplicates(root);
        string[] entries;
        string? unreadable = null;
        try { entries = Directory.EnumerateFileSystemEntries(System.IO.Path.Combine(root, relative)).ToArray(); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { entries = []; unreadable = error.Message; }
        if (unreadable != null) { yield return new(relative, true, "无法读取此文件夹：" + unreadable); yield break; }
        foreach (var entry in entries)
        {
            var name = System.IO.Path.GetFileName(entry);
            var path = relative.Length == 0 ? name : relative + "/" + name;
            if (IsExcluded(path)) continue;
            if (deferredDuplicates.TryGetValue(path, out var asset))
            {
                yield return new(path, false, $"复制页等待附件同步：{asset}");
                continue;
            }
            FileAttributes? attributes = null;
            string? failure = null;
            try { attributes = File.GetAttributes(entry); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { failure = error.Message; }
            if (attributes == null) { yield return new(path, false, "无法读取：" + failure); continue; }
            var directory = (attributes.Value & FileAttributes.Directory) != 0;
            if ((attributes.Value & FileAttributes.ReparsePoint) != 0) { yield return new(path, directory, "链接或目录联接不同步，已跳过"); continue; }
            if (directory && (File.Exists(System.IO.Path.Combine(entry, ".stfolder")) || Directory.Exists(System.IO.Path.Combine(entry, ".stfolder"))))
            { yield return new(path, true, "此文件夹由 Syncthing 管理，已跳过"); continue; }
            yield return new(path, directory, Failure(path, directory));
            if (directory) foreach (var child in EnumerateItems(root, path, deferredDuplicates)) yield return child;
        }
    }

    internal static void ValidateEntries(Dictionary<string, SyncEntry> entries, long revision)
    {
        if (entries == null || revision < 0 || revision > 9007199254740991L) throw new IOException("同步版本无效");
        // Like Syncthing, a tombstone keeps its exact spelling; only items that exist must be unique ignoring case.
        var live = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var pair in entries)
            if (!ValidPath(pair.Key) || pair.Value == null || !ValidHash(pair.Value.Hash) || pair.Value.Version <= 0 || pair.Value.Version > revision ||
                (pair.Value.Hash != null && !live.Add(pair.Key)))
                throw new IOException("同步记录包含无效或冲突路径：" + pair.Key);
    }
}
