using System.IO;
using System.Text.Json.Nodes;
using Notein_win.Services;
using Xunit;

namespace Notein_win.Tests;

public sealed class MojianLinkTests
{
    [Fact]
    public void SharedPredecessorsAndCanonicalLinksRoundTrip()
    {
        var path = Path.Combine(AppContext.BaseDirectory, "Fixtures", "mojian-links.json");
        var fixture = JsonNode.Parse(File.ReadAllText(path))!;
        foreach (var item in fixture["valid"]!.AsArray())
        {
            var target = new MojianLink(item!["notebook"]!.GetValue<string>(),
                item["section"]!.GetValue<string>(), item["page"]?.GetValue<string>());
            Assert.Equal(item["canonical"]!.GetValue<string>(), target.Encode());
            Assert.Equal(target, MojianLink.Parse(target.Encode()));
            Assert.Equal(target, MojianLink.Parse(item["legacy"]!.GetValue<string>()));
        }
        foreach (var item in fixture["invalid"]!.AsArray()) Assert.Null(MojianLink.Parse(item!.GetValue<string>()));
    }
}
