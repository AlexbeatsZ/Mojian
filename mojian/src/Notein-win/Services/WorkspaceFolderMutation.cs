using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Notein_win.Services;

/// <summary>Reverse same-volume moves recorded before they execute. Renaming pending commits the batch.</summary>
internal sealed class WorkspaceFolderMutation(string root)
{
    private readonly string _pending = Pending(root);
    private int _sequence;
    private readonly string _deleted = Path.Combine(root, FolderNames.HiddenRoot, "structure-recovery", $"deletion-{Guid.NewGuid():N}");
    private sealed record Step(string From, string To, string? Created, string? File);

    internal TResult Run<TResult>(Func<TResult> action)
    {
        RequireReady(root);
        CreateDirectory(Path.GetDirectoryName(_pending)!);
        Directory.CreateDirectory(Checked(root, _pending));
        try
        {
            var result = action();
            Finish(root, _pending);
            return result;
        }
        catch (Exception error)
        {
            try { Recover(root); }
            catch (Exception rollback)
            {
                throw new IOException($"笔记目录恢复未完成，请保留 {_pending}", new AggregateException(error, rollback));
            }
            throw;
        }
    }

    internal void Remove(string path)
    {
        if (Exists(path)) Move(path, Slot());
    }

    internal void ArchiveDeleted(string path)
    {
        if (!Exists(path)) return;
        var backup = Path.Combine(_deleted, Relative(root, path));
        CreateDirectory(Path.GetDirectoryName(backup)!);
        Move(path, backup);
    }

    internal string Stage(string path)
    {
        var slot = Slot();
        Move(path, slot);
        return slot;
    }

    internal void ArchiveUnmanagedContents(IEnumerable<string> folders)
    {
        foreach (var folder in folders)
        {
            if (Directory.EnumerateFileSystemEntries(Checked(root, folder))
                .All(path => Path.GetFileName(path) == FolderNames.Descriptor)) continue;
            var archive = Path.Combine(root, FolderNames.HiddenRoot, "structure-recovery");
            CreateDirectory(archive);
            Move(folder, Path.Combine(archive, $"folder-{Guid.NewGuid():N}"));
        }
    }

    internal void CreateFolder(string path)
    {
        var prepared = Slot();
        Directory.CreateDirectory(prepared);
        Move(prepared, path, "directory");
    }

    /// <summary>The old canonical bytes become the ordinary previous version, inside the same transaction.</summary>
    internal void Replace(string path, string previous, ReadOnlySpan<byte> bytes)
    {
        var prepared = Slot();
        WritePrepared(prepared, bytes);
        if (Exists(path))
        {
            CreateDirectory(Path.GetDirectoryName(previous)!);
            Remove(previous);
            Move(path, previous);
        }
        Move(prepared, path, FileIdentity(prepared));
    }

    internal void Move(string from, string to, string? created = null)
    {
        Checked(root, from);
        Checked(root, to);
        if (!Exists(from) || Exists(to)) throw new IOException($"无法移动 {Path.GetFileName(from)} → {Path.GetFileName(to)}");
        var entry = new Step(Relative(root, from), Relative(root, to), created, created == null && File.Exists(from) ? FileIdentity(from) : null);
        var record = Path.Combine(_pending, $"{++_sequence:D10}.json");
        var temporary = Path.Combine(_pending, "record.tmp");
        WritePrepared(temporary, JsonSerializer.SerializeToUtf8Bytes(entry));
        DurableMove(temporary, record);
        DurableMove(from, to);
    }

    private string Slot() => Path.Combine(_pending, $"item-{Guid.NewGuid():N}");
    private void CreateDirectory(string path) => Directory.CreateDirectory(Checked(root, path));

    private static string Pending(string workspace) => Path.Combine(workspace, FolderNames.HiddenRoot, "structure-transaction", "pending");
    private static bool Exists(string path)
    {
        try { File.GetAttributes(path); return true; }
        catch (FileNotFoundException) { return false; }
        catch (DirectoryNotFoundException) { return false; }
    }

    internal static bool AdoptionRecoveryRequired(string root)
    {
        var directory = Path.Combine(root, FolderNames.HiddenRoot, FolderNames.DuplicateAdoption);
        return Exists(directory) && Directory.EnumerateFileSystemEntries(directory).Any();
    }

