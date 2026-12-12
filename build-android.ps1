# Cross-compile RustRender JNI native library for Android ARM64 (Adreno / Mali / PojavLauncher)
# Strictly caps Cargo parallelism to 4 threads (-j 4) so the host machine stays responsive.

param(
    [int]$Jobs = 4,
    [int]$AndroidApiLevel = 26
)

$ErrorActionPreference = "Stop"

if (-not $env:ANDROID_NDK_HOME) {
    Write-Host "[ERROR] ANDROID_NDK_HOME is not set. Install Android NDK (r25c/r26d+) and set ANDROID_NDK_HOME." -ForegroundColor Red
    exit 1
}

$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
$env:CARGO_BUILD_JOBS = "$Jobs"

Write-Host "[RustRender] Ensuring aarch64-linux-android target is installed..."
rustup target add aarch64-linux-android

$toolchainBin = Join-Path $env:ANDROID_NDK_HOME "toolchains\llvm\prebuilt\windows-x86_64\bin"
$linker = Join-Path $toolchainBin "aarch64-linux-android$AndroidApiLevel-clang.cmd"
if (-not (Test-Path $linker)) {
    Write-Host "[ERROR] NDK clang linker not found at: $linker" -ForegroundColor Red
    exit 1
}

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $linker
$env:CC_aarch64_linux_android = $linker
$env:AR_aarch64_linux_android = Join-Path $toolchainBin "llvm-ar.exe"

Write-Host "[RustRender] Building librustrender_jni.so for aarch64-linux-android (jobs=$Jobs)..."
cargo build -p rustrender-jni --release --target aarch64-linux-android -j $Jobs

$soPath = "target\aarch64-linux-android\release\librustrender_jni.so"
if (Test-Path $soPath) {
    $sizeMb = [Math]::Round((Get-Item $soPath).Length / 1MB, 2)
    Write-Host "[SUCCESS] Built $soPath ($sizeMb MiB) — ready to bundle into Fabric 1.21.1 mod or PojavLauncher!" -ForegroundColor Green
}
