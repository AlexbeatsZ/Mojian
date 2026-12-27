using System.IO;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Media.Imaging;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.Wpf;

namespace Notein_win.Services;

/// <summary>Offline, display-only Markdown/TeX/Mermaid raster cache. Source remains editable text.</summary>
internal static class MarkdownTextRenderer
{
    internal sealed record Preview(BitmapSource Bitmap, double Width, double Height);
    private static readonly Dictionary<string, Preview> Cache = [];
    private static readonly Dictionary<string, Task<Preview?>> Pending = [];
    private static long _cacheBytes;
    private const long CacheBudget = 64L * 1024 * 1024;
    private static readonly SemaphoreSlim Serial = new(1, 1);
    private static WebView2? _web;
    private static Window? _host;
    private static Task? _initializing;
    private static bool _exitHooked;
    private static long _sequence;
    public static bool Supports(string? source) => !string.IsNullOrEmpty(source) &&
        (source.Contains('*') || source.Contains('_') || source.Contains('`') || source.Contains('|') || source.Contains("~~") || source.Contains('$') || source.Contains(@"\(") || source.Contains(@"\[") ||
            Regex.IsMatch(source, @"(?m)(^#{1,6} |^[-*>] |^\d+\. |^```|\*\*|__|\[[^\]]+\]\(|^\|)"));
    private static string Key(string source, double width, double font, bool dark) => $"{width}/{font}/{dark}/{source}";
    public static Preview? Cached(string source, double width, double font, bool dark) => Cache.GetValueOrDefault(Key(source, width, font, dark));