    internal static bool RecoveryRequired(string root) => Exists(Pending(root)) || AdoptionRecoveryRequired(root);

    internal static void RequireReady(string root)
    {
        if (Exists(Pending(root))) throw new IOException($"笔记目录恢复未完成，请保留 {Pending(root)}");
        if (AdoptionRecoveryRequired(root)) throw new IOException("复制页接纳尚未完成，请重新加载笔记库。");
    }

    internal static void Recover(string root)
    {
        if (!Exists(Pending(root))) return;
        var pending = Checked(root, Pending(root));
        foreach (var record in Directory.EnumerateFiles(pending, "*.json").Where(path => StepName.IsMatch(Path.GetFileName(path))).OrderDescending(StringComparer.Ordinal))
        {
            var step = JsonSerializer.Deserialize<Step>(File.ReadAllText(Checked(root, record))) ?? throw new IOException("笔记目录恢复日志损坏");
            var from = ResolveJournalPath(root, step.From);
            var to = ResolveJournalPath(root, step.To);
            if (Exists(to) && !Exists(from))
            {
                if (step.Created == "directory")
                {
                    if (Directory.EnumerateFileSystemEntries(to).Any()) throw new IOException($"恢复位置含有额外文件：{to}");
                }
                else if ((step.Created ?? step.File) is { } identity && identity != FileIdentity(to))
                {
                    throw new IOException($"恢复文件已被外部修改：{to}");
                }
                DurableMove(to, from);
            }
            else if (!Exists(from) || Exists(to))
            {
                // The other valid state is the original move never happened or has already been reversed.
                throw new IOException($"恢复路径与日志不符：{from} → {to}");
            }
            else if (step.File is { } expected && expected != FileIdentity(from))
                throw new IOException($"恢复文件已被外部修改：{from}");
            DurableMove(record, record + ".done");
        }
        Finish(root, pending);
    }

    private static readonly Regex StepName = new(@"^[0-9]{10}\.json$");
    private static readonly Regex StagedName = new(@"^(item-[0-9a-f]{32}|[0-9]{10}\.json(\.done)?|record\.tmp)$");
    private const string CleanupPlan = "cleanup.json";

    private static void Finish(string root, string pending)
    {
        var plan = Directory.EnumerateFileSystemEntries(pending)
            .Where(path => StagedName.IsMatch(Path.GetFileName(path)))
            .SelectMany(DisposablePaths)
            .Select(path => Relative(pending, path)).ToArray();
        var receipt = Checked(root, Path.Combine(pending, CleanupPlan));
        // A previously prepared cleanup plan can be left after interruption before the commit.
        // Rebuild it from the remaining staged entries after rollback.
        WritePrepared(receipt, JsonSerializer.SerializeToUtf8Bytes(plan));
        DurableMove(pending, Path.Combine(Path.GetDirectoryName(pending)!, $"cleanup-{Guid.NewGuid():N}"));
        Cleanup(root);
    }

    private static IEnumerable<string> DisposablePaths(string path)
    {
        var attributes = File.GetAttributes(path);
        if ((attributes & FileAttributes.ReparsePoint) != 0) yield break;
        if ((attributes & FileAttributes.Directory) != 0)
            foreach (var child in Directory.EnumerateFileSystemEntries(path).SelectMany(DisposablePaths)) yield return child;
        yield return path;
    }

