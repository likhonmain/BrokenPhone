using System.Windows;

namespace BrokenPhone.Setup;

public partial class App : Application
{
    protected override async void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        bool isUninstall = e.Args.Any(a => a.Equals("--uninstall", StringComparison.OrdinalIgnoreCase));
        bool isQuiet = e.Args.Any(a => a.Equals("--quiet", StringComparison.OrdinalIgnoreCase)
                                  || a.Equals("/S", StringComparison.OrdinalIgnoreCase));
        bool noLaunch = e.Args.Any(a => a.Equals("--no-launch", StringComparison.OrdinalIgnoreCase));

        if (isQuiet)
        {
            try
            {
                if (isUninstall)
                {
                    string dir = InstallerEngine.GetExistingInstallDirectory() ?? InstallerEngine.DefaultInstallDirectory;
                    await InstallerEngine.UninstallAsync(dir, new Progress<(int, string)>());
                }
                else
                {
                    var opts = new InstallOptions(
                        InstallDirectory: InstallerEngine.GetExistingInstallDirectory() ?? InstallerEngine.DefaultInstallDirectory,
                        CreateDesktopShortcut: true,
                        CreateStartMenuShortcut: true,
                        EnableAutoStart: true,
                        LaunchAfterInstall: !noLaunch);
                    await InstallerEngine.InstallAsync(opts, new Progress<(int, string)>());
                }
                Shutdown(0);
            }
            catch
            {
                Shutdown(1);
            }
            return;
        }

        var win = new SetupWindow(isUninstall);
        MainWindow = win;
        win.Show();
    }
}