    public static Task<Preview?> Render(string source, double width, double font, bool dark)
    {
        if (!Supports(source)) return Task.FromResult<Preview?>(null);
        var key = Key(source, width, font, dark);
        if (Cache.TryGetValue(key, out var preview)) return Task.FromResult<Preview?>(preview);
        if (Pending.TryGetValue(key, out var pending)) return pending;
        return Pending[key] = RenderCore(key, source, width, font, dark);
    }
    public static void Close()
    {
        Serial.Wait();
        try
        {
            _web?.Dispose(); _web = null;
            _host?.Close(); _host = null;
            _initializing = null;
        }
        finally { Serial.Release(); }
    }
    private static async Task Initialize()
    {
        try
        {
            _web = new WebView2();
            _host = new Window { Content = _web, Width = 2100, Height = 1000, Left = -32000, Top = -32000,
                ShowInTaskbar = false, ShowActivated = false, WindowStyle = WindowStyle.None };
            var loaded = new TaskCompletionSource();
            _web.Loaded += (_, _) => loaded.TrySetResult();
            _host.Show();
            _host.UpdateLayout();
            await loaded.Task.WaitAsync(TimeSpan.FromSeconds(10));
            var profile = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Mojian", "text-renderer");
            var assetsDir = Path.Combine(profile, "assets");
            var environment = await CoreWebView2Environment.CreateAsync(null, profile);
            await _web.EnsureCoreWebView2Async(environment);
            _web.CoreWebView2.Settings.AreDefaultContextMenusEnabled = false;
            _web.CoreWebView2.Settings.AreDevToolsEnabled = false;
            _web.CoreWebView2.NewWindowRequested += (_, args) => args.Handled = true;
            _web.CoreWebView2.AddWebResourceRequestedFilter("*", CoreWebView2WebResourceContext.All);
            _web.CoreWebView2.WebResourceRequested += (_, args) => {
                if (!string.Equals(args.Request.Uri, "https://mojian-renderer.invalid/renderer.html", StringComparison.Ordinal) &&
                    !args.Request.Uri.StartsWith("data:", StringComparison.OrdinalIgnoreCase) &&
                    !args.Request.Uri.StartsWith("blob:", StringComparison.OrdinalIgnoreCase))
                    args.Response = environment.CreateWebResourceResponse(new MemoryStream(), 403, "Offline renderer", "");
            };
            var ready = new TaskCompletionSource();
            void Loaded(object? sender, CoreWebView2NavigationCompletedEventArgs args) {
                if (args.IsSuccess) ready.TrySetResult(); else ready.TrySetException(new IOException("文本渲染器未能加载"));
            }
            _web.NavigationCompleted += Loaded;
            // NavigateToString is limited to 2 MiB. A virtual local host serves only the isolated asset folder.
            Directory.CreateDirectory(assetsDir);
            var html = Path.Combine(assetsDir, "renderer.html");
            using (var input = typeof(MarkdownTextRenderer).Assembly.GetManifestResourceStream("Mojian.TextRenderer.html")!)
            using (var output = File.Create(html)) await input.CopyToAsync(output);
            _web.CoreWebView2.SetVirtualHostNameToFolderMapping("mojian-renderer.invalid", assetsDir, CoreWebView2HostResourceAccessKind.DenyCors);
            // Only our local asset is navigable; document content cannot initiate navigation.
            _web.Source = new Uri("https://mojian-renderer.invalid/renderer.html");
            await ready.Task.WaitAsync(TimeSpan.FromSeconds(30));
            _web.NavigationCompleted -= Loaded;
            _web.CoreWebView2.NavigationStarting += (_, args) => args.Cancel = true;
            if (!_exitHooked && Application.Current != null)
            {
                _exitHooked = true;
                Application.Current.Exit += (_, _) => { _web?.Dispose(); _host?.Close(); };
            }
        }
        catch
        {
            _web?.Dispose(); _web = null;
            _host?.Close(); _host = null;
            _initializing = null;
            throw;
        }
    }
    private static async Task<Preview?> RenderCore(string key, string source, double width, double font, bool dark)
    {
        await Serial.WaitAsync();
        try
        {
            await (_initializing ??= Initialize());
            var id = (++_sequence).ToString();
            var response = new TaskCompletionSource<Preview>();
            void Complete(object? sender, CoreWebView2WebMessageReceivedEventArgs args)
            {
                try {
                    using var message = JsonDocument.Parse(args.TryGetWebMessageAsString());
                    var value = message.RootElement;
                    if (value.GetProperty("id").GetString() != id) return;
                    if (value.TryGetProperty("error", out var error)) { response.TrySetException(new IOException(error.GetString())); return; }
                    using var stream = new MemoryStream(Convert.FromBase64String(value.GetProperty("png").GetString()!));
                    var bitmap = new BitmapImage(); bitmap.BeginInit(); bitmap.CacheOption = BitmapCacheOption.OnLoad; bitmap.StreamSource = stream; bitmap.EndInit(); bitmap.Freeze();
                    response.TrySetResult(new(bitmap, value.GetProperty("width").GetDouble(), value.GetProperty("height").GetDouble()));
                } catch (Exception error) { response.TrySetException(error); }
            }
            _web!.CoreWebView2.WebMessageReceived += Complete;
            try {
                var request = JsonSerializer.Serialize(new { id, source, width, fontSize = font, dark });
                await _web.ExecuteScriptAsync($"window.renderMojian({request})");
                var result = await response.Task.WaitAsync(TimeSpan.FromSeconds(30));
                var bytes = (long)result.Bitmap.PixelWidth * result.Bitmap.PixelHeight * 4;
                while (Cache.Count > 0 && _cacheBytes + bytes > CacheBudget) {
                    var oldest = Cache.First();
                    _cacheBytes -= (long)oldest.Value.Bitmap.PixelWidth * oldest.Value.Bitmap.PixelHeight * 4;
                    Cache.Remove(oldest.Key);
                }
                Cache[key] = result;
                _cacheBytes += bytes;
                return result;
            } finally { _web.CoreWebView2.WebMessageReceived -= Complete; }
        }
        finally { Serial.Release(); Pending.Remove(key); }
    }
}
