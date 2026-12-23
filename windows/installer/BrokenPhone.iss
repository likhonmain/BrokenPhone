; ============================================================================
; BrokenPhone — Standard Windows x64 Setup Installer (Inno Setup 6)
; Unified Per-Machine Canonical Path: C:\Program Files\BrokenPhone
; Matches BrokenPhone.wxs (MSI) 1:1 so .exe and .msi NEVER split install paths,
; cleanly migrate legacy per-user AppData installs or cross-switch EXE <-> MSI,
; update all pinned Taskbar / Start Menu / Desktop / SendTo shortcuts,
; refresh Firewall rules + Sparse MSIX, and relaunch unelevated cleanly.
; ============================================================================

#ifndef MyAppVersion
  #define MyAppVersion "2.0.3"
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
; Canonical path shared with MSI (C:\Program Files\BrokenPhone) — never inherit stale AppData path
DefaultDirName={autopf}\{#MyAppName}
UsePreviousAppDir=no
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
PrivilegesRequired=admin
MinVersion=10.0.19041
CloseApplications=no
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
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs restartreplace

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
; Reset all old/stale BrokenPhone Firewall rules and register clean inbound TCP & UDP allow rules for {app}\BrokenPhone.exe
Filename: "{sys}\cmd.exe"; Parameters: "/c netsh advfirewall firewall delete rule name=""BrokenPhone"" >nul 2>&1 & netsh advfirewall firewall add rule name=""BrokenPhone"" dir=in action=allow program=""{app}\{#MyAppExeName}"" enable=yes profile=private,public protocol=TCP & netsh advfirewall firewall add rule name=""BrokenPhone"" dir=in action=allow program=""{app}\{#MyAppExeName}"" enable=yes profile=private,public protocol=UDP"; Flags: runhidden waituntilterminated
; Repair Taskbar pinned shortcuts, deduplicate legacy Start Menu/Desktop shortcuts, refresh HKCU Run/Shell & Sparse MSIX as original desktop user
Filename: "{app}\{#MyAppExeName}"; Parameters: "--repair-integration"; Flags: runasoriginaluser runhidden waituntilterminated
; Interactive finish checkbox: launch unelevated as original desktop user (preserves Explorer drag-and-drop UIPI)
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,{#StringChange(MyAppName, '&', '&&')}}"; Flags: runasoriginaluser nowait postinstall skipifsilent
; Silent upgrade relaunch: if BrokenPhone was running prior to upgrade, restart cleanly minimized in tray
Filename: "{app}\{#MyAppExeName}"; Parameters: "--minimized"; Flags: runasoriginaluser nowait skipifnotsilent; Check: ShouldRelaunchAfterSilentInstall

[UninstallRun]
Filename: "taskkill.exe"; Parameters: "/IM {#MyAppExeName} /F"; Flags: runhidden waituntilterminated; RunOnceId: "StopBrokenPhone"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""BrokenPhone"" program=""{app}\{#MyAppExeName}"""; Flags: runhidden waituntilterminated; RunOnceId: "RemoveFirewallRules"
Filename: "powershell.exe"; Parameters: "-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command ""Get-AppxPackage -Name 'Likhon.BrokenPhone.ShellExt' -ErrorAction SilentlyContinue | Remove-AppxPackage -ErrorAction SilentlyContinue"""; Flags: runhidden waituntilterminated; RunOnceId: "RemoveSparseMsix"

[UninstallDelete]
Type: files; Name: "{usersendto}\{#MyAppName}.lnk"
Type: files; Name: "{userprograms}\{#MyAppName}.lnk"
Type: files; Name: "{app}\{#MyAppExeName}.old*"
Type: files; Name: "{app}\BrokenPhone.ShellExt.dll.old*"

[Code]
var
  WasRunningBeforeInstall: Boolean;

function IsBrokenPhoneRunning(): Boolean;
var
  ResultCode: Integer;
begin
  Result :=
    Exec(
      ExpandConstant('{cmd}'),
      '/C tasklist /NH /FI "IMAGENAME eq {#MyAppExeName}" | find /I "{#MyAppExeName}" >nul',
      '',
      SW_HIDE,
      ewWaitUntilTerminated,
      ResultCode
    ) and (ResultCode = 0);
end;

function ShouldRelaunchAfterSilentInstall(): Boolean;
begin
  Result := WasRunningBeforeInstall;
end;

procedure StopRunningBrokenPhone();
var
  ResultCode, WaitIdx: Integer;
begin
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM {#MyAppExeName} /F', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  for WaitIdx := 1 to 10 do
  begin
    if not IsBrokenPhoneRunning() then
      Break;
    Sleep(200);
  end;
  { Only terminate WerFault if a crashed/hung BrokenPhone process is still pinned alive }
  if IsBrokenPhoneRunning() then
  begin
    Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM WerFault.exe /F', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
    Sleep(300);
    Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM {#MyAppExeName} /F', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
    Sleep(300);
  end;
end;

procedure UninstallLegacyPerUserInnoIfPresent();
var
  LegacyDir, TargetDir, UninsPath: String;
  ResultCode, WaitIdx: Integer;
begin
  LegacyDir := RemoveBackslashUnlessRoot(ExpandConstant('{localappdata}\Programs\{#MyAppName}'));
  TargetDir := RemoveBackslashUnlessRoot(ExpandConstant('{app}'));
  if CompareText(LegacyDir, TargetDir) = 0 then
    Exit;

  UninsPath := LegacyDir + '\unins000.exe';
  if FileExists(UninsPath) then
  begin
    Exec(UninsPath, '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
    { Wait for Inno background _iu*.tmp worker to finish deleting unins000.exe and HKCU ARP key }
    for WaitIdx := 1 to 60 do
    begin
      if (not FileExists(UninsPath)) and
         (not RegKeyExists(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{9F3E7A12-4C8B-4E21-9A63-5D2B1F80C4E1}_is1')) then
        Break;
      Sleep(250);
    end;
    Sleep(400);
  end;

  if DirExists(LegacyDir) then
    DelTree(LegacyDir, True, True, True);

  RegDeleteKeyIncludingSubkeys(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{9F3E7A12-4C8B-4E21-9A63-5D2B1F80C4E1}_is1');
  RegDeleteKeyIncludingSubkeys(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Uninstall\BrokenPhone');

  { Remove stale per-user Start Menu shortcuts that would shadow or duplicate the Program Files All-Users shortcut }
  if DirExists(ExpandConstant('{userprograms}\{#MyAppName}')) then
    DelTree(ExpandConstant('{userprograms}\{#MyAppName}'), True, True, True);
  if FileExists(ExpandConstant('{userprograms}\{#MyAppName}.lnk')) then
    DeleteFile(ExpandConstant('{userprograms}\{#MyAppName}.lnk'));
end;

procedure UninstallExistingMsiIfPresent();
var
  PsCmd: String;
  ResultCode: Integer;
begin
  { Cleanly uninstall any existing BrokenPhone WiX MSI so switching MSI -> EXE leaves zero duplicate Installed Apps entries }
  PsCmd :=
    '-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "' +
    '$keys = Get-ChildItem ''HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall'',''HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall'' -EA SilentlyContinue; ' +
    'foreach ($k in $keys) { ' +
    '  $p = Get-ItemProperty $k.PSPath -EA SilentlyContinue; ' +
    '  if ($p.DisplayName -eq ''BrokenPhone'' -and $p.Publisher -eq ''Tanvir Ahamed Likhon'' -and $p.WindowsInstaller -eq 1) { ' +
    '    $code = $k.PSChildName; ' +
    '    if ($code -match ''^\{[0-9A-Fa-f-]+\}$'') { ' +
    '      Start-Process msiexec.exe -ArgumentList ''/x'', $code, ''/qn'', ''/norestart'' -Wait -WindowStyle Hidden; ' +
    '    } ' +
    '  } ' +
    '}"';
  Exec('powershell.exe', PsCmd, '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(400);
end;

procedure MoveLockedFileAside(const FilePath: String);
var
  BackupPath: String;
  ResultCode: Integer;
begin
  if not FileExists(FilePath) then
    Exit;

  BackupPath := FilePath + '.old';
  if FileExists(BackupPath) and (not DeleteFile(BackupPath)) then
    BackupPath := FilePath + '.old.' + GetDateTimeString('yyyymmddhhnnss', '', '');

  { If the file is locked by Explorer (e.g. ShellExt.dll) or WerFault, rename it aside so copy succeeds without reboot }
  if not RenameFile(FilePath, BackupPath) then
  begin
    Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM WerFault.exe /F', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
    Sleep(300);
    RenameFile(FilePath, BackupPath);
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  WasRunningBeforeInstall := IsBrokenPhoneRunning();
  StopRunningBrokenPhone();
  UninstallLegacyPerUserInnoIfPresent();
  UninstallExistingMsiIfPresent();
  MoveLockedFileAside(ExpandConstant('{app}\{#MyAppExeName}'));
  MoveLockedFileAside(ExpandConstant('{app}\BrokenPhone.ShellExt.dll'));
  Result := '';
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    DeleteFile(ExpandConstant('{app}\{#MyAppExeName}.old'));
    DeleteFile(ExpandConstant('{app}\BrokenPhone.ShellExt.dll.old'));
  end;
end;

function InitializeUninstall(): Boolean;
begin
  StopRunningBrokenPhone();
  Result := True;
end;
