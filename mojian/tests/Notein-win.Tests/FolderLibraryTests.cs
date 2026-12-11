using System.IO;
using System.Text.Json.Nodes;
using Notein_win.Services;
using Xunit;

namespace Notein_win.Tests;

public sealed class FolderLibraryTests
{
    [Fact]
    public void GeneratedNamesFitFilesBackupsAndSync()
    {
        var fixture = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "Fixtures", "folder-library.json")))!;
        foreach (var item in fixture["names"]!.AsArray())
            Assert.Equal(item!["name"]!.GetValue<string>(), FolderNames.Storable(item["title"]!.GetValue<string>()));
        using var root = new DirectoryFixture();
        Directory.CreateDirectory(Path.Combine(root.Path, ".mojian"));
        foreach (var item in fixture["generatedPaths"]!.AsArray())
        {
            var text = item!["text"]!.GetValue<string>();
            var title = string.Concat(Enumerable.Repeat(text, item["repeat"]!.GetValue<int>()));
            var suffix = item["suffix"]!.GetValue<string>();
            var taken = new HashSet<string>();
            var counts = item["expectedStemRepeats"]!.AsArray();
            for (var i = 0; i < counts.Count; i++)
            {
                var name = FolderNames.Unique(FolderNames.Storable(title), suffix, taken);
                var expected = string.Concat(Enumerable.Repeat(text, counts[i]!.GetValue<int>())) + (i == 0 ? "" : $" ({i + 1})") + suffix;
                Assert.Equal(expected, name);
                Assert.True(FolderNames.Represents(name, title, suffix));
                Assert.True(NativeSyncStorage.ValidPath($"Book/{name}"));
                var file = Path.Combine(root.Path, "Book", name);
                WorkspaceStore.AtomicWrite(file, "old");
                WorkspaceStore.AtomicWrite(file, "new");
                Assert.Equal("old", File.ReadAllText(WorkspaceStore.PreviousPath(file)));
                Assert.Equal("new", File.ReadAllText(file));
            }
        }
        Assert.False(FolderNames.Represents("note (999999999999).mojian", "note", ".mojian"));
        Assert.True(FolderNames.Represents("note (999999999999).mojian", "note (999999999999)", ".mojian"));
    }

    private sealed class DirectoryFixture : IDisposable
    {
        public string Path { get; } = Directory.CreateDirectory(System.IO.Path.Combine(System.IO.Path.GetTempPath(),
            ".agents", $"mojian-names-{Guid.NewGuid():N}")).FullName;
        public void Dispose() => Directory.Delete(Path, recursive: true);
    }
}
