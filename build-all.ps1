param(
    [switch]$Release,
    [switch]$PublishWindows,
    [switch]$SkipAndroid,
    [switch]$SkipWindows,
    [switch]$InstallToDevice,
    [string]$AdbTarget = ""
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path

function Find-DotnetExe {
    $userDotnet = Join-Path $env:USERPROFILE ".dotnet\dotnet.exe"
    if (Test-Path $userDotnet) { return $userDotnet }
    $cmd = Get-Command dotnet -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return "dotnet"
}

function Find-IsccExe {
    $cmd = Get-Command iscc -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($p in @(
        "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe",
        "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
        "$env:ProgramFiles\Inno Setup 6\ISCC.exe"
    )) {
        if (Test-Path $p) { return $p }
    }
    return $null
}

function Find-WixExe {
    $cmd = Get-Command wix -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $userWix = Join-Path $env:USERPROFILE ".dotnet\tools\wix.exe"
    if (Test-Path $userWix) { return $userWix }
    return $null
}

if (-not $SkipWindows) {
    $dotnet = Find-DotnetExe
    $cfg = if ($Release -or $PublishWindows) { "Release" } else { "Debug" }

    $shellBuild = Join-Path $Root "windows\BrokenPhone.ShellExt\build-shellext.ps1"
    $shellDll = Join-Path $Root "windows\BrokenPhone.ShellExt\bin\BrokenPhone.ShellExt.dll"
    if ((Test-Path $shellBuild) -and (-not (Test-Path $shellDll))) {
        Write-Host "=== Building Windows 11 Native Shell Extension ===" -ForegroundColor Cyan
        & powershell -ExecutionPolicy Bypass -File $shellBuild
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    Write-Host "=== Building BrokenPhone Windows ($cfg) ===" -ForegroundColor Cyan
    & $dotnet build "$Root\windows\BrokenPhone.sln" -c $cfg
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "=== Running Windows Test Suite ===" -ForegroundColor Cyan
    & $dotnet test "$Root\windows\BrokenPhone.Tests\BrokenPhone.Tests.csproj" -c $cfg --no-build
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    if ($PublishWindows) {
        [xml]$appCsproj = Get-Content "$Root\windows\BrokenPhone.App\BrokenPhone.App.csproj"
        $appVersion = ($appCsproj.Project.PropertyGroup | ForEach-Object { $_.Version } | Where-Object { $_ } | Select-Object -First 1)
        if ([string]::IsNullOrWhiteSpace($appVersion)) { $appVersion = "2.0.0" }

        $releaseDir = Join-Path $Root "release"
        $installerDir = Join-Path $Root "windows\installer"
        $appStage = Join-Path $installerDir "stage\app"
        $portableStage = Join-Path $installerDir "stage\portable"

        foreach ($d in @($appStage, $portableStage)) {
            if (Test-Path $d) { Remove-Item -Recurse -Force $d }
        }
        New-Item -ItemType Directory -Force -Path $releaseDir, $appStage, $portableStage | Out-Null

        Write-Host "=== 1/4 Publishing Self-Contained App Payload (for EXE & MSI Installers) ===" -ForegroundColor Cyan
        & $dotnet publish "$Root\windows\BrokenPhone.App\BrokenPhone.App.csproj" `
            -c Release -r win-x64 --self-contained true `
            -p:PublishSingleFile=false -p:DebugType=None -p:DebugSymbols=false `
            -o $appStage
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

        Write-Host "=== 2/4 Publishing Self-Contained Portable Package (Zero Signing / Zero Install) ===" -ForegroundColor Cyan
        & $dotnet publish "$Root\windows\BrokenPhone.App\BrokenPhone.App.csproj" `
            -c Release -r win-x64 --self-contained true `
            -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true `
            -p:EnableCompressionInSingleFile=true -p:ExcludeShellExt=true `
            -p:DebugType=None -p:DebugSymbols=false `
            -o $portableStage
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

        Set-Content -Path (Join-Path $portableStage "portable.mode") -Value "Portable mode enabled: settings and staging stay inside ./Data." -Encoding UTF8
        @"
BrokenPhone v$appVersion — Portable Edition (Windows x64, Self-Contained)
==========================================================================
- No installation, no .NET runtime download, and no signing required.
- Extract this folder anywhere and run BrokenPhone.exe directly.
- Because 'portable.mode' is present next to BrokenPhone.exe, your config
  and temporary staging are stored locally in the './Data' folder without
  automatically modifying Windows Registry, Start Menu, or Explorer menus.
"@ | Set-Content -Path (Join-Path $portableStage "README-Portable.txt") -Encoding UTF8

        $portableZip = Join-Path $releaseDir "BrokenPhone-Windows-x64-Portable.zip"
        if (Test-Path $portableZip) { Remove-Item -Force $portableZip }
        Compress-Archive -Path "$portableStage\*" -DestinationPath $portableZip -CompressionLevel Optimal
        Write-Host "Portable Ready: $portableZip" -ForegroundColor Green

        Write-Host "=== 3/4 Building Inno Setup Standard Windows Installer (.exe) ===" -ForegroundColor Cyan
        $iscc = Find-IsccExe
        if (-not $iscc) {
            throw "Inno Setup 6 (ISCC.exe) not found. Install via: winget install JRSoftware.InnoSetup"
        }
        $isccOutDir = Join-Path $installerDir "out"
        if (Test-Path $isccOutDir) { Remove-Item -Recurse -Force $isccOutDir }
        New-Item -ItemType Directory -Force -Path $isccOutDir | Out-Null

        $isccBuilt = $false
        for ($attempt = 1; $attempt -le 3; $attempt++) {
            $baseName = if ($attempt -eq 1) { "BrokenPhone-Windows-x64-Setup" } else { "BrokenPhone-Windows-x64-Setup-$attempt" }
            & $iscc `
                "/DMyAppVersion=$appVersion" `
                "/DSourceDir=$appStage" `
                "/DOutputDir=$isccOutDir" `
                "/DOutputBaseFilename=$baseName" `
                (Join-Path $installerDir "BrokenPhone.iss")
            if ($LASTEXITCODE -eq 0) {
                Copy-Item (Join-Path $isccOutDir "$baseName.exe") (Join-Path $releaseDir "BrokenPhone-Windows-x64-Setup.exe") -Force
                $isccBuilt = $true
                break
            }
            Write-Warning "ISCC attempt $attempt failed (possible AV scan lock during resource update). Retrying in 2s..."
            Start-Sleep -Seconds 2
        }
        if (-not $isccBuilt) { exit 1 }
        Write-Host "Setup EXE Ready: $(Join-Path $releaseDir 'BrokenPhone-Windows-x64-Setup.exe')" -ForegroundColor Green

        Write-Host "=== 4/4 Building WiX v5 Windows Installer (.msi) ===" -ForegroundColor Cyan
        $wix = Find-WixExe
        if (-not $wix) {
            throw "WiX v5 (wix.exe) not found. Install via: dotnet tool install --global wix --version 5.0.2"
        }
        $msiOut = Join-Path $releaseDir "BrokenPhone-Windows-x64.msi"
        if (Test-Path $msiOut) { Remove-Item -Force $msiOut }
        & $wix build `
            -arch x64 `
            -pdbtype none `
            -ext WixToolset.UI.wixext `
            -ext WixToolset.Util.wixext `
            -d "ProductVersion=$appVersion" `
            -d "PublishDir=$appStage" `
            -d "IconPath=$Root\windows\BrokenPhone.App\Assets\BrokenPhone.ico" `
            -d "LicenseRtf=$installerDir\License.rtf" `
            -o $msiOut `
            (Join-Path $installerDir "BrokenPhone.wxs")
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        Write-Host "MSI Ready: $msiOut" -ForegroundColor Green

        Get-Item `
            (Join-Path $releaseDir "BrokenPhone-Windows-x64-Setup.exe"), `
            (Join-Path $releaseDir "BrokenPhone-Windows-x64.msi"), `
            (Join-Path $releaseDir "BrokenPhone-Windows-x64-Portable.zip") |
            Select-Object Name, @{N="SizeMB";E={[math]::Round($_.Length/1MB,2)}} | Format-Table -AutoSize
    }
}

if (-not $SkipAndroid) {
    Write-Host "=== Building BrokenPhone Android APK ===" -ForegroundColor Cyan
    if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\javac.exe")) {
        foreach ($jdk in @("C:\Program Files\Android\Android Studio\jbr", "C:\Program Files\Eclipse Adoptium\jdk-17.0.20.8-hotspot")) {
            if (Test-Path "$jdk\bin\javac.exe") { $env:JAVA_HOME = $jdk; break }
        }
    }
    if (-not $env:ANDROID_HOME) {
        $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
    }
    $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

    $gradle = Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.13-bin" -Recurse -Filter "gradle.bat" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
    if (-not $gradle) {
        $gradle = "gradle"
    }

    Push-Location "$Root\android"
    try {
        $task = if ($Release) { "assembleRelease" } else { "assembleDebug" }
        & $gradle $task --no-daemon
    } finally {
        Pop-Location
    }

    $apk = if ($Release) {
        "$Root\android\app\build\outputs\apk\release\app-release.apk"
    } else {
        "$Root\android\app\build\outputs\apk\debug\app-debug.apk"
    }
    if ($Release -and (Test-Path $apk)) {
        $releaseDir = Join-Path $Root "release"
        New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
        $verMatch = Select-String -Path "$Root\android\app\build.gradle.kts" -Pattern 'versionName\s*=\s*"([^"]+)"' | Select-Object -First 1
        $apkVer = if ($verMatch) { $verMatch.Matches[0].Groups[1].Value } else { "2.0.1" }
        Copy-Item $apk (Join-Path $releaseDir "BrokenPhone-Android-v$apkVer.apk") -Force
    }
    Write-Host "APK Ready: $apk" -ForegroundColor Green

    if ($InstallToDevice -and (Test-Path $apk)) {
        $adbArgs = @()
        if ($AdbTarget) { $adbArgs += @("-s", $AdbTarget) }
        $adbArgs += @("install", "-r", $apk)
        Write-Host "=== Installing APK via ADB ===" -ForegroundColor Cyan
        & adb @adbArgs
    }
}
