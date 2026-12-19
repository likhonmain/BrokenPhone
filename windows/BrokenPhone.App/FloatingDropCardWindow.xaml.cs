using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using BrokenPhone.App.Services;
using BrokenPhone.Core.Clipboard;
using BrokenPhone.Core.Files;
using BrokenPhone.Core.Protocol;
using BrokenPhone.Core.Transports;
using WpfPoint = System.Windows.Point;
using WpfMouseEventArgs = System.Windows.Input.MouseEventArgs;

namespace BrokenPhone.App;

public partial class FloatingDropCardWindow : Window
{
    private readonly TransportOrchestrator _orchestrator;
    private readonly FileTransferEngine _fileEngine;
    private readonly WindowsClipboardBridge _clipBridge;
    private readonly Action<string, string> _notify;

    private ReceivedFileBatch? _currentBatch;
    private WpfPoint _dragStart;
    private bool _dragArmed;

    public FloatingDropCardWindow(
        TransportOrchestrator orchestrator,
        FileTransferEngine fileEngine,
        WindowsClipboardBridge clipBridge,
        Action<string, string> notify)
    {
        InitializeComponent();
        _orchestrator = orchestrator;
        _fileEngine = fileEngine;
        _clipBridge = clipBridge;
        _notify = notify;

        SourceInitialized += (_, _) =>
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            int ex = NativeMethods.GetWindowLong(hwnd, NativeMethods.GWL_EXSTYLE);
            NativeMethods.SetWindowLong(hwnd, NativeMethods.GWL_EXSTYLE,
                ex | NativeMethods.WS_EX_TOOLWINDOW | NativeMethods.WS_EX_NOACTIVATE);
        };

