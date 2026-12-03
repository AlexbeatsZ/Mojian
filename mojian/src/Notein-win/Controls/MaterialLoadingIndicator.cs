using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace Notein_win.Controls;

/// <summary>The pinned Google loading reference's shape masks and timing, drawn in the current theme.</summary>
public sealed class MaterialLoadingIndicator : FrameworkElement
{
    public static readonly DependencyProperty ForegroundProperty = DependencyProperty.Register(
        nameof(Foreground), typeof(Brush), typeof(MaterialLoadingIndicator), new FrameworkPropertyMetadata(Brushes.MediumPurple, FrameworkPropertyMetadataOptions.AffectsRender));
    public Brush Foreground { get => (Brush)GetValue(ForegroundProperty); set => SetValue(ForegroundProperty, value); }
    private sealed record Frame(byte[] Alpha, int End);
    private sealed record Reference(int Width, int Height, Frame[] Frames, int Duration);
    private static readonly Lazy<Task<Reference>> ReferenceFrames = new(() => Task.Run(DecodeReference));
    private readonly DispatcherTimer _timer;
    private readonly Stopwatch _clock = new();
    private Reference? _reference;
    private WriteableBitmap? _bitmap;
    private byte[]? _pixels;
    private int _previous = -1;
    private Color _previousColor;

    public MaterialLoadingIndicator()
    {
        Width = Height = 48;
        IsHitTestVisible = false;
        System.Windows.Automation.AutomationProperties.SetName(this, "正在加载");
        _timer = new DispatcherTimer(TimeSpan.FromMilliseconds(16), DispatcherPriority.Render, (_, _) => InvalidateVisual(), Dispatcher);
        _timer.Stop();
        Loaded += async (_, _) =>
        {
            _reference = await ReferenceFrames.Value;
            _bitmap = new WriteableBitmap(_reference.Width, _reference.Height, 96, 96, PixelFormats.Bgra32, null);
            _pixels = new byte[_reference.Width * _reference.Height * 4];
            UpdateAnimation();
        };
        IsVisibleChanged += (_, _) => UpdateAnimation();
        Unloaded += (_, _) => { _timer.Stop(); _clock.Stop(); };
    }

    private void UpdateAnimation()
    {
        _timer.Stop();
        if (!IsLoaded || !IsVisible || _reference == null) return;
        _clock.Restart(); _previous = -1;
        if (SystemParameters.ClientAreaAnimation) _timer.Start();
        InvalidateVisual();
    }

    protected override void OnRender(DrawingContext context)
    {
        if (_reference == null || _bitmap == null || _pixels == null) return;
        var elapsed = SystemParameters.ClientAreaAnimation ? _clock.ElapsedMilliseconds % _reference.Duration : 0;
        var index = Array.FindIndex(_reference.Frames, frame => elapsed < frame.End);
        var color = (Foreground as SolidColorBrush)?.Color ?? Colors.MediumPurple;
        if (index != _previous || color != _previousColor)
        {
            var alpha = _reference.Frames[index].Alpha;
            for (var pixel = 0; pixel < alpha.Length; pixel++)
            {
                var offset = pixel * 4;
                _pixels[offset] = color.B; _pixels[offset + 1] = color.G; _pixels[offset + 2] = color.R; _pixels[offset + 3] = alpha[pixel];
            }
            _bitmap.WritePixels(new Int32Rect(0, 0, _reference.Width, _reference.Height), _pixels, _reference.Width * 4, 0);
            _previous = index; _previousColor = color;
        }
        context.DrawImage(_bitmap, new Rect(0, 0, ActualWidth, ActualHeight));
    }

    private static Reference DecodeReference()
    {
        using var input = typeof(MaterialLoadingIndicator).Assembly.GetManifestResourceStream("Mojian.MaterialLoading.gif")
            ?? throw new InvalidDataException("Missing Material loading reference");
        var decoder = new GifBitmapDecoder(input, BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad);
        var first = decoder.Frames[0];
        var width = first.PixelWidth; var height = first.PixelHeight;
        var composite = new byte[width * height * 4];
        var frames = new List<Frame>(); var duration = 0;
        int[]? background = null, axis = null; double denominator = 0;
        foreach (var frame in decoder.Frames)
        {
            var meta = (BitmapMetadata)frame.Metadata;
            int Query(string path, int fallback = 0) => meta.GetQuery(path) is { } value ? Convert.ToInt32(value) : fallback;
            if (Query("/grctlext/Disposal", 1) != 1) throw new InvalidDataException("Unexpected Material reference disposal");
            var left = Query("/imgdesc/Left"); var top = Query("/imgdesc/Top");
            var converted = new FormatConvertedBitmap(frame, PixelFormats.Bgra32, null, 0);
            var patch = new byte[converted.PixelWidth * converted.PixelHeight * 4];
            converted.CopyPixels(patch, converted.PixelWidth * 4, 0);
            for (var y = 0; y < converted.PixelHeight; y++)
            for (var x = 0; x < converted.PixelWidth; x++)
            {
                if (x + left >= width || y + top >= height) continue;
                var source = 4 * (y * converted.PixelWidth + x); var target = 4 * ((y + top) * width + x + left);
                if (patch[source + 3] == 0) continue;
                Buffer.BlockCopy(patch, source, composite, target, 4);
            }
            if (background == null)
            {
                background = [composite[0], composite[1], composite[2]];
                var center = 4 * ((height / 2) * width + width / 2);
                axis = Enumerable.Range(0, 3).Select(i => background[i] - composite[center + i]).ToArray();
                denominator = axis.Sum(value => value * value);
            }
            var alpha = new byte[width * height];
            for (var pixel = 0; pixel < alpha.Length; pixel++)
            {
                double projection = 0;
                for (var channel = 0; channel < 3; channel++) projection += (background[channel] - composite[pixel * 4 + channel]) * axis![channel];
                alpha[pixel] = (byte)Math.Clamp(Math.Round((projection / denominator - .04) / .96 * 255), 0, 255);
            }
            duration += Math.Max(1, Query("/grctlext/Delay", 3)) * 10;
            frames.Add(new Frame(alpha, duration));
        }
        return new Reference(width, height, frames.ToArray(), duration);
    }
}
