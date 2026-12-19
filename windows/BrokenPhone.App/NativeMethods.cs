using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using System.Text;
using Microsoft.Win32;

namespace BrokenPhone.App;

internal static class NativeMethods
{
    public const string AppUserModelId = "TanvirLikhon.BrokenPhone";
    public const int GWL_EXSTYLE = -20;
    public const int WS_EX_TOOLWINDOW = 0x00000080;
    public const int WS_EX_NOACTIVATE = 0x08000000;
    public const int WM_HOTKEY = 0x0312;
    public const int WM_CLIPBOARDUPDATE = 0x031D;

    public const uint MOD_ALT = 0x0001;
    public const uint MOD_CONTROL = 0x0002;
    public const uint MOD_SHIFT = 0x0004;
    public const uint MOD_NOREPEAT = 0x4000;

    public const uint VK_M = 0x4D;
    public const uint VK_P = 0x50;
    public const uint VK_B = 0x42;
    public const uint VK_V = 0x56;
    public const uint VK_S = 0x53;

    public const int HOTKEY_MUTE_ID = 9001;
    public const int HOTKEY_POWER_ID = 9002;
    public const int HOTKEY_TOGGLE_WIN_ID = 9003;
    public const int HOTKEY_SMART_PASTE_ID = 9004;
    public const int HOTKEY_SEND_SELECTED_ID = 9005;
    public const int HOTKEY_SEND_CLIP_ID = 9006;

    // Windows 11 DWM attributes for native dark mode, rounded corners, and Acrylic/Mica glass
    private const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private const int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
    private const int DWMWA_BORDER_COLOR = 34;
    private const int DWMWA_SYSTEMBACKDROP_TYPE = 38;

    private const int DWMWCP_ROUND = 2;
    private const int DWMSBT_MAINWINDOW = 2;       // Mica
    private const int DWMSBT_TRANSIENTWINDOW = 3;  // Acrylic frosted glass
    private const int DWMSBT_TABBEDWINDOW = 4;     // Mica Alt

    [StructLayout(LayoutKind.Sequential)]
    private struct MARGINS
    {
        public int Left;
        public int Right;
        public int Top;
        public int Bottom;
    }

    [DllImport("user32.dll")]
    public static extern int GetWindowLong(IntPtr hwnd, int index);

    [DllImport("user32.dll")]
    public static extern int SetWindowLong(IntPtr hwnd, int index, int newStyle);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool UnregisterHotKey(IntPtr hWnd, int id);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool DestroyIcon(IntPtr hIcon);

