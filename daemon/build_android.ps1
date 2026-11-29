$ErrorActionPreference = 'Stop'

$env:RUSTUP_HOME = if ($env:RUSTUP_HOME) { $env:RUSTUP_HOME } else { 'C:/Env/rustup' }
$env:CARGO_HOME = if ($env:CARGO_HOME) { $env:CARGO_HOME } else { 'C:/Env/cargo' }
$env:JAVA_HOME = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:/Env/jdk17' }
if ($env:Path -notlike '*C:/Env/cargo/bin*') {
    $env:Path = 'C:/Env/cargo/bin;' + $env:Path
}

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$destLib = Join-Path $scriptDir '..\app\src\main\jniLibs\arm64-v8a\libscene_daemon.so'
$destDir = Split-Path -Parent $destLib
if (-not (Test-Path $destDir)) {
    New-Item -ItemType Directory -Path $destDir -Force | Out-Null
}

Push-Location $scriptDir
try {
    Write-Host '[1/4] Running clippy...'
    cargo +stable clippy --locked --target aarch64-linux-android --all-targets -- -D warnings
    if ($LASTEXITCODE -ne 0) { throw 'Rust clippy failed' }

    Write-Host '[2/4] Building aarch64-linux-android release...'
    cargo +stable build --locked --target aarch64-linux-android --release
    if ($LASTEXITCODE -ne 0) { throw 'arm64 release build failed' }

    $binPath = Join-Path $scriptDir 'target\aarch64-linux-android\release\scene_daemon'
    if (-not (Test-Path $binPath)) {
        throw "Built binary not found: $binPath"
    }

    Write-Host '[3/4] Verifying embedded build_id & 16KB ELF alignment before packaging...'
    $bytes = [System.IO.File]::ReadAllBytes($binPath)
    $ascii = [System.Text.Encoding]::ASCII.GetString($bytes)
    $match = [regex]::Match($ascii, 'SCENE_DAEMON_BUILD_ID=([0-9A-Za-z._-]+)')
    if (-not $match.Success) {
        throw 'Embedded SCENE_DAEMON_BUILD_ID not found in compiled binary'
    }
    $buildId = $match.Groups[1].Value
    Write-Host "Embedded build_id: $buildId"

    $readelf = Get-ChildItem -Path 'C:\Env\ndk\*\toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe' -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1
    if (-not $readelf) {
        throw 'llvm-readelf.exe not found under C:\Env\ndk; cannot verify 16KB ELF alignment'
    }

    $phdrs = & $readelf.FullName -l $binPath
    if ($LASTEXITCODE -ne 0) { throw 'llvm-readelf execution failed' }
    $loads = @($phdrs | Select-String '^\s*LOAD\b')
    if ($loads.Count -eq 0) {
        throw 'No PT_LOAD segments parsed from ELF program headers'
    }
    $badAlign = @($loads | Where-Object { $_.Line -notmatch '0x4000\s*$' })
    if ($badAlign.Count -gt 0) {
        $loads | ForEach-Object { Write-Host $_.Line }
        throw 'ELF PT_LOAD segment is not 16KB (0x4000) aligned!'
    }
    Write-Host "ELF 16KB alignment verified ($($loads.Count) PT_LOAD segments)."

    Copy-Item -LiteralPath $binPath -Destination $destLib -Force
    Write-Host "[4/4] Packaged verified binary to $destLib ($((Get-Item $destLib).Length) bytes)"
} finally {
    Pop-Location
}
