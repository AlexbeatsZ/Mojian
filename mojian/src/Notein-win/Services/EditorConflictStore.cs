using System.IO;
using System.Text.Json.Nodes;

namespace Notein_win.Services;

/// <summary>
/// Versions an editor save displaced (docs/design/folder-library.md "Editor save conflicts"). A save never refuses: when
/// the page file changed under the editor, the editor's version is saved and the replaced one is kept here until the
/// user chooses in the conflict review, like a Syncthing conflict copy. Kept under .mojian-sync, which never syncs.
/// </summary>
public sealed class EditorConflictStore(string root)
{
    private static readonly object Gate = new();
    private readonly string _directory = Path.Combine(root, ".mojian-sync", "editor-conflicts");

    public sealed record Record(string Path, string Other, string Folder);

    /// <summary>Keeps the current bytes of <paramref name="page"/> as the displaced version; an earlier one is merged in.</summary>
    public void Preserve(string relativePath, string page)
    {
        RequireInside(relativePath);
        lock (Gate)
        {
            var existing = Records().FirstOrDefault(item => item.Path == relativePath);
            var folder = existing?.Folder ?? System.IO.Path.Combine(_directory, Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(folder);
            var other = System.IO.Path.Combine(folder, "other" + FolderNames.PageExtension);
            var staged = System.IO.Path.Combine(folder, "other.tmp");
            if (existing == null) File.Copy(page, staged, overwrite: true);
            else File.WriteAllText(staged, NativeSyncMerge.Union(Read(other), Read(page)).ToJsonString());
            File.Move(staged, other, overwrite: true);
            File.WriteAllText(System.IO.Path.Combine(folder, "record.json"),
                new JsonObject { ["path"] = relativePath, ["createdAt"] = DateTimeOffset.UtcNow.ToString("O") }.ToJsonString());
        }
    }

    public IReadOnlyList<Record> Records()
    {
        lock (Gate)
        {
            if (!Directory.Exists(_directory)) return [];
            return Directory.EnumerateDirectories(_directory).Select(folder =>
            {
                try
                {
                    var path = JsonNode.Parse(File.ReadAllText(System.IO.Path.Combine(folder, "record.json")))?["path"]?.GetValue<string>();
                    var other = System.IO.Path.Combine(folder, "other" + FolderNames.PageExtension);
                    return path != null && Inside(path) && File.Exists(other) ? new Record(path, other, folder) : null;
                }
                catch (Exception error) when (error is IOException or System.Text.Json.JsonException or InvalidOperationException) { return null; }
            }).OfType<Record>().OrderBy(item => item.Path, StringComparer.Ordinal).ToList();
        }
    }

    public bool Contains(string path) => Records().Any(item => item.Path == path);

    public string Signature() => string.Join("|", Records().Select(item => $"{item.Path}:{new FileInfo(item.Other).Length}:{File.GetLastWriteTimeUtc(item.Other).Ticks}"));

    /// <summary>Review items: this device's page file against the displaced version.</summary>
    public IReadOnlyList<NativeSyncConflictItem> Items() => Records().Select(record =>
    {
        var local = System.IO.Path.Combine(root, record.Path);
        string? l = File.Exists(local) ? local : null;
        NativeSyncMerge.Summary? summary = null;
        if (l != null && new FileInfo(l).Length <= MergeLimit && new FileInfo(record.Other).Length <= MergeLimit)
            try { summary = NativeSyncMerge.Summarize(Read(l), Read(record.Other)); }
            catch (Exception error) when (error is System.Text.Json.JsonException or InvalidOperationException) { }
        return new NativeSyncConflictItem(record.Path, l == null ? "add" : "modify", l, record.Other, summary?.LocalOnly, summary?.RemoteOnly, summary?.Changed);
    }).ToList();

    /// <summary>
    /// Applies a choice (inside the incoming-application barrier, which reloads the open page): Local keeps the page
    /// file, Remote restores the displaced version, Both keeps every item of the two.
    /// </summary>
    public void Resolve(string path, NativeSyncChoice choice)
    {
        lock (Gate)
        {
            var record = Records().FirstOrDefault(item => item.Path == path);
            if (record == null) return;
            var page = ResolveSafe(path);
            var staged = page + ".mojian-conflict.tmp";
            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(page)!);
            switch (choice)
            {
                case NativeSyncChoice.Remote:
                    NativeSyncStorage.CopyDurable(record.Other, staged);
                    NativeSyncStorage.RetryLock(() => File.Move(staged, page, overwrite: true));
                    break;
                case NativeSyncChoice.Both:
                    if (!File.Exists(page)) throw new IOException("本机页面已不存在，无法保留两边");
                    NativeSyncStorage.Write(staged, System.Text.Encoding.UTF8.GetBytes(NativeSyncMerge.Union(Read(page), Read(record.Other)).ToJsonString()));
                    NativeSyncStorage.RetryLock(() => File.Move(staged, page, overwrite: true));
                    break;
            }
            Directory.Delete(record.Folder, recursive: true);
        }
    }

    private string ResolveSafe(string path)
    {
        RequireInside(path);
        var fullRoot = System.IO.Path.GetFullPath(root).TrimEnd(System.IO.Path.DirectorySeparatorChar, System.IO.Path.AltDirectorySeparatorChar) + System.IO.Path.DirectorySeparatorChar;
        var target = System.IO.Path.GetFullPath(System.IO.Path.Combine(root, path.Replace('/', System.IO.Path.DirectorySeparatorChar)));
        if (!target.StartsWith(fullRoot, StringComparison.OrdinalIgnoreCase)) throw new ArgumentException($"冲突路径越界：{path}");
        NativeSyncStorage.NoLinks(System.IO.Path.GetDirectoryName(target)!);
        return target;
    }

    private const long MergeLimit = 24L * 1024 * 1024;
    private static JsonObject Read(string file) => JsonNode.Parse(File.ReadAllBytes(file)) as JsonObject ?? throw new System.Text.Json.JsonException("页面不是 JSON 对象");
    private static bool Inside(string path) => !string.IsNullOrEmpty(path) && !path.Contains('\\') && !path.Contains(':') &&
        !path.StartsWith('/') && path.Split('/').All(part => part.Length > 0 && part != "." && part != "..") &&
        NativeSyncStorage.ValidPath(path);
    private static void RequireInside(string path) { if (!Inside(path)) throw new ArgumentException($"冲突路径无效：{path}"); }
}
