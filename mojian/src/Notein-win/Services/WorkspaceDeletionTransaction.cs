using System.IO;
using System.Text.Json;

namespace Notein_win.Services;

public static class WorkspaceDeletionTransaction
{
    public static void Execute(string root, IEnumerable<string> files, Action commit)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(root).BeginMutation();
        lock (WorkspaceFileGate.ForRoot(root)) ExecuteCore(root, files, commit);
    }

    private static void ExecuteCore(string root, IEnumerable<string> files, Action commit)
    {
        var directory = Path.Combine(root, ".mojian-deletions.previous", Guid.NewGuid().ToString("N"));
        var paths = files.Where(File.Exists).Select(path => Path.GetRelativePath(root, path)).Distinct().ToArray();
        Directory.CreateDirectory(directory);
        WorkspaceStore.AtomicWrite(Path.Combine(directory, "manifest.json"), JsonSerializer.Serialize(paths));
        try
        {
            foreach (var relative in paths)
            {
                var destination = Path.Combine(directory, "files", relative);
                Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
                File.Move(Path.Combine(root, relative), destination);
            }
            commit();
            // Without this mark a restart restores every staged file: the folder tree is the library, so a file moved
            // aside before the commit would otherwise look deleted.
            File.WriteAllText(Path.Combine(directory, Committed), string.Empty);
        }
        catch (Exception original)
        {
            try { Restore(root, directory, _ => true, startupRecovery: false); }
            catch (Exception rollback) { throw new IOException($"删除失败，恢复尚未完成。请保留恢复目录：{directory}", new AggregateException(original, rollback)); }
            throw;
        }
    }

    private const string Committed = "committed";

    /// <summary>Restores the files of deletions interrupted between staging and commit; run before reading the library.</summary>
    public static void RecoverInterrupted(string root)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(root).BeginMutation();
        lock (WorkspaceFileGate.ForRoot(root))
        {
            var parent = Path.Combine(root, ".mojian-deletions.previous");
            if (!Directory.Exists(parent)) return;
            foreach (var directory in Directory.EnumerateDirectories(parent).Where(directory => !File.Exists(Path.Combine(directory, Committed))))
            {
                Restore(root, directory, _ => true, startupRecovery: true);
                File.WriteAllText(Path.Combine(directory, Committed), string.Empty);
            }
        }
    }

    public static void Recover(string root, Func<string, bool> referenced)
    {
        using var mutation = NativeSyncMutationEpoch.ForRoot(root).BeginMutation();
        lock (WorkspaceFileGate.ForRoot(root)) RecoverCore(root, referenced);
    }

    private static void RecoverCore(string root, Func<string, bool> referenced)
    {
        var parent = Path.Combine(root, ".mojian-deletions.previous");
        if (!Directory.Exists(parent)) return;
        foreach (var directory in Directory.EnumerateDirectories(parent).OrderByDescending(Directory.GetCreationTimeUtc))
            Restore(root, directory, referenced, startupRecovery: true);
    }

    private static void Restore(string root, string directory, Func<string, bool> referenced, bool startupRecovery)
    {
        var manifest = Path.Combine(directory, "manifest.json");
        if (!File.Exists(manifest)) return;
        foreach (var relative in JsonSerializer.Deserialize<string[]>(File.ReadAllText(manifest)) ?? throw new IOException("删除恢复清单损坏"))
        {
            var target = Path.GetFullPath(Path.Combine(root, relative));
            if (!target.StartsWith(Path.GetFullPath(root).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
                throw new IOException("删除恢复清单路径无效");
            var backup = Path.Combine(directory, "files", relative);
            // Deletions from the v2 layout (before the commit mark existed) were completed long ago: restoring them
            // into a folder library resurrects deleted pages as a stray "notebooks" folder that sync then publishes.
            // An immediate rollback of a failed deletion still restores everything it just moved.
            if (startupRecovery && NativeSyncStorage.IsLegacy(relative.Replace('\\', '/'))) continue;
            if (!referenced(relative) || !File.Exists(backup) || File.Exists(target)) continue;
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(backup, target);
        }
    }
}
