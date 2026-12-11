using System.Runtime.InteropServices;

namespace Notein_win.Services;

/// <summary>Passes a validated startup URI to the existing editor through the single-instance window.</summary>
internal static class MojianLinkActivation
{
    public const int CopyDataMessage = 0x004A;
    private static readonly IntPtr LinkMessage = new(0x4D4F4A4E);

    [StructLayout(LayoutKind.Sequential)]
    private struct CopyData
    {
        public IntPtr Kind;
        public int ByteCount;
        public IntPtr Value;
    }

    [DllImport("user32.dll", EntryPoint = "SendMessageTimeoutW")]
    private static extern IntPtr SendMessageTimeout(IntPtr hwnd, uint message, IntPtr wParam,
        ref CopyData data, uint flags, uint timeout, out IntPtr result);

    public static void Send(IntPtr window, MojianLink link)
    {
        var text = link.Encode();
        var value = Marshal.StringToHGlobalUni(text);
        try
        {
            var data = new CopyData { Kind = LinkMessage, ByteCount = text.Length * sizeof(char), Value = value };
            SendMessageTimeout(window, CopyDataMessage, IntPtr.Zero, ref data, 0x0002, 2000, out _);
        }
        finally { Marshal.FreeHGlobal(value); }
    }

    public static MojianLink? Read(IntPtr pointer)
    {
        if (pointer == IntPtr.Zero) return null;
        var data = Marshal.PtrToStructure<CopyData>(pointer);
        if (data.Kind != LinkMessage || data.Value == IntPtr.Zero || data.ByteCount is <= 0 or > 1600 ||
            data.ByteCount % sizeof(char) != 0) return null;
        return MojianLink.Parse(Marshal.PtrToStringUni(data.Value, data.ByteCount / sizeof(char)));
    }
}
