using System.IO;
using System.Runtime.InteropServices;

namespace BrokenPhone.App.Services;

/// <summary>
/// Reads the currently highlighted file(s) from the active Windows File Explorer window
/// OR the Windows Desktop (Progman / WorkerW) when the user presses Ctrl+Alt+S.
/// </summary>
public static class ExplorerSelectionHelper
{
    private const int SWC_DESKTOP = 0x08;
    private const int SWFO_NEEDDISPATCH = 0x01;

    public static List<string> GetSelectedExplorerPaths()
    {
        var results = new List<string>();
        IntPtr fg = NativeMethods.GetForegroundWindow();
        if (fg == IntPtr.Zero) return results;

        IntPtr fgRoot = NativeMethods.GetAncestor(fg, NativeMethods.GA_ROOT);
        if (fgRoot == IntPtr.Zero) fgRoot = fg;
        string fgClass = NativeMethods.GetWindowClassName(fgRoot);
        bool isDesktop = fgClass.Equals("Progman", StringComparison.OrdinalIgnoreCase)
                      || fgClass.Equals("WorkerW", StringComparison.OrdinalIgnoreCase);

        try
        {
            var shellType = Type.GetTypeFromProgID("Shell.Application");
            if (shellType == null) return results;

            dynamic? shell = Activator.CreateInstance(shellType);
            if (shell == null) return results;

            try
            {
                dynamic windows = shell.Windows();

                // 1) If Desktop is focused, query the Desktop ShellFolderView via FindWindowSW(SWC_DESKTOP)
                if (isDesktop)
                {
                    object empty = Type.Missing;
                    object loc = 0;
                    int desktopHwnd = 0;
                    dynamic? desktopWin = null;
                    try
                    {
                        desktopWin = windows.FindWindowSW(ref loc, ref empty, SWC_DESKTOP, out desktopHwnd, SWFO_NEEDDISPATCH);
                        ExtractSelectedFromWindow(desktopWin, results);
                    }
                    catch { }
                    finally
                    {
                        if (desktopWin != null) { try { Marshal.FinalReleaseComObject(desktopWin); } catch { } }
                    }

                    if (results.Count > 0)
                        return results.Distinct(StringComparer.OrdinalIgnoreCase).ToList();
                }

                // 2) Standard File Explorer windows (including tabbed Win11 Explorer)
                int count = (int)windows.Count;
                for (int i = 0; i < count; i++)
                {
                    dynamic? win = null;
                    try
                    {
                        win = windows.Item(i);
                        if (win == null) continue;
                        IntPtr hwnd = new IntPtr((long)win.HWND);
                        if (hwnd != fg && hwnd != fgRoot) continue;

                        ExtractSelectedFromWindow(win, results);
                        if (results.Count > 0) break;
                    }
                    catch { }
                    finally
                    {
                        if (win != null) { try { Marshal.FinalReleaseComObject(win); } catch { } }
                    }
                }
            }
            finally
            {
                try { Marshal.FinalReleaseComObject(shell); } catch { }
            }
        }
        catch { }

        return results.Distinct(StringComparer.OrdinalIgnoreCase).ToList();
    }

    private static void ExtractSelectedFromWindow(dynamic? win, List<string> results)
    {
        if (win == null) return;
        dynamic? doc = win.Document;
        if (doc == null) return;
        dynamic selected = doc.SelectedItems();
        int selCount = (int)selected.Count;
        for (int j = 0; j < selCount; j++)
        {
            string? path = selected.Item(j)?.Path as string;
            if (!string.IsNullOrWhiteSpace(path) && (File.Exists(path) || Directory.Exists(path)))
                results.Add(path);
        }
    }
}
