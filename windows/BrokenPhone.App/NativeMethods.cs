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
    public const int GWLP_HWNDPARENT = -8;
    public const int WS_EX_TOPMOST = 0x00000008;
    public const int WS_EX_TOOLWINDOW = 0x00000080;
    public const int WS_EX_NOACTIVATE = 0x08000000;
    public const uint GW_HWNDPREV = 3;
    public const int WM_HOTKEY = 0x0312;
    public const int WM_CLIPBOARDUPDATE = 0x031D;

    public const uint CF_UNICODETEXT = 13;
    public const uint GMEM_MOVEABLE = 0x0002;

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

    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtr")]
    private static extern IntPtr SetWindowLongPtr64(IntPtr hwnd, int index, IntPtr newLong);

    [DllImport("user32.dll", EntryPoint = "SetWindowLong")]
    private static extern IntPtr SetWindowLong32(IntPtr hwnd, int index, IntPtr newLong);

    public static IntPtr SetWindowLongPtr(IntPtr hwnd, int index, IntPtr newLong)
        => IntPtr.Size == 8 ? SetWindowLongPtr64(hwnd, index, newLong) : SetWindowLong32(hwnd, index, newLong);

    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtr")]
    private static extern IntPtr GetWindowLongPtr64(IntPtr hwnd, int index);

    [DllImport("user32.dll", EntryPoint = "GetWindowLong")]
    private static extern IntPtr GetWindowLong32(IntPtr hwnd, int index);

    public static IntPtr GetWindowLongPtr(IntPtr hwnd, int index)
        => IntPtr.Size == 8 ? GetWindowLongPtr64(hwnd, index) : GetWindowLong32(hwnd, index);

    [DllImport("user32.dll")]
    public static extern IntPtr GetWindow(IntPtr hWnd, uint uCmd);

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT
    {
        public int Left;
        public int Top;
        public int Right;
        public int Bottom;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct POINT
    {
        public int X;
        public int Y;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MONITORINFO
    {
        public int cbSize;
        public RECT rcMonitor;
        public RECT rcWork;
        public uint dwFlags;
    }

    [DllImport("user32.dll")]
    public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);

    [DllImport("user32.dll")]
    public static extern bool GetCursorPos(out POINT lpPoint);

    [DllImport("user32.dll")]
    private static extern IntPtr MonitorFromWindow(IntPtr hwnd, uint dwFlags);

    [DllImport("user32.dll")]
    private static extern bool GetMonitorInfo(IntPtr hMonitor, ref MONITORINFO lpmi);

    private const uint MONITOR_DEFAULTTONEAREST = 2;

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool UnregisterHotKey(IntPtr hWnd, int id);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool DestroyIcon(IntPtr hIcon);

    public static readonly IntPtr HWND_TOPMOST = new(-1);
    public static readonly IntPtr HWND_NOTOPMOST = new(-2);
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
    /// Detaches WPF's hidden non-topmost "Hidden Window" owner (which otherwise drags ShowInTaskbar=False
    /// overlays down behind maximized windows on Alt-Tab / Win+D / focus changes!), applies WS_EX_TOOLWINDOW |
    /// WS_EX_NOACTIVATE, and places the window firmly in the topmost band without stealing focus.
    /// </summary>
    public static void DetachOwnerAndEnforceTopmost(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return;
        try
        {
            int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
            if (GetWindowLongPtr(hwnd, GWLP_HWNDPARENT) != IntPtr.Zero)
                SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, IntPtr.Zero);
            SetWindowPos(
                hwnd,
                HWND_TOPMOST,
                0, 0, 0, 0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        }
        catch { }
    }

    /// <summary>
    /// Guarantees a WPF layered/no-activate floating window renders above all standard Windows 11
    /// applications without stealing keyboard focus from the user's active window.
    /// </summary>
    public static void EnsureTopmostNoActivate(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return;
        try
        {
            if (GetWindowLongPtr(hwnd, GWLP_HWNDPARENT) != IntPtr.Zero)
                SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, IntPtr.Zero);
            ShowWindow(hwnd, SW_SHOWNOACTIVATE);
            SetWindowPos(
                hwnd,
                HWND_TOPMOST,
                0, 0, 0, 0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_FRAMECHANGED);
        }
        catch { }
    }

    /// <summary>
    /// Re-promotes a topmost window that Windows demoted into the non-topmost z-order band while leaving
    /// its WS_EX_TOPMOST bit stale (toggles HWND_NOTOPMOST -> HWND_TOPMOST with SWP_NOACTIVATE).
    /// </summary>
    public static void ForceRefreshTopmostNoActivate(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return;
        try
        {
            if (GetWindowLongPtr(hwnd, GWLP_HWNDPARENT) != IntPtr.Zero)
                SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, IntPtr.Zero);
            const uint flags = SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE;
            SetWindowPos(hwnd, HWND_NOTOPMOST, 0, 0, 0, 0, flags);
            SetWindowPos(hwnd, HWND_TOPMOST, 0, 0, 0, 0, flags | SWP_SHOWWINDOW);
        }
        catch { }
    }

    /// <summary>
    /// Returns true if hwnd lost its topmost style OR any visible non-topmost application window currently
    /// sits above it in z-order (e.g. buried behind a maximized browser/IDE/Explorer window).
    /// </summary>
    public static bool IsBuriedBehindNormalWindow(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero || !IsWindowVisible(hwnd)) return false;
        try
        {
            if ((GetWindowLong(hwnd, GWL_EXSTYLE) & WS_EX_TOPMOST) == 0)
                return true;

            IntPtr cur = GetWindow(hwnd, GW_HWNDPREV);
            int guard = 0;
            while (cur != IntPtr.Zero && guard++ < 512)
            {
                if (IsWindowVisible(cur) && (GetWindowLong(cur, GWL_EXSTYLE) & WS_EX_TOPMOST) == 0)
                {
                    if (GetWindowRect(cur, out RECT r) && (r.Right - r.Left) > 20 && (r.Bottom - r.Top) > 20)
                        return true;
                }
                cur = GetWindow(cur, GW_HWNDPREV);
            }
        }
        catch { }
        return false;
    }

    /// <summary>
    /// Detects true borderless/exclusive fullscreen windows covering the entire monitor (including Taskbar),
    /// while returning false for normal maximized desktop windows (Chrome, Explorer, VS Code, Terminal, etc.).
    /// </summary>
    public static bool IsForegroundExclusiveFullscreen(IntPtr selfHwnd)
    {
        try
        {
            IntPtr fg = GetForegroundWindow();
            if (fg == IntPtr.Zero || fg == selfHwnd) return false;
            string cls = GetWindowClassName(fg);
            if (cls is "Progman" or "WorkerW" or "Shell_TrayWnd" or "Shell_SecondaryTrayWnd")
                return false;
            if (!GetWindowRect(fg, out RECT r)) return false;
            IntPtr mon = MonitorFromWindow(fg, MONITOR_DEFAULTTONEAREST);
            if (mon == IntPtr.Zero) return false;
            var mi = new MONITORINFO { cbSize = Marshal.SizeOf<MONITORINFO>() };
            if (!GetMonitorInfo(mon, ref mi)) return false;

            return r.Left <= mi.rcMonitor.Left &&
                   r.Top <= mi.rcMonitor.Top &&
                   r.Right >= mi.rcMonitor.Right &&
                   r.Bottom >= mi.rcMonitor.Bottom;
        }
        catch
        {
            return false;
        }
    }

    public static bool IsCursorInsideWindow(IntPtr hwnd, int marginPx = 6)
    {
        if (hwnd == IntPtr.Zero) return false;
        try
        {
            if (!GetCursorPos(out POINT pt) || !GetWindowRect(hwnd, out RECT r)) return false;
            return pt.X >= r.Left - marginPx && pt.X <= r.Right + marginPx &&
                   pt.Y >= r.Top - marginPx && pt.Y <= r.Bottom + marginPx;
        }
        catch
        {
            return false;
        }
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll")]
    private static extern IntPtr GetOpenClipboardWindow();

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint processId);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool CloseClipboard();

    [DllImport("user32.dll")]
    public static extern uint GetClipboardSequenceNumber();

    /// <summary>
    /// Returns the name of the external process currently holding the global Windows clipboard lock
    /// via OpenClipboard (e.g. "MuMuNxMain"), or empty string if unlocked or owned by this process.
    /// </summary>
    public static string GetOpenClipboardBlockerName()
    {
        try
        {
            IntPtr h = GetOpenClipboardWindow();
            if (h == IntPtr.Zero) return "";
            GetWindowThreadProcessId(h, out uint pid);
            if (pid == 0 || pid == (uint)Environment.ProcessId) return "";
            using var p = System.Diagnostics.Process.GetProcessById((int)pid);
            return p.ProcessName ?? "";
        }
        catch
        {
            return "";
        }
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool EmptyClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetClipboardData(uint uFormat, IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalLock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GlobalUnlock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalFree(IntPtr hMem);

    /// <summary>
    /// Writes plain Unicode text directly to the Win32 clipboard (&lt;0.1 ms, zero COM/OLE flush stalls!).
    /// Returns false immediately if another process momentarily holds the clipboard lock so callers can retry cleanly.
    /// </summary>
    public static bool TrySetClipboardTextNative(IntPtr ownerHwnd, string text)
    {
        if (text == null) return false;
        if (!OpenClipboard(ownerHwnd))
            return false;

        IntPtr hGlobal = IntPtr.Zero;
        try
        {
            if (!EmptyClipboard())
                return false;

            int charCount = text.Length + 1;
            int byteCount = charCount * 2;
            hGlobal = GlobalAlloc(GMEM_MOVEABLE, (UIntPtr)byteCount);
            if (hGlobal == IntPtr.Zero)
                return false;

            IntPtr locked = GlobalLock(hGlobal);
            if (locked == IntPtr.Zero)
                return false;

            try
            {
                Marshal.Copy(text.ToCharArray(), 0, locked, text.Length);
                Marshal.WriteInt16(locked, text.Length * 2, 0);
            }
            finally
            {
                GlobalUnlock(hGlobal);
            }

            if (SetClipboardData(CF_UNICODETEXT, hGlobal) == IntPtr.Zero)
                return false;

            // Ownership of hGlobal transferred to Windows on success!
            hGlobal = IntPtr.Zero;
            return true;
        }
        finally
        {
            if (hGlobal != IntPtr.Zero)
                GlobalFree(hGlobal);
            CloseClipboard();
        }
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

    public static string GetCommonInstallerStartMenuShortcutPath()
    {
        string commonPrograms = Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms);
        return Path.Combine(commonPrograms, "BrokenPhone", "BrokenPhone.lnk");
    }

    public static string GetCommonDesktopShortcutPath()
    {
        string commonDesktop = Environment.GetFolderPath(Environment.SpecialFolder.CommonDesktopDirectory);
        return Path.Combine(commonDesktop, "BrokenPhone.lnk");
    }

    public static string GetUserDesktopShortcutPath()
    {
        string userDesktop = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
        return Path.Combine(userDesktop, "BrokenPhone.lnk");
    }

    public static string GetTaskbarPinnedDirectoryPath()
    {
        string appData = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
        return Path.Combine(appData, "Microsoft", "Internet Explorer", "Quick Launch", "User Pinned", "TaskBar");
    }

    public static string GetStartMenuPinnedDirectoryPath()
    {
        string appData = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
        return Path.Combine(appData, "Microsoft", "Internet Explorer", "Quick Launch", "User Pinned", "StartMenu");
    }

    public static string GetTaskbarPinnedShortcutPath()
    {
        return Path.Combine(GetTaskbarPinnedDirectoryPath(), "BrokenPhone.lnk");
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern void SHChangeNotify(uint wEventId, uint uFlags, IntPtr dwItem1, IntPtr dwItem2);

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern void SHChangeNotify(uint wEventId, uint uFlags, string? dwItem1, IntPtr dwItem2);

    private const uint SHCNE_UPDATEITEM = 0x00002000;
    private const uint SHCNE_ASSOCCHANGED = 0x08000000;
    private const uint SHCNF_IDLIST = 0x0000;
    private const uint SHCNF_PATHW = 0x0005;

    public static bool IsStartMenuShortcutPresent()
    {
        try
        {
            return File.Exists(GetCommonInstallerStartMenuShortcutPath())
                || File.Exists(GetInstallerStartMenuShortcutPath())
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

    private static string? TryReadShortcutTarget(string shortcutPath)
    {
        if (!File.Exists(shortcutPath)) return null;
        IShellLinkW? link = null;
        try
        {
            link = (IShellLinkW)new ShellLinkCom();
            var file = (IPersistFile)link;
            file.Load(shortcutPath, 0);
            var sb = new StringBuilder(1024);
            link.GetPath(sb, sb.Capacity, IntPtr.Zero, 0);
            return sb.Length > 0 ? sb.ToString() : null;
        }
        catch
        {
            return null;
        }
        finally
        {
            if (link != null)
            {
                try { Marshal.FinalReleaseComObject(link); } catch { }
            }
        }
    }

    private static bool RetargetPinnedDirectoryShortcuts(string dirPath, string exePath, string workDir)
    {
        bool changed = false;
        if (!Directory.Exists(dirPath)) return false;
        try
        {
            foreach (string lnkPath in Directory.EnumerateFiles(dirPath, "*.lnk", SearchOption.TopDirectoryOnly))
            {
                try
                {
                    string fileName = Path.GetFileName(lnkPath);
                    string? currentTarget = TryReadShortcutTarget(lnkPath);
                    bool isBrokenPhoneShortcut =
                        fileName.Contains("BrokenPhone", StringComparison.OrdinalIgnoreCase) ||
                        (!string.IsNullOrWhiteSpace(currentTarget) &&
                         Path.GetFileName(currentTarget).Equals("BrokenPhone.exe", StringComparison.OrdinalIgnoreCase));

                    if (!isBrokenPhoneShortcut) continue;

                    CreateShortcutNative(
                        lnkPath,
                        exePath,
                        workDir,
                        "BrokenPhone — Wireless Phone Mic, Clipboard & File Bridge");
                    SHChangeNotify(SHCNE_UPDATEITEM, SHCNF_PATHW, lnkPath, IntPtr.Zero);
                    changed = true;
                }
                catch { }
            }
        }
        catch { }
        return changed;
    }

    /// <summary>
    /// Repairs all BrokenPhone shortcuts (Taskbar pinned, Start Menu pinned, Start Menu programs,
    /// Desktop, and SendTo) so they point cleanly to the active installation path and removes stale
    /// per-user duplicates when the canonical per-machine Program Files shortcuts exist.
    /// </summary>
    public static bool RepairInstalledShortcuts(string? customExePath = null, bool removeDuplicateUserShortcuts = true)
    {
        try
        {
            string? exePath = string.IsNullOrWhiteSpace(customExePath) ? Environment.ProcessPath : customExePath;
            if (!IsRealAppExecutable(exePath)) return false;
            string workDir = Path.GetDirectoryName(exePath!) ?? "";
            bool anyShellChange = false;

            // 1. Always retarget every pinned Taskbar and Start Menu shortcut (including renamed pins)
            anyShellChange |= RetargetPinnedDirectoryShortcuts(GetTaskbarPinnedDirectoryPath(), exePath!, workDir);
            anyShellChange |= RetargetPinnedDirectoryShortcuts(GetStartMenuPinnedDirectoryPath(), exePath!, workDir);

            // 2. Start Menu shortcuts: deduplicate stale per-user AppData shortcuts when All-Users shortcut exists
            string commonStartLnk = GetCommonInstallerStartMenuShortcutPath();
            string userFolderLnk = GetInstallerStartMenuShortcutPath();
            string userFolderDir = GetInstallerStartMenuFolderPath();
            string userRootLnk = GetStartMenuShortcutPath();

            if (File.Exists(commonStartLnk) && removeDuplicateUserShortcuts)
            {
                try
                {
                    if (File.Exists(userRootLnk)) { File.Delete(userRootLnk); anyShellChange = true; }
                    if (Directory.Exists(userFolderDir)) { Directory.Delete(userFolderDir, recursive: true); anyShellChange = true; }
                }
                catch { }
            }
            else
            {
                if (File.Exists(userFolderLnk))
                {
                    CreateShortcutNative(userFolderLnk, exePath!, workDir, "BrokenPhone — Wireless Phone Mic, Clipboard & File Bridge");
                    SHChangeNotify(SHCNE_UPDATEITEM, SHCNF_PATHW, userFolderLnk, IntPtr.Zero);
                    anyShellChange = true;
                }
                if (File.Exists(userRootLnk))
                {
                    CreateShortcutNative(userRootLnk, exePath!, workDir, "BrokenPhone — Wireless Phone Mic, Clipboard & File Bridge");
                    SHChangeNotify(SHCNE_UPDATEITEM, SHCNF_PATHW, userRootLnk, IntPtr.Zero);
                    anyShellChange = true;
                }
            }

            // 3. Desktop shortcut: deduplicate stale per-user shortcut when Public Desktop shortcut exists, else retarget
            string commonDesktopLnk = GetCommonDesktopShortcutPath();
            string userDesktopLnk = GetUserDesktopShortcutPath();
            if (File.Exists(userDesktopLnk))
            {
                try
                {
                    if (File.Exists(commonDesktopLnk) && removeDuplicateUserShortcuts)
                    {
                        File.Delete(userDesktopLnk);
                        anyShellChange = true;
                    }
                    else
                    {
                        CreateShortcutNative(userDesktopLnk, exePath!, workDir, "BrokenPhone — Wireless Phone Mic, Clipboard & File Bridge");
                        SHChangeNotify(SHCNE_UPDATEITEM, SHCNF_PATHW, userDesktopLnk, IntPtr.Zero);
                        anyShellChange = true;
                    }
                }
                catch { }
            }

            // 4. Refresh SendTo shortcut if present
            string sendToLnk = GetSendToShortcutPath();
            if (File.Exists(sendToLnk))
            {
                try
                {
                    CreateShortcutNative(sendToLnk, exePath!, workDir, "Send selected files wirelessly to your phone via BrokenPhone");
                    SHChangeNotify(SHCNE_UPDATEITEM, SHCNF_PATHW, sendToLnk, IntPtr.Zero);
                    anyShellChange = true;
                }
                catch { }
            }

            if (anyShellChange)
            {
                try { SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_IDLIST, IntPtr.Zero, IntPtr.Zero); } catch { }
            }
            return true;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Ensures the Windows Start Menu shortcut exists on first launch (standalone/portable)
    /// and refreshes existing Start Menu / Taskbar / Desktop / SendTo shortcuts if the app moved.
    /// </summary>
    public static bool EnsureStartMenuShortcutUpToDate(bool autoCreateIfFirstRun)
    {
        try
        {
            string? exePath = Environment.ProcessPath;
            if (!IsRealAppExecutable(exePath)) return false;

            RepairInstalledShortcuts(exePath, removeDuplicateUserShortcuts: true);

            if (autoCreateIfFirstRun)
            {
                return IsStartMenuShortcutPresent() || SetStartMenuShortcut(true);
            }

            return IsStartMenuShortcutPresent();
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
