; ============================================================================
; BrokenPhone — Standard Windows x64 Setup Installer (Inno Setup 6)
; Produces a self-contained, LZMA2-compressed native Windows setup wizard
; supporting All-Users (Program Files) and Per-User installs, clean upgrades,
; Windows Restart Manager, AppUserModelID shortcuts, and Explorer integration.
; ============================================================================

#ifndef MyAppVersion
  #define MyAppVersion "2.0.0"
#endif
#ifndef SourceDir
  #define SourceDir "stage\app"
#endif
#ifndef OutputDir
  #define OutputDir "..\..\release"
#endif
#ifndef OutputBaseFilename
  #define OutputBaseFilename "BrokenPhone-Windows-x64-Setup"
#endif

#define MyAppName "BrokenPhone"
#define MyAppPublisher "Tanvir Ahamed Likhon"
#define MyAppURL "https://github.com/likhonmain/BrokenPhone"
#define MyAppExeName "BrokenPhone.exe"
#define MyAppUserModelId "TanvirLikhon.BrokenPhone"

[Setup]
AppId={{9F3E7A12-4C8B-4E21-9A63-5D2B1F80C4E1}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}/issues
AppUpdatesURL={#MyAppURL}/releases
AppMutex=BrokenPhone_SingleInstance_Mutex
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
AllowNoIcons=yes
LicenseFile=..\..\LICENSE
OutputDir={#OutputDir}
OutputBaseFilename={#OutputBaseFilename}
SetupIconFile=..\BrokenPhone.App\Assets\BrokenPhone.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
UninstallDisplayName={#MyAppName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
MinVersion=10.0.19041
CloseApplications=yes
CloseApplicationsFilter=*.exe,*.dll
RestartApplications=no
ChangesAssociations=no
DisableWelcomePage=no
DisableDirPage=no
DisableProgramGroupPage=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"
Name: "autostart"; Description: "Start {#MyAppName} automatically with Windows (silently in tray)"; GroupDescription: "System Integration:"
Name: "contextmenu"; Description: "Add Windows Explorer right-click 'Send to {#MyAppName}' & Send To menu"; GroupDescription: "System Integration:"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[InstallDelete]
; Clean up legacy DIY setup uninstaller if upgrading over an earlier v1/v2.0 preview install
Type: files; Name: "{app}\Uninstall-BrokenPhone.exe"

[Icons]
Name: "{autoprograms}\{#MyAppName}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Comment: "Wireless Phone Mic, Two-Way Clipboard & File Bridge"; AppUserModelID: "{#MyAppUserModelId}"
Name: "{autoprograms}\{#MyAppName}\Uninstall {#MyAppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon; Comment: "Wireless Phone Mic, Two-Way Clipboard & File Bridge"; AppUserModelID: "{#MyAppUserModelId}"
Name: "{usersendto}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: contextmenu; Comment: "Send selected files wirelessly to your phone via BrokenPhone"

[Registry]
; Auto-start silently in tray for current user when selected
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "{#MyAppName}"; ValueData: """{app}\{#MyAppExeName}"" --minimized"; Flags: uninsdeletevalue; Tasks: autostart
; Classic Windows Explorer right-click menu ("Send to BrokenPhone")
Root: HKCU; Subkey: "Software\Classes\*\shell\BrokenPhoneSend"; ValueType: string; ValueName: ""; ValueData: "Send to {#MyAppName}"; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\*\shell\BrokenPhoneSend"; ValueType: string; ValueName: "Icon"; ValueData: """{app}\{#MyAppExeName}"",0"; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\*\shell\BrokenPhoneSend\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" --send ""%1"""; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\Directory\shell\BrokenPhoneSend"; ValueType: string; ValueName: ""; ValueData: "Send to {#MyAppName}"; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\Directory\shell\BrokenPhoneSend"; ValueType: string; ValueName: "Icon"; ValueData: """{app}\{#MyAppExeName}"",0"; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\Directory\shell\BrokenPhoneSend\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#MyAppExeName}"" --send ""%1"""; Tasks: contextmenu

[Run]
; Quietly register Windows 11 top-level Sparse MSIX shell extension if present and permitted
Filename: "powershell.exe"; Parameters: "-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command ""if (Test-Path '{app}\BrokenPhone.ShellExt.msix') {{ Add-AppxPackage -Path '{app}\BrokenPhone.ShellExt.msix' -ExternalLocation '{app}' -ErrorAction SilentlyContinue } elseif (Test-Path '{app}\AppxManifest.xml') {{ Add-AppxPackage -Register '{app}\AppxManifest.xml' -ExternalLocation '{app}' -ErrorAction SilentlyContinue }"""; Flags: runhidden waituntilterminated; Tasks: contextmenu
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,{#StringChange(MyAppName, '&', '&&')}}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "taskkill.exe"; Parameters: "/IM {#MyAppExeName} /F"; Flags: runhidden waituntilterminated; RunOnceId: "StopBrokenPhone"
Filename: "powershell.exe"; Parameters: "-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command ""Get-AppxPackage -Name 'Likhon.BrokenPhone.ShellExt' -ErrorAction SilentlyContinue | Remove-AppxPackage -ErrorAction SilentlyContinue"""; Flags: runhidden waituntilterminated; RunOnceId: "RemoveSparseMsix"

[UninstallDelete]
Type: files; Name: "{usersendto}\{#MyAppName}.lnk"
Type: files; Name: "{userprograms}\{#MyAppName}.lnk"

[Code]
procedure StopRunningBrokenPhone();
var
  ResultCode: Integer;
begin
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM {#MyAppExeName} /F', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  StopRunningBrokenPhone();
  { Remove legacy DIY BrokenPhone.Setup ARP entry so Windows Installed Apps does not show a duplicate }
  RegDeleteKeyIncludingSubkeys(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Uninstall\BrokenPhone');
  Result := '';
end;

function InitializeUninstall(): Boolean;
begin
  StopRunningBrokenPhone();
  Result := True;
end;
