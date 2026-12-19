using System.IO;
using System.Windows;
using System.Windows.Input;

namespace BrokenPhone.Setup;

public partial class SetupWindow : Window
{
    private readonly bool _isUninstall;
    private string _installDir;
    private bool _completed;

    public SetupWindow(bool isUninstall)
    {
        _isUninstall = isUninstall;
        InitializeComponent();

        _installDir = InstallerEngine.GetExistingInstallDirectory() ?? InstallerEngine.DefaultInstallDirectory;
        TxtInstallDir.Text = _installDir;
        TxtInstallDir.ToolTip = _installDir;

        if (_isUninstall)
        {
            Title = "Uninstall BrokenPhone";
            TxtHeaderTitle.Text = "Uninstall BrokenPhone";
            TxtHeaderSub.Text = "Clean removal · Preserves your saved config";
            InstallPanel.Visibility = Visibility.Collapsed;
            UninstallPanel.Visibility = Visibility.Visible;
            BtnAction.Content = "Uninstall";
            TxtFooterNote.Text = _installDir;
        }
    }

    private void TitleBar_Drag(object sender, MouseButtonEventArgs e)
    {
        if (e.LeftButton == MouseButtonState.Pressed)
        {
            try { DragMove(); } catch { }
        }
    }

    private void BtnBrowse_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFolderDialog
        {
            Title = "Choose Install Location for BrokenPhone",
            InitialDirectory = Directory.Exists(_installDir)
                ? _installDir
                : Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData)
        };

        if (dlg.ShowDialog(this) == true && !string.IsNullOrWhiteSpace(dlg.FolderName))
        {
            string chosen = dlg.FolderName;
            if (!chosen.EndsWith("BrokenPhone", StringComparison.OrdinalIgnoreCase))
                chosen = Path.Combine(chosen, "BrokenPhone");
            _installDir = chosen;
            TxtInstallDir.Text = _installDir;
            TxtInstallDir.ToolTip = _installDir;
        }
    }

    private async void BtnAction_Click(object sender, RoutedEventArgs e)
    {
        if (_completed)
        {
            Close();
            return;
        }

        BtnAction.IsEnabled = false;
        BtnCancel.IsEnabled = false;

        try
        {
            if (_isUninstall)
            {
                UninstallProgressPanel.Visibility = Visibility.Visible;
                var prog = new Progress<(int Percent, string Status)>(p =>
                {
                    TxtUninstallStatus.Text = p.Status;
                });
                await InstallerEngine.UninstallAsync(_installDir, prog);
                _completed = true;
                BtnAction.Content = "Finish";
                BtnAction.IsEnabled = true;
                TxtHeaderSub.Text = "BrokenPhone was removed cleanly.";
            }
            else
            {
                ProgressPanel.Visibility = Visibility.Visible;
                var opts = new InstallOptions(
                    InstallDirectory: _installDir,
                    CreateDesktopShortcut: ChkDesktopShortcut.IsChecked == true,
                    CreateStartMenuShortcut: ChkStartMenu.IsChecked == true,
                    EnableAutoStart: ChkAutoStart.IsChecked == true,
                    LaunchAfterInstall: ChkLaunchAfter.IsChecked == true);

                var prog = new Progress<(int Percent, string Status)>(p =>
                {
                    TxtProgressStatus.Text = p.Status;
                    double maxW = Math.Max(100, InstallPanel.ActualWidth - 4);
                    ProgressFill.Width = maxW * Math.Clamp(p.Percent, 0, 100) / 100.0;
                });

                await InstallerEngine.InstallAsync(opts, prog);
                _completed = true;
                BtnAction.Content = "Done";
                BtnAction.IsEnabled = true;
                TxtFooterNote.Text = opts.CreateDesktopShortcut || opts.CreateStartMenuShortcut
                    ? "Installed · Shortcuts created!"
                    : "Installed successfully!";

                if (opts.LaunchAfterInstall)
                {
                    await Task.Delay(500);
                    Close();
                }
            }
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"Setup encountered an error:\n\n{ex.Message}", "BrokenPhone Setup",
                MessageBoxButton.OK, MessageBoxImage.Error);
            BtnAction.IsEnabled = true;
            BtnCancel.IsEnabled = true;
        }
    }

    private void BtnClose_Click(object sender, RoutedEventArgs e) => Close();
}