        Loaded += (_, _) => PositionAndRaiseTopmost();
    }

    public void ShowBatch(ReceivedFileBatch batch, string? customBanner = null)
    {
        if (batch.Files.Count == 0) return;
        _currentBatch = batch;

        var first = batch.Files[0];
        bool isPermanent = batch.Files.All(f => f.IsSavedPermanently);
        int hours = _orchestrator.Config.StagingAutoCleanHours;

        HeaderTitle.Text = customBanner
            ?? (isPermanent ? "From Phone · Saved permanently" : $"From Phone · Auto-cleans in {hours}h");

        if (batch.Files.Count == 1)
        {
            FileNameText.Text = first.FileName;
            FileMetaText.Text = $"{ClipboardSyncEngine.FormatBytes(first.FileSize)} · Drag card into any app";
        }
        else
        {
            FileNameText.Text = $"{batch.Files.Count} files ready";
            FileMetaText.Text = $"{ClipboardSyncEngine.FormatBytes(batch.TotalBytes)} · Drag card to drop all {batch.Files.Count}";
        }

        SmartPasteHint.Text = isPermanent
            ? "Saved · Ctrl+Alt+V & Drag ready"
            : "Ctrl+Alt+V Smart Paste armed";

        CopyBtn.Content = "Copy";
        SaveDefaultBtn.Content = isPermanent ? "Folder" : "Save";
        LoadThumbnail(first);

        bool wasHidden = !IsVisible;
        if (!IsVisible)
        {
            Show();
        }
        else if (WindowState == WindowState.Minimized)
        {
            WindowState = WindowState.Normal;
        }

        PositionAndRaiseTopmost();
        if (wasHidden) AnimateEntrance();
    }

    private void AnimateEntrance()
    {
        try
        {
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            CardRoot.BeginAnimation(OpacityProperty, new DoubleAnimation(0.0, 1.0, TimeSpan.FromMilliseconds(220)) { EasingFunction = ease });
            CardSlide.BeginAnimation(System.Windows.Media.TranslateTransform.YProperty,
                new DoubleAnimation(18.0, 0.0, TimeSpan.FromMilliseconds(260)) { EasingFunction = ease });
        }
        catch { }
    }

    /// <summary>Shows a live Floating Drop Card preview (using the latest received file if present, or a temp sample).</summary>
    public void ShowPreviewCard()
    {
        var recent = _fileEngine.GetRecentBatchesSnapshot().FirstOrDefault(b => b.Files.Any(f => File.Exists(f.LocalPath)));
        if (recent != null)
        {
            ShowBatch(recent, "Floating Drop Card · Live Preview");
            return;
        }

        try
        {
            string dir = Path.Combine(_fileEngine.StagingRoot, "_preview");
            Directory.CreateDirectory(dir);
            string samplePath = Path.Combine(dir, "BrokenPhone-Preview.txt");
            File.WriteAllText(samplePath, $"BrokenPhone Floating Drop Card Preview\r\nGenerated: {DateTime.Now:G}\r\nDrag this card into any app or press Ctrl+Alt+V!");
            var fi = new FileInfo(samplePath);
            var batch = new ReceivedFileBatch
            {
                BatchId = "preview",
                Action = FileTransferActions.FloatingCard,
                Persistence = FilePersistenceModes.Temporary,
                Files =
                {
                    new ReceivedFileItem
                    {
                        TransferId = "preview",
                        FileName = fi.Name,
                        MimeType = "text/plain",
                        FileSize = fi.Length,
                        LocalPath = samplePath,
                        IsSavedPermanently = false
                    }
                }
            };
            ShowBatch(batch, "Floating Drop Card · Live Preview");
        }
        catch { }
    }

    /// <summary>Loads an image thumbnail entirely in memory so the source file on disk is NEVER locked.</summary>
    public static BitmapImage? LoadNonLockingThumbnail(string filePath, int decodePixelWidth = 144)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath)) return null;
        try
        {
            byte[] bytes = File.ReadAllBytes(filePath);
            if (bytes.Length == 0) return null;
            using var ms = new MemoryStream(bytes);
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.DecodePixelWidth = decodePixelWidth;
            bmp.StreamSource = ms;
            bmp.EndInit();
            bmp.Freeze();
            return bmp;
        }
        catch
        {
            return null;
        }
    }

    private void LoadThumbnail(ReceivedFileItem item)
    {
        ThumbImage.Source = null;
        ThumbImage.Visibility = Visibility.Collapsed;
        FileTypeBadge.Visibility = Visibility.Visible;

        string ext = Path.GetExtension(item.FileName).TrimStart('.').ToUpperInvariant();
        FileTypeBadge.Text = string.IsNullOrWhiteSpace(ext) ? "FILE" : (ext.Length > 4 ? ext[..4] : ext);

        bool looksLikeImage = item.MimeType.StartsWith("image/", StringComparison.OrdinalIgnoreCase)
                           || ext is "JPG" or "JPEG" or "PNG" or "WEBP" or "BMP" or "GIF";

        if (looksLikeImage && !string.IsNullOrWhiteSpace(item.LocalPath) && File.Exists(item.LocalPath))
        {
            var bmp = LoadNonLockingThumbnail(item.LocalPath, 144);
            if (bmp != null)
            {
                ThumbImage.Source = bmp;
                ThumbImage.Visibility = Visibility.Visible;
                FileTypeBadge.Visibility = Visibility.Collapsed;
            }
        }
    }

    private void PositionAndRaiseTopmost()
    {
        try
        {
            UpdateLayout();
            var wa = SystemParameters.WorkArea;
            double cardW = ActualWidth > 0 ? ActualWidth : Width;
            double cardH = ActualHeight > 0 ? ActualHeight : Math.Max(208, DesiredSize.Height);

            Left = Math.Max(wa.Left + 12, wa.Right - cardW - 18);
            Top = Math.Max(wa.Top + 12, wa.Bottom - cardH - 22);

            Topmost = true;
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero)
            {
                NativeMethods.EnsureTopmostNoActivate(hwnd);
            }
        }
        catch { }
    }

    private void Header_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        try { DragMove(); } catch { }
    }

    private void DragSurface_MouseDown(object sender, MouseButtonEventArgs e)
    {
        _dragStart = e.GetPosition(DragSurface);
        _dragArmed = true;
    }

    private void DragSurface_MouseMove(object sender, WpfMouseEventArgs e)
    {
        if (!_dragArmed || e.LeftButton != MouseButtonState.Pressed || _currentBatch == null) return;
        WpfPoint pos = e.GetPosition(DragSurface);
        if (Math.Abs(pos.X - _dragStart.X) < 5 && Math.Abs(pos.Y - _dragStart.Y) < 5) return;

        _dragArmed = false;
        string[] paths = _currentBatch.Files
            .Select(f => f.LocalPath)
            .Where(p => !string.IsNullOrWhiteSpace(p) && File.Exists(p))
            .ToArray();
        if (paths.Length == 0) return;

        try
        {
            var data = new System.Windows.DataObject(System.Windows.DataFormats.FileDrop, paths);
            DragDrop.DoDragDrop(DragSurface, data, System.Windows.DragDropEffects.Copy);
        }
        catch { }
    }

    private void CopyBtn_Click(object sender, RoutedEventArgs e)
    {
        if (_currentBatch == null) return;
        var paths = _currentBatch.Files.Select(f => f.LocalPath).ToList();
        if (_clipBridge.CopyFilesToWindowsClipboard(paths))
        {
            CopyBtn.Content = "Copied ✓";
            _notify("Copied to Clipboard", "Press Ctrl+V in Explorer or any app to paste.");
        }
    }

    private void SaveDefaultBtn_Click(object sender, RoutedEventArgs e)
    {
        if (_currentBatch == null) return;
        string defaultDir = _orchestrator.Config.GetEffectiveDefaultPcSaveFolder();

        if (_currentBatch.Files.All(f => f.IsSavedPermanently))
        {
            OpenContainingFolder(_currentBatch.Files[0].LocalPath, defaultDir);
            return;
        }

        var saved = _fileEngine.SaveFilesToFolder(_currentBatch.Files, defaultDir);
        if (saved.Count > 0)
        {
            HeaderTitle.Text = "Saved to default folder";
            SaveDefaultBtn.Content = "Folder";
            _notify("Saved Permanently", $"Saved {saved.Count} file(s) to {defaultDir}");
        }
    }

    private void SaveAsBtn_Click(object sender, RoutedEventArgs e)
    {
        if (_currentBatch == null || _currentBatch.Files.Count == 0) return;
        RunSaveAsDialogForBatch(_currentBatch);
    }

    public void RunSaveAsDialogForBatch(ReceivedFileBatch batch)
    {
        if (batch.Files.Count == 0) return;
        string initialDir = _orchestrator.Config.GetEffectiveDefaultPcSaveFolder();
        try { Directory.CreateDirectory(initialDir); } catch { }

        if (batch.Files.Count == 1)
        {
            var item = batch.Files[0];
            var dlg = new Microsoft.Win32.SaveFileDialog
            {
                FileName = item.FileName,
                InitialDirectory = initialDir,
                Title = "Save File from Phone"
            };
            if (dlg.ShowDialog() == true)
            {
                string? dest = _fileEngine.SaveSingleFileToExactPath(item, dlg.FileName);
                if (dest != null)
                {
                    HeaderTitle.Text = "Saved permanently";
                    SaveDefaultBtn.Content = "Folder";
                    _notify("Saved Permanently", $"Saved to {dest}");
                }
            }
        }
        else
        {
            using var fbd = new System.Windows.Forms.FolderBrowserDialog
            {
                Description = $"Choose folder to save {batch.Files.Count} files from phone",
                SelectedPath = initialDir,
                UseDescriptionForTitle = true
            };
            if (fbd.ShowDialog() == System.Windows.Forms.DialogResult.OK && !string.IsNullOrWhiteSpace(fbd.SelectedPath))
            {
                var saved = _fileEngine.SaveFilesToFolder(batch.Files, fbd.SelectedPath);
                if (saved.Count > 0)
                {
                    HeaderTitle.Text = "Saved permanently";
                    SaveDefaultBtn.Content = "Folder";
                    _notify("Saved Permanently", $"Saved {saved.Count} files to {fbd.SelectedPath}");
                }
            }
        }
    }

    private void OpenBtn_Click(object sender, RoutedEventArgs e)
    {
        if (_currentBatch == null || _currentBatch.Files.Count == 0) return;
        string path = _currentBatch.Files[0].LocalPath;
        if (File.Exists(path))
        {
            try { Process.Start(new ProcessStartInfo(path) { UseShellExecute = true }); }
            catch { }
        }
    }

    private void CloseBtn_Click(object sender, RoutedEventArgs e) => Hide();

    private static void OpenContainingFolder(string filePath, string fallbackDir)
    {
        try
        {
            if (File.Exists(filePath))
                Process.Start("explorer.exe", $"/select,\"{filePath}\"");
            else if (Directory.Exists(fallbackDir))
                Process.Start("explorer.exe", $"\"{fallbackDir}\"");
        }
        catch { }
    }
}
