using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Xml.Linq;

namespace Notein_win.Services;

public static class XlsxPreviewService
{
    private static readonly XNamespace SpreadsheetNs = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static readonly XNamespace RelationshipsNs = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static readonly XNamespace PackageRelationshipsNs = "http://schemas.openxmlformats.org/package/2006/relationships";

    public static List<List<string>> ReadFirstSheet(string path, int maxRows = 12, int maxColumns = 8)
    {
        using var archive = ZipFile.OpenRead(path);
        var sharedStrings = ReadSharedStrings(archive);
        var workbook = LoadXml(archive, "xl/workbook.xml");
        var firstSheet = workbook.Root?.Element(SpreadsheetNs + "sheets")?.Elements(SpreadsheetNs + "sheet").FirstOrDefault()
            ?? throw new InvalidDataException("工作簿没有工作表。");
        var relationshipId = (string?)firstSheet.Attribute(RelationshipsNs + "id")
            ?? throw new InvalidDataException("工作表关系无效。");
        var relationships = LoadXml(archive, "xl/_rels/workbook.xml.rels");
        var target = relationships.Root?.Elements(PackageRelationshipsNs + "Relationship")
            .FirstOrDefault(item => (string?)item.Attribute("Id") == relationshipId)?.Attribute("Target")?.Value
            ?? throw new InvalidDataException("找不到第一个工作表文件。");
        var worksheetPath = NormalizeZipPath("xl", target);
        var worksheet = LoadXml(archive, worksheetPath);
        var result = new List<List<string>>();
        foreach (var row in worksheet.Descendants(SpreadsheetNs + "row").Take(maxRows))
        {
            var values = Enumerable.Repeat(string.Empty, maxColumns).ToList();
            foreach (var cell in row.Elements(SpreadsheetNs + "c"))
            {
                var reference = (string?)cell.Attribute("r") ?? string.Empty;
                var column = ColumnIndex(reference);
                if (column < 0 || column >= maxColumns) continue;
                var type = (string?)cell.Attribute("t");
                var raw = cell.Element(SpreadsheetNs + "v")?.Value ?? cell.Element(SpreadsheetNs + "is")?.Element(SpreadsheetNs + "t")?.Value ?? string.Empty;
                values[column] = type == "s" && int.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var index) && index >= 0 && index < sharedStrings.Count
                    ? sharedStrings[index]
                    : raw;
            }
            result.Add(values);
        }
        return result.Count == 0 ? new List<List<string>> { new() { "（空工作表）" } } : result;
    }

    private const long MaxEntryBytes = 16L * 1024 * 1024;
    private static readonly System.Xml.XmlReaderSettings SafeXmlSettings = new()
    {
        DtdProcessing = System.Xml.DtdProcessing.Prohibit,
        XmlResolver = null,
        MaxCharactersInDocument = MaxEntryBytes,
        MaxCharactersFromEntities = 1024,
    };

    private sealed class BoundedReadStream(Stream inner, long limit) : Stream
    {
        private long _remaining = limit;
        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        public override int Read(byte[] buffer, int offset, int count)
        {
            if (_remaining <= 0) throw new InvalidDataException("电子表格内容过大。");
            var read = inner.Read(buffer, offset, (int)Math.Min(count, _remaining));
            _remaining -= read;
            return read;
        }
        protected override void Dispose(bool disposing) { if (disposing) inner.Dispose(); base.Dispose(disposing); }
    }

    private static List<string> ReadSharedStrings(ZipArchive archive)
    {
        var entry = archive.GetEntry("xl/sharedStrings.xml");
        if (entry == null) return new List<string>();
        if (entry.Length > MaxEntryBytes) throw new InvalidDataException("电子表格共享字符串过大。");
        using var stream = new BoundedReadStream(entry.Open(), MaxEntryBytes);
        using var reader = System.Xml.XmlReader.Create(stream, SafeXmlSettings);
        var document = XDocument.Load(reader);
        return document.Descendants(SpreadsheetNs + "si")
            .Take(20_000)
            .Select(item => string.Concat(item.Descendants(SpreadsheetNs + "t").Select(text => text.Value)))
            .ToList();
    }

    private static XDocument LoadXml(ZipArchive archive, string path)
    {
        var entry = archive.GetEntry(path.Replace('\\', '/')) ?? throw new InvalidDataException($"缺少 {path}。");
        if (entry.Length > MaxEntryBytes) throw new InvalidDataException($"电子表格部件过大：{path}");
        using var stream = new BoundedReadStream(entry.Open(), MaxEntryBytes);
        using var reader = System.Xml.XmlReader.Create(stream, SafeXmlSettings);
        return XDocument.Load(reader);
    }

    private static string NormalizeZipPath(string root, string target)
    {
        if (target.StartsWith('/')) return target.TrimStart('/');
        var pieces = new List<string>(root.Split('/', StringSplitOptions.RemoveEmptyEntries));
        foreach (var piece in target.Split('/', StringSplitOptions.RemoveEmptyEntries))
        {
            if (piece == ".." && pieces.Count > 0) pieces.RemoveAt(pieces.Count - 1);
            else if (piece != ".") pieces.Add(piece);
        }
        return string.Join('/', pieces);
    }

    private static int ColumnIndex(string reference)
    {
        var value = 0;
        var found = false;
        foreach (var character in reference)
        {
            if (!char.IsLetter(character)) break;
            found = true;
            value = value * 26 + (char.ToUpperInvariant(character) - 'A' + 1);
        }
        return found ? value - 1 : -1;
    }
}