    public static readonly IntPtr HWND_TOPMOST = new(-1);
    public const uint SWP_NOSIZE = 0x0001;
    public const uint SWP_NOMOVE = 0x0002;
    public const uint SWP_NOACTIVATE = 0x0010;
    public const uint SWP_FRAMECHANGED = 0x0020;
    public const uint SWP_SHOWWINDOW = 0x0040;
    public const int SW_SHOWNOACTIVATE = 4;

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);

    [DllImport("user32.dll")]
    public static extern bool IsWindowVisible(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern IntPtr GetAncestor(IntPtr hwnd, uint gaFlags);

    public const uint GA_ROOT = 2;

    /// <summary>
    /// Guarantees a WPF layered/no-activate floating window renders above all standard Windows 11
    /// applications without stealing keyboard focus from the user's active window.
    /// </summary>
    public static void EnsureTopmostNoActivate(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return;
        try
        {
            ShowWindow(hwnd, SW_SHOWNOACTIVATE);
            SetWindowPos(
                hwnd,
                HWND_TOPMOST,
                0, 0, 0, 0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_FRAMECHANGED);
        }
        catch { }
    }

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool AddClipboardFormatListener(IntPtr hwnd);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool RemoveClipboardFormatListener(IntPtr hwnd);

    [DllImport("user32.dll")]
    public static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);

    public const byte VK_LCONTROL_BYTE = 0xA2;
    public const byte VK_LALT_BYTE = 0xA4;
    public const byte VK_LSHIFT_BYTE = 0xA0;
    public const byte VK_V_BYTE = 0x56;
    public const byte VK_RETURN_BYTE = 0x0D;
    public const uint KEYEVENTF_KEYUP = 0x0002;

    public static bool IsWindowsUsingLightTheme()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", false);
            object? val = key?.GetValue("AppsUseLightTheme");
            if (val is int i) return i != 0;
        }
        catch { }
        return false;
    }

    public static string GetWindowClassName(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return "";
        var sb = new StringBuilder(256);
        int len = GetClassName(hwnd, sb, sb.Capacity);
        return len > 0 ? sb.ToString() : "";
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, PreserveSig = true)]
    private static extern int SetCurrentProcessExplicitAppUserModelID([MarshalAs(UnmanagedType.LPWStr)] string appId);

    /// <summary>
    /// Registers an explicit Windows AppUserModelID so Taskbar grouping, Pin to Taskbar,
    /// Start Menu pinning, and notifications stay bound cleanly to BrokenPhone.
    /// </summary>
    public static void SetProcessAppUserModelId(string appId = AppUserModelId)
    {
        try { _ = SetCurrentProcessExplicitAppUserModelID(appId); }
        catch { }
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int dwAttribute, ref int pvAttribute, int cbAttribute);

    [DllImport("dwmapi.dll")]
    private static extern int DwmExtendFrameIntoClientArea(IntPtr hwnd, ref MARGINS pMarInset);

    /// <summary>
    /// Applies native Windows 11 DWM rounded corners, dark/light immersive frame mode,
    /// and a crisp matching hairline border to a standard resizable WindowChrome window.
    /// </summary>
    public static void ApplyNativeWindowFrame(IntPtr hwnd, bool isLightTheme, int? borderColorRef = null)
    {
        if (hwnd == IntPtr.Zero) return;
        try
        {
            int darkMode = isLightTheme ? 0 : 1;
            DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref darkMode, sizeof(int));

            int cornerPref = DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref cornerPref, sizeof(int));

            int borderColor = borderColorRef ?? (isLightTheme ? 0x00D9DFDC : 0x003C3420);
            DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, ref borderColor, sizeof(int));
        }
        catch { }
    }

    /// <summary>
    /// Enables native Windows 11 dark Acrylic/Mica frosted glass backdrop, rounded corners,
    /// and a subtle warm umber DWM hairline border. Safe no-op on Windows 10.
    /// </summary>
    public static bool ApplyWindows11GlassBackdrop(IntPtr hwnd, bool preferAcrylic = true)
    {
        if (hwnd == IntPtr.Zero) return false;
        try
        {
            int darkMode = 1;
            DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref darkMode, sizeof(int));

            int cornerPref = DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref cornerPref, sizeof(int));

            // Warm subtle hairline border (COLORREF = 0x00BBGGRR -> RGB(58, 54, 49) = #3A3631)
            int borderColor = 0x0031363A;
            DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, ref borderColor, sizeof(int));

            var margins = new MARGINS { Left = -1, Right = -1, Top = -1, Bottom = -1 };
            DwmExtendFrameIntoClientArea(hwnd, ref margins);

            int backdrop = preferAcrylic ? DWMSBT_TRANSIENTWINDOW : DWMSBT_TABBEDWINDOW;
            int hr = DwmSetWindowAttribute(hwnd, DWMWA_SYSTEMBACKDROP_TYPE, ref backdrop, sizeof(int));
            if (hr != 0)
            {
                backdrop = DWMSBT_MAINWINDOW;
                hr = DwmSetWindowAttribute(hwnd, DWMWA_SYSTEMBACKDROP_TYPE, ref backdrop, sizeof(int));
            }
            return hr == 0;
        }
        catch
        {
            return false;
        }
    }

    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string AppValueName = "BrokenPhone";

    public static void SetStartWithWindows(bool enable)
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKeyPath, writable: true);
            if (key == null) return;
            if (enable)
            {
                string? exe = Environment.ProcessPath;
                if (!string.IsNullOrWhiteSpace(exe))
                {
                    string file = Path.GetFileName(exe);
                    if (!file.Equals("dotnet.exe", StringComparison.OrdinalIgnoreCase) &&
                        !file.StartsWith("testhost", StringComparison.OrdinalIgnoreCase))
                    {
                        key.SetValue(AppValueName, $"\"{exe}\" --minimized");
                    }
                }
            }
            else
            {
                key.DeleteValue(AppValueName, throwOnMissingValue: false);
            }
        }
        catch { }
    }

    public static string GetSendToShortcutPath()
    {
        string sendTo = Environment.GetFolderPath(Environment.SpecialFolder.SendTo);
        return Path.Combine(sendTo, "BrokenPhone.lnk");
    }

    public static bool SetSendToShortcut(bool enable, string? customExePath = null)
    {
        try
        {
            string lnkPath = GetSendToShortcutPath();
            if (!enable)
            {
                if (File.Exists(lnkPath)) File.Delete(lnkPath);
                return true;
            }

            string? exePath = string.IsNullOrWhiteSpace(customExePath) ? Environment.ProcessPath : customExePath;
            if (!IsRealAppExecutable(exePath)) return false;

            CreateShortcutNative(
                lnkPath,
                exePath!,
                Path.GetDirectoryName(exePath!) ?? "",
                "Send selected files wirelessly to your phone via BrokenPhone");
            return File.Exists(lnkPath);
        }
        catch
        {
            return false;
        }
    }

    public static string GetStartMenuShortcutPath()
    {
        string programs = Environment.GetFolderPath(Environment.SpecialFolder.Programs);
        return Path.Combine(programs, "BrokenPhone.lnk");
    }

    public static string GetInstallerStartMenuFolderPath()
    {
        string programs = Environment.GetFolderPath(Environment.SpecialFolder.Programs);
        return Path.Combine(programs, "BrokenPhone");
    }

    public static string GetInstallerStartMenuShortcutPath()
    {
        return Path.Combine(GetInstallerStartMenuFolderPath(), "BrokenPhone.lnk");
    }

    public static bool IsStartMenuShortcutPresent()
    {
        try
        {
            return File.Exists(GetInstallerStartMenuShortcutPath())
                || File.Exists(GetStartMenuShortcutPath());
        }
        catch
        {
            return false;
        }
    }

    private static bool IsRealAppExecutable(string? exePath)
    {
        if (string.IsNullOrWhiteSpace(exePath)) return false;
        string file = Path.GetFileName(exePath);
        return !file.Equals("dotnet.exe", StringComparison.OrdinalIgnoreCase)
            && !file.StartsWith("testhost", StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>
    /// Ensures the Windows Start Menu shortcut exists on first launch (standalone/portable)
    /// and refreshes an existing shortcut if the app executable moved to a new location.
    /// </summary>
    public static bool EnsureStartMenuShortcutUpToDate(bool autoCreateIfFirstRun)
    {
        try
        {
            string? exePath = Environment.ProcessPath;
            if (!IsRealAppExecutable(exePath)) return false;

            if (autoCreateIfFirstRun)
            {
                return IsStartMenuShortcutPresent() || SetStartMenuShortcut(true);
            }

            // Refresh existing shortcut target cleanly if the app moved folders
            if (File.Exists(GetInstallerStartMenuShortcutPath()))
            {
                CreateShortcutNative(
                    GetInstallerStartMenuShortcutPath(),
                    exePath!,
                    Path.GetDirectoryName(exePath!) ?? "",
                    "BrokenPhone — Zero-Touch Wireless Phone Microphone for Windows");
                return true;
            }
            if (File.Exists(GetStartMenuShortcutPath()))
            {
                CreateShortcutNative(
                    GetStartMenuShortcutPath(),
                    exePath!,
                    Path.GetDirectoryName(exePath!) ?? "",
                    "BrokenPhone — Zero-Touch Wireless Phone Microphone for Windows");
                return true;
            }
            return false;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Creates or removes a native Windows Start Menu shortcut (.lnk) via COM IShellLinkW
    /// (zero Windows Script Host dependency) so Windows Search finds BrokenPhone reliably.
    /// </summary>
    public static bool SetStartMenuShortcut(bool enable)
    {
        try
        {
            string rootLnkPath = GetStartMenuShortcutPath();
            string folderLnkPath = GetInstallerStartMenuShortcutPath();
            string folderDir = GetInstallerStartMenuFolderPath();

            if (!enable)
            {
                if (File.Exists(rootLnkPath)) File.Delete(rootLnkPath);
                if (File.Exists(folderLnkPath)) File.Delete(folderLnkPath);
                if (Directory.Exists(folderDir) && !Directory.EnumerateFileSystemEntries(folderDir).Any())
                    Directory.Delete(folderDir);
                return true;
            }

            string? exePath = Environment.ProcessPath;
            if (!IsRealAppExecutable(exePath)) return false;

            // Prefer the installer Start Menu folder path if it already exists, otherwise use Programs\BrokenPhone.lnk
            string targetLnk = File.Exists(folderLnkPath) ? folderLnkPath : rootLnkPath;
            CreateShortcutNative(
                targetLnk,
                exePath!,
                Path.GetDirectoryName(exePath!) ?? "",
                "BrokenPhone — Zero-Touch Wireless Phone Microphone for Windows");

            // Avoid duplicate Start Menu entries
            string otherLnk = string.Equals(targetLnk, folderLnkPath, StringComparison.OrdinalIgnoreCase)
                ? rootLnkPath
                : folderLnkPath;
            try
            {
                if (File.Exists(otherLnk)) File.Delete(otherLnk);
            }
            catch { }

            return File.Exists(targetLnk);
        }
        catch
        {
            return false;
        }
    }

    private static void CreateShortcutNative(string shortcutPath, string targetExePath, string workingDirectory, string description)
    {
        var dir = Path.GetDirectoryName(shortcutPath);
        if (!string.IsNullOrWhiteSpace(dir))
            Directory.CreateDirectory(dir);

        var link = (IShellLinkW)new ShellLinkCom();
        try
        {
            link.SetPath(targetExePath);
            link.SetWorkingDirectory(workingDirectory);
            link.SetDescription(description);
            link.SetIconLocation(targetExePath, 0);

            // Stamp System.AppUserModel.ID onto the .lnk so Taskbar & Start Menu pinning match the running process
            try
            {
                if (link is IPropertyStore propStore)
                {
                    var key = new PROPERTYKEY(new Guid("9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3"), 5);
                    var pv = PROPVARIANT.FromString(AppUserModelId);
                    try
                    {
                        propStore.SetValue(ref key, ref pv);
                        propStore.Commit();
                    }
                    finally
                    {
                        pv.Clear();
                    }
                }
            }
            catch { }

            var file = (IPersistFile)link;
            file.Save(shortcutPath, false);
        }
        finally
        {
            Marshal.FinalReleaseComObject(link);
        }
    }

    [ComImport]
    [Guid("00021401-0000-0000-C000-000000000046")]
    private class ShellLinkCom { }

    [ComImport]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    [Guid("000214F9-0000-0000-C000-000000000046")]
    private interface IShellLinkW
    {
        void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszFile, int cchMaxPath, IntPtr pfd, uint fFlags);
        void GetIDList(out IntPtr ppidl);
        void SetIDList(IntPtr pidl);
        void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszName, int cchMaxName);
        void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string pszName);
        void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszDir, int cchMaxPath);
        void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string pszDir);
        void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszArgs, int cchMaxPath);
        void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string pszArgs);
        void GetHotkey(out ushort pwHotkey);
        void SetHotkey(ushort wHotkey);
        void GetShowCmd(out int piShowCmd);
        void SetShowCmd(int iShowCmd);
        void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszIconPath, int cchIconPath, out int piIcon);
        void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string pszIconPath, int iIcon);
        void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string pszPathRel, uint dwReserved);
        void Resolve(IntPtr hwnd, uint fFlags);
        void SetPath([MarshalAs(UnmanagedType.LPWStr)] string pszFile);
    }

    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct PROPERTYKEY
    {
        public Guid fmtid;
        public uint pid;
        public PROPERTYKEY(Guid guid, uint id) { fmtid = guid; pid = id; }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROPVARIANT
    {
        public ushort vt;
        public ushort wReserved1;
        public ushort wReserved2;
        public ushort wReserved3;
        public IntPtr p;
        public IntPtr p2;

        public static PROPVARIANT FromString(string value) => new()
        {
            vt = 31, // VT_LPWSTR
            p = Marshal.StringToCoTaskMemUni(value)
        };

        public void Clear()
        {
            if (vt == 31 && p != IntPtr.Zero)
            {
                Marshal.FreeCoTaskMem(p);
                p = IntPtr.Zero;
            }
            vt = 0;
        }
    }

    [ComImport]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    [Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99")]
    private interface IPropertyStore
    {
        int GetCount(out uint cProps);
        int GetAt(uint iProp, out PROPERTYKEY pkey);
        int GetValue(ref PROPERTYKEY key, out PROPVARIANT pv);
        int SetValue(ref PROPERTYKEY key, ref PROPVARIANT pv);
        int Commit();
    }
}