    internal static void Cleanup(string root)
    {
        var parent = Path.GetDirectoryName(Pending(root))!;
        if (!Exists(parent)) return;
        try
        {
            foreach (var directory in Directory.EnumerateDirectories(Checked(root, parent), "cleanup-*"))
            {
                try { Prune(root, Checked(root, directory)); }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException or JsonException) { }
            }
        }
        catch (IOException) { } // Hidden committed staging can be retried on the next load.
        catch (UnauthorizedAccessException) { }
    }

    private static void Prune(string root, string directory)
    {
        var receipt = Checked(root, Path.Combine(directory, CleanupPlan));
        if (!File.Exists(receipt)) return;
        foreach (var relative in JsonSerializer.Deserialize<string[]>(File.ReadAllText(receipt)) ?? [])
        {
            if (!StagedName.IsMatch(relative.Split('/')[0])) throw new IOException("无效的笔记目录清理路径");
            try
            {
                var path = Resolve(directory, relative);
                if (Directory.Exists(path)) Directory.Delete(path);
                else File.Delete(path);
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }
        if (Directory.EnumerateFileSystemEntries(directory).Any(path => path != receipt)) return;
        File.Delete(receipt);
        Directory.Delete(directory);
    }

    private static string Relative(string root, string path) => Path.GetRelativePath(root, path).Replace(Path.DirectorySeparatorChar, '/');
    private static string Checked(string root, string path) => Resolve(root, Relative(root, path));

    private static string ResolveJournalPath(string root, string relative)
    {
        var path = Resolve(root, relative);
        var parts = relative.Split('/');
        var allowed = parts[0] == FolderNames.HiddenRoot
            ? parts.Length > 1 && (parts[1] is "assets" or "pending" or "previous" or "structure-recovery" or NativeSyncStorage.EmptyLibraryMarkerName or "empty-library.previous" ||
                (parts.Length > 3 && parts[1] == "structure-transaction" && parts[2] == "pending" && parts[3].StartsWith("item-", StringComparison.Ordinal)))
            : !parts[0].StartsWith('.') && !NativeSyncStorage.IsLegacy(relative);
        if (!allowed) throw new IOException("无效的笔记目录恢复路径");
        return path;
    }

    private static readonly Regex ReservedDevice = new(
        @"^(CON|PRN|AUX|NUL|COM[0-9¹²³]|LPT[0-9¹²³])(?:\.|$)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    private static string Resolve(string root, string relative)
    {
        var path = root;
        foreach (var component in relative.Split('/'))
        {
            if (component is "" or "." or ".." || component.EndsWith('.') || component.EndsWith(' ') ||
                component.Any(c => c < 0x20 || c is '\\' or ':' or '*' or '?' or '"' or '<' or '>' or '|') ||
                ReservedDevice.IsMatch(component))
                throw new IOException("无效的笔记目录恢复路径");
            path = Path.Combine(path, component);
            if (Exists(path) && (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0)
                throw new IOException($"恢复路径含符号链接：{path}");
        }
        return path;
    }

    private static void WritePrepared(string path, ReadOnlySpan<byte> bytes)
    {
        var copy = bytes.ToArray();
        NativeSyncStorage.RetryLock(() =>
        {
            using var stream = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.None);
            stream.Write(copy);
            stream.Flush(flushToDisk: true);
        });
    }

    internal static void DurableMove(string from, string to, bool replaceExisting = false)
    {
        NativeSyncStorage.RetryLock(() =>
        {
            if (OperatingSystem.IsWindows())
            {
                // Keep the operation on the same volume and request write-through from the filesystem.
                const uint replace = 1, writeThrough = 8;
                if (!MoveFileEx(ExtendedPath(from), ExtendedPath(to), writeThrough | (replaceExisting ? replace : 0)))
                    throw new IOException($"无法移动 {from} → {to}", new Win32Exception(Marshal.GetLastWin32Error()));
            }
            else if (Directory.Exists(from)) Directory.Move(from, to);
            else File.Move(from, to, replaceExisting);
        });
    }

    private static string ExtendedPath(string path)
    {
        var full = Path.GetFullPath(path);
        if (full.StartsWith(@"\\?\", StringComparison.Ordinal)) return full;
        return full.StartsWith(@"\\", StringComparison.Ordinal) ? @"\\?\UNC\" + full[2..] : @"\\?\" + full;
    }

    private static string FileIdentity(string path)
    {
        using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        if (OperatingSystem.IsWindows() && GetFileInformationByHandle(stream.SafeFileHandle, out var identity))
            return $"{stream.Length}:{identity.Volume}:{identity.IndexHigh}:{identity.IndexLow}";
        return Convert.ToHexString(SHA256.HashData(stream));
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FileInformation
    {
        public uint Attributes;
        public System.Runtime.InteropServices.ComTypes.FILETIME Creation, Access, Write;
        public uint Volume, SizeHigh, SizeLow, Links, IndexHigh, IndexLow;
    }

    [DllImport("kernel32.dll", EntryPoint = "MoveFileExW", CharSet = CharSet.Unicode, SetLastError = true, ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool MoveFileEx(string from, string to, uint flags);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetFileInformationByHandle(Microsoft.Win32.SafeHandles.SafeFileHandle file, out FileInformation info);
}
