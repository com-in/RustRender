# Windows build & benchmark helper for RustRender (auto-resolves full desktop MSVC LIB + limits threads to 4)
param(
    [ValidateSet("test", "bench", "release-jni")]
    [string]$Mode = "bench",
    [int]$Jobs = 4
)

$ErrorActionPreference = "Stop"

$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
$env:CARGO_BUILD_JOBS = "$Jobs"
$env:RAYON_NUM_THREADS = "$Jobs"

# Prefer full desktop MSVC CRT (msvcrt.lib in lib\x64) if multiple VS installations exist
$vs2022Msvc = Get-ChildItem "C:\Program Files (x86)\Microsoft Visual Studio\2022\*\VC\Tools\MSVC\*" -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "lib\x64\msvcrt.lib") } |
    Sort-Object Name -Descending | Select-Object -First 1

$winSdk = Get-ChildItem "C:\Program Files (x86)\Windows Kits\10\Lib\*" -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "um\x64\kernel32.lib") } |
    Sort-Object Name -Descending | Select-Object -First 1

if ($vs2022Msvc -and $winSdk) {
    $msvcBin = Join-Path $vs2022Msvc.FullName "bin\Hostx64\x64"
    $msvcLib = Join-Path $vs2022Msvc.FullName "lib\x64"
    $umLib   = Join-Path $winSdk.FullName "um\x64"
    $ucrtLib = Join-Path $winSdk.FullName "ucrt\x64"
    $env:PATH = "$msvcBin;$env:PATH"
    $env:LIB = "$msvcLib;$umLib;$ucrtLib"
    $env:CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER = Join-Path $msvcBin "link.exe"
}

switch ($Mode) {
    "test" {
        cargo test --workspace -j $Jobs
    }
    "bench" {
        cargo run -p rustrender-cli --release -j $Jobs
    }
    "release-jni" {
        cargo build -p rustrender-jni --release -j $Jobs
    }
}
