# Build the unmodified MIT-licensed WinUHid UMDF 2.0 driver package on Windows x64.
# Upstream source: https://github.com/cgutman/WinUHid (MIT License, Copyright (c) 2025 Cameron Gutman)
#
# Prerequisites on the Windows build machine:
#   - Visual Studio 2022 Build Tools / Desktop C++ workload
#   - Windows SDK + Windows Driver Kit (WDK) for Windows 11
#   - git
#
# Output directory will contain the 4 files consumed by `build_setup_exe.ps1 -WinUHidDir <OutDir>`:
#   - WinUHidDriver.inf
#   - WinUHidDriver.cat
#   - WinUHidDriver.dll
#   - WinUHidCertificate.cer

param(
    [string]$OutDir = "",
    [string]$WorkDir = "",
    [string]$SourceDir = "",
    [string]$Commit = "d6cebbef5c7909168d1f881185be8f607d6aefd4",
    [string]$CertSubject = "CN=10RemoteHub WinUHid Local Driver"
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $OutDir) {
    $OutDir = Join-Path (Resolve-Path (Join-Path $ScriptDir "..\..")).Path "src-tauri\win-bins\winuhid"
}
if (-not $WorkDir) {
    $WorkDir = Join-Path $env:TEMP "10remotehub-winuhid-build"
}

$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
if (-not (Test-Path $vswhere)) {
    throw "vswhere.exe not found; install Visual Studio 2022 Build Tools with C++ and WDK."
}
$msbuild = & $vswhere -latest -products * -requires Microsoft.Component.MSBuild -find "MSBuild\**\Bin\MSBuild.exe" | Select-Object -First 1
if (-not $msbuild -or -not (Test-Path $msbuild)) {
    throw "MSBuild.exe not found; ensure Visual Studio 2022 Build Tools are installed."
}

$wdkBinRoot = "${env:ProgramFiles(x86)}\Windows Kits\10\bin"
$signtool = Get-ChildItem -Path $wdkBinRoot -Filter "signtool.exe" -Recurse -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match '\\x64\\signtool\.exe$' } |
    Sort-Object FullName -Descending |
    Select-Object -First 1 -ExpandProperty FullName
$inf2cat = Get-ChildItem -Path $wdkBinRoot -Filter "inf2cat.exe" -Recurse -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match '\\(x86|x64)\\inf2cat\.exe$' } |
    Sort-Object FullName -Descending |
    Select-Object -First 1 -ExpandProperty FullName
if (-not $signtool -or -not $inf2cat) {
    throw "signtool.exe or inf2cat.exe not found under '$wdkBinRoot'; install Windows Driver Kit (WDK)."
}

New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null
$repoDir = if ($SourceDir) { (Resolve-Path $SourceDir).Path } else { Join-Path $WorkDir "WinUHid" }
if (-not $SourceDir) {
    if (-not (Test-Path (Join-Path $repoDir ".git"))) {
        Write-Host "==> Cloning upstream MIT WinUHid..."
        git clone https://github.com/cgutman/WinUHid.git $repoDir
        if ($LASTEXITCODE -ne 0) { throw "git clone failed" }
    }
    Push-Location $repoDir
    try {
        git fetch --all --tags
        git checkout --force $Commit
        if ($LASTEXITCODE -ne 0) { throw "git checkout $Commit failed" }
    } finally {
        Pop-Location
    }
}

Push-Location $repoDir
try {
    Write-Host "==> Building WinUHid Driver (Release | x64)..."
    $driverProj = Join-Path $repoDir "WinUHid Driver\WinUHid Driver.vcxproj"
    & $msbuild $driverProj /p:Configuration=Release /p:Platform=x64 /p:SignMode=Off /p:SpectreMitigation=false /m /verbosity:minimal
    if ($LASTEXITCODE -ne 0) { throw "MSBuild WinUHid Driver failed" }
} finally {
    Pop-Location
}

$builtInf = Get-ChildItem -Path $repoDir -Filter "WinUHidDriver.inf" -Recurse |
    Where-Object { $_.FullName -match 'Release' -and $_.FullName -match 'x64' } |
    Select-Object -First 1
$builtDll = Get-ChildItem -Path $repoDir -Filter "WinUHidDriver.dll" -Recurse |
    Where-Object { $_.FullName -match 'Release' -and $_.FullName -match 'x64' } |
    Select-Object -First 1
if (-not $builtInf -or -not $builtDll) {
    throw "Built WinUHidDriver.inf or WinUHidDriver.dll not found under $repoDir"
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Copy-Item -Force $builtInf.FullName (Join-Path $OutDir "WinUHidDriver.inf")
Copy-Item -Force $builtDll.FullName (Join-Path $OutDir "WinUHidDriver.dll")

Write-Host "==> Generating self-signed code-signing certificate for UMDF driver..."
$cert = Get-ChildItem -Path Cert:\CurrentUser\My |
    Where-Object { $_.Subject -eq $CertSubject -and $_.HasPrivateKey } |
    Sort-Object NotAfter -Descending |
    Select-Object -First 1
if (-not $cert) {
    $cert = New-SelfSignedCertificate `
        -Type CodeSigningCert `
        -Subject $CertSubject `
        -KeyAlgorithm RSA `
        -KeyLength 2048 `
        -HashAlgorithm SHA256 `
        -CertStoreLocation "Cert:\CurrentUser\My" `
        -NotAfter (Get-Date).AddYears(10)
}
$dllOut = Join-Path $OutDir "WinUHidDriver.dll"
Write-Host "==> Signing WinUHidDriver.dll before generating catalog..."
& $signtool sign /v /fd SHA256 /sha1 $cert.Thumbprint $dllOut
if ($LASTEXITCODE -ne 0) { throw "signtool dll failed" }

Write-Host "==> Generating catalog (WinUHidDriver.cat) and signing..."
Remove-Item -Force -ErrorAction SilentlyContinue (Join-Path $OutDir "WinUHidCertificate.cer")
Remove-Item -Force -ErrorAction SilentlyContinue (Join-Path $OutDir "WinUHidDriver.cat")
& $inf2cat /driver:"$OutDir" /os:10_VB_X64,Server10_X64 /verbose
if ($LASTEXITCODE -ne 0) { throw "inf2cat failed" }

$catRaw = Get-ChildItem -Path $OutDir -Filter "winuhiddriver.cat" | Select-Object -First 1
if (-not $catRaw) { throw "inf2cat did not produce winuhiddriver.cat" }
$catOut = Join-Path $OutDir "WinUHidDriver.cat"
if ($catRaw.Name -cne "WinUHidDriver.cat") {
    Move-Item -Force $catRaw.FullName $catOut
}
& $signtool sign /v /fd SHA256 /sha1 $cert.Thumbprint $catOut
if ($LASTEXITCODE -ne 0) { throw "signtool cat failed" }

$cerOut = Join-Path $OutDir "WinUHidCertificate.cer"
Export-Certificate -Cert $cert -FilePath $cerOut -Force | Out-Null

foreach ($req in @("WinUHidDriver.inf", "WinUHidDriver.cat", "WinUHidDriver.dll", "WinUHidCertificate.cer")) {
    $p = Join-Path $OutDir $req
    if (-not (Test-Path -LiteralPath $p)) {
        throw "Expected WinUHid output missing: $p"
    }
}
Write-Host "==> Built signed WinUHid UMDF driver package in: $OutDir"
