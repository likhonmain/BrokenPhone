param(
    [string]$OutDir = "d:\Antigravity\Broken-Apps\BrokenPhone\windows\BrokenPhone.ShellExt\bin"
)
$ErrorActionPreference = 'Stop'
$srcDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if (!(Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir | Out-Null }

$vcvars = "C:\Program Files (x86)\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
if (!(Test-Path $vcvars)) {
    throw "vcvars64.bat not found at $vcvars"
}

$cpp = Join-Path $srcDir "BrokenPhoneShellExt.cpp"
$def = Join-Path $srcDir "BrokenPhoneShellExt.def"
$dll = Join-Path $OutDir "BrokenPhone.ShellExt.dll"
$obj = Join-Path $OutDir "BrokenPhoneShellExt.obj"

$cmd = "`"$vcvars`" && cl.exe /nologo /O2 /MT /EHsc /std:c++17 /DUNICODE /D_UNICODE /Fo`"$obj`" `"$cpp`" /link /DLL /DEF:`"$def`" /OUT:`"$dll`" ole32.lib shell32.lib shlwapi.lib user32.lib"
cmd.exe /c $cmd
if ($LASTEXITCODE -ne 0) { throw "cl.exe failed with exit code $LASTEXITCODE" }

# Package Sparse MSIX + sign with local BrokenPhone code-signing cert (stored in CurrentUser\My)
$makeappx = (Get-ChildItem "C:\Program Files (x86)\Windows Kits\10\bin\*\x64\makeappx.exe" | Sort-Object FullName -Descending | Select-Object -First 1).FullName
$signtool = (Get-ChildItem "C:\Program Files (x86)\Windows Kits\10\bin\*\x64\signtool.exe" | Sort-Object FullName -Descending | Select-Object -First 1).FullName

if ($makeappx) {
    $stage = Join-Path $OutDir "msix_stage"
    if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
    New-Item -ItemType Directory -Path (Join-Path $stage "Msix") | Out-Null
    Copy-Item (Join-Path $srcDir "AppxManifest.xml") (Join-Path $stage "AppxManifest.xml")
    Copy-Item "d:\Antigravity\Broken-Apps\BrokenPhone\windows\BrokenPhone.App\Assets\Msix\*.png" (Join-Path $stage "Msix\")
    $msixPath = Join-Path $OutDir "BrokenPhone.ShellExt.msix"
    & $makeappx pack /d $stage /p $msixPath /nv /o
    if ($LASTEXITCODE -ne 0) { throw "makeappx pack failed with exit code $LASTEXITCODE" }

    if ($signtool) {
        $cert = Get-ChildItem Cert:\CurrentUser\My | Where-Object {
            $_.Subject -eq "CN=Tanvir Ahamed Likhon" -and $_.FriendlyName -eq "BrokenPhone ShellExt Dev Cert" -and $_.NotAfter -gt (Get-Date).AddDays(30)
        } | Select-Object -First 1
        if (-not $cert) {
            $cert = New-SelfSignedCertificate `
                -Type Custom `
                -Subject "CN=Tanvir Ahamed Likhon" `
                -FriendlyName "BrokenPhone ShellExt Dev Cert" `
                -KeyUsage DigitalSignature `
                -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}") `
                -CertStoreLocation "Cert:\CurrentUser\My" `
                -NotAfter (Get-Date).AddYears(5)
        }
        $cerPath = Join-Path $OutDir "BrokenPhone-ShellExt.cer"
        Export-Certificate -Cert $cert -FilePath $cerPath -Force | Out-Null
        & $signtool sign /fd SHA256 /sha1 $cert.Thumbprint $msixPath
        if ($LASTEXITCODE -ne 0) { throw "signtool failed with exit code $LASTEXITCODE" }
        Write-Host "Signed Sparse MSIX + exported public cert: $cerPath"
    }
    Write-Host "Built Sparse MSIX: $msixPath"
}

Write-Host "Built Shell Extension DLL: $dll ($((Get-Item $dll).Length) bytes)"
