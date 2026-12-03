using System.Runtime.InteropServices;

namespace RatDesk.Native;

/// <summary>Native DWM palette: the same Windows attributes used by Dusk's apply_window_palette.</summary>
internal static class WindowPalette
{
    internal static readonly Color Background = Color.FromArgb(0x11, 0x11, 0x13);
    internal static readonly Color Foreground = Color.FromArgb(0xf4, 0xf4, 0xf5);
    private const uint ImmersiveDarkMode = 20;
    private const uint BorderColor = 34;
    private const uint CaptionColor = 35;
    private const uint TextColor = 36;
    private const uint ColorNone = 0xfffffffe;
    private const uint ExtendedFrameBounds = 9;

    [DllImport("dwmapi.dll", ExactSpelling = true)]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, uint attribute, ref uint value, uint size);

    [DllImport("dwmapi.dll", ExactSpelling = true)]
    private static extern int DwmGetWindowAttribute(IntPtr hwnd, uint attribute, out uint value, uint size);

    [DllImport("dwmapi.dll", ExactSpelling = true, EntryPoint = "DwmGetWindowAttribute")]
    private static extern int GetFrameBounds(IntPtr hwnd, uint attribute, out RECT value, uint size);

    [DllImport("user32.dll")]
    private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")]
    private static extern bool GetWindowRect(IntPtr hwnd, out RECT bounds);
    [DllImport("user32.dll")]
    private static extern bool PrintWindow(IntPtr hwnd, IntPtr hdc, uint flags);

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int Left, Top, Right, Bottom; }

    private static uint ColorRef(Color value) => (uint)(value.R | value.G << 8 | value.B << 16);
    private static readonly Dictionary<uint, int> SetResults = new();
    private static void Set(IntPtr handle, uint key, uint value)
    {
        // Cosmetic DWM attributes can be unsupported by older Windows versions.
        SetResults[key] = DwmSetWindowAttribute(handle, key, ref value, sizeof(uint));
    }
    private static bool EqualsAttribute(IntPtr handle, uint key, uint expected) =>
        DwmGetWindowAttribute(handle, key, out var value, sizeof(uint)) == 0 && value == expected;

    internal static void Apply(IntPtr handle)
    {
        Set(handle, ImmersiveDarkMode, 1);
        Set(handle, CaptionColor, ColorRef(Background));
        Set(handle, TextColor, ColorRef(Foreground));
        Set(handle, BorderColor, ColorNone);
    }
    internal sealed record AttributeResult(uint Attribute, uint Expected, int SetResult, int ReadResult, uint Value);
    internal static AttributeResult[] Diagnostics(IntPtr handle)
    {
        return new (uint Key, uint Expected)[] {
            (ImmersiveDarkMode, 1), (CaptionColor, ColorRef(Background)),
            (TextColor, ColorRef(Foreground)), (BorderColor, ColorNone)
        }.Select(item => {
            var read = DwmGetWindowAttribute(handle, item.Key, out var value, sizeof(uint));
            return new AttributeResult(item.Key, item.Expected, SetResults.GetValueOrDefault(item.Key, -1), read, value);
        }).ToArray();
    }
    internal static bool Verify(IntPtr handle) => Diagnostics(handle).All(item =>
        item.SetResult == 0 && (item.ReadResult != 0 || item.Value == item.Expected));

    // QA only: capture precisely our foreground window, including the native caption.
    internal static bool CaptureOwnForeground(IntPtr handle, string path)
    {
        if (GetForegroundWindow() == handle &&
            GetFrameBounds(handle, ExtendedFrameBounds, out var rect, (uint)Marshal.SizeOf<RECT>()) == 0)
        {
            var width = rect.Right - rect.Left;
            var height = rect.Bottom - rect.Top;
            if (width <= 0 || height <= 0) return false;
            using var bitmap = new Bitmap(width, height);
            using (var graphics = Graphics.FromImage(bitmap))
                graphics.CopyFromScreen(rect.Left, rect.Top, 0, 0, new Size(width, height));
            bitmap.Save(path, System.Drawing.Imaging.ImageFormat.Png);
            return true;
        }
        // When another app owns foreground, ask Windows to render only this HWND.
        if (!GetWindowRect(handle, out var bounds)) return false;
        var imageWidth = bounds.Right - bounds.Left;
        var imageHeight = bounds.Bottom - bounds.Top;
        if (imageWidth <= 0 || imageHeight <= 0) return false;
        using var image = new Bitmap(imageWidth, imageHeight);
        using (var graphics = Graphics.FromImage(image)) {
            var hdc = graphics.GetHdc();
            bool ok;
            try { ok = PrintWindow(handle, hdc, 2); }
            finally { graphics.ReleaseHdc(hdc); }
            if (!ok) return false;
        }
        image.Save(path, System.Drawing.Imaging.ImageFormat.Png);
        return true;
    }
}
