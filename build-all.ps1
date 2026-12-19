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

if (-not $SkipWindows) {
    $dotnetCmd = Get-Command dotnet -ErrorAction SilentlyContinue
    $dotnet = if ($dotnetCmd) { $dotnetCmd.Source } else { "dotnet" }
    $userDotnet = Join-Path $env:USERPROFILE ".dotnet\dotnet.exe"
    if (Test-Path $userDotnet) {
        $dotnet = $userDotnet
    }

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
        $releaseDir = Join-Path $Root "release"
        $setupAppStage = Join-Path $Root "windows\BrokenPhone.Setup\obj\setup_app_stage"
        $setupOutStage = Join-Path $Root "windows\BrokenPhone.Setup\obj\setup_out"
        $payloadDir = Join-Path $Root "windows\BrokenPhone.Setup\Payload"
        $payloadZip = Join-Path $payloadDir "BrokenPhone.zip"

        foreach ($d in @($setupAppStage, $setupOutStage)) {
            if (Test-Path $d) { Remove-Item -Recurse -Force $d }
        }
        New-Item -ItemType Directory -Force -Path $releaseDir, $setupAppStage, $setupOutStage, $payloadDir | Out-Null

        Write-Host "=== Packaging Windows Installer Payload (Self-Contained) ===" -ForegroundColor Cyan
        & $dotnet publish "$Root\windows\BrokenPhone.App\BrokenPhone.App.csproj" `
            -c Release -r win-x64 --self-contained true `
            -p:PublishSingleFile=false -p:DebugType=None -p:DebugSymbols=false `
            -o $setupAppStage
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

        if (Test-Path $payloadZip) { Remove-Item -Force $payloadZip }
        Compress-Archive -Path "$setupAppStage\*" -DestinationPath $payloadZip -CompressionLevel Optimal

        Write-Host "=== Publishing Windows Standard Installer (BrokenPhone-Windows-x64-Setup.exe) ===" -ForegroundColor Cyan
        & $dotnet publish "$Root\windows\BrokenPhone.Setup\BrokenPhone.Setup.csproj" `
            -c Release -r win-x64 --self-contained true `
            -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true `
            -p:EnableCompressionInSingleFile=true -p:DebugType=None -p:DebugSymbols=false `
            -o $setupOutStage
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

        Copy-Item (Join-Path $setupOutStage "BrokenPhone-Setup.exe") (Join-Path $releaseDir "BrokenPhone-Windows-x64-Setup.exe") -Force

        Write-Host "Windows Installer Ready: $(Join-Path $releaseDir 'BrokenPhone-Windows-x64-Setup.exe')" -ForegroundColor Green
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
        Copy-Item $apk (Join-Path $releaseDir "BrokenPhone-Android-v2.0.0.apk") -Force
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
