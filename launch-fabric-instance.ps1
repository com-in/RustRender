# Launches an isolated Minecraft 1.21.1 Fabric client instance with RustRender loaded.
# Never modifies any existing PCL2/HMCL user saves or mods.
param(
    [switch]$SmokeTest,
    [int]$SmokeSeconds = 22
)

$ErrorActionPreference = "Stop"

$mcRoot = "D:\PCL2\.minecraft"
$manifestPath = "$mcRoot\versions\绿色版红石生电优化\绿色版红石生电优化.json"
$clientJar = "$mcRoot\versions\1.21.1\1.21.1.jar"
$libsDir = "$mcRoot\libraries"
$assetsDir = "$mcRoot\assets"
$javaExe = "D:\Java\zulu21\bin\java.exe"

$runDir = "F:\Projects\RustRender\bench-run\fabric-rustrender"
$modsDir = "$runDir\mods"
$nativesDir = "$runDir\natives"
New-Item -ItemType Directory -Force -Path $modsDir, $nativesDir | Out-Null

# Copy ONLY our compiled RustRender Fabric 1.21.1 mod jar
Copy-Item "F:\Projects\RustRender\fabric-mod\build\libs\rustrender-fabric-1.21.1-0.1.0.jar" "$modsDir\" -Force

# Write clean benchmark options.txt (1280x720, VSync off, uncapped FPS, 12 render distance)
@"
version:3955
overrideWidth:1280
overrideHeight:720
enableVsync:false
maxFps:260
renderDistance:12
simulationDistance:8
fullscreen:false
narrator:0
tutorialStep:none
"@ | Set-Content -Path "$runDir\options.txt" -Encoding ASCII

# Build exact classpath + extract Windows x64 LWJGL natives using Python
$cpFile = "$runDir\classpath.txt"
python -c "
import json, os, zipfile

with open(r'$manifestPath', encoding='utf-8') as f:
    j = json.load(f)

libs_dir = r'$libsDir'
nat_dir = r'$nativesDir'
cp = []
seen = set()

for lib in j.get('libraries', []):
    name = lib.get('name', '')
    parts = name.split(':')
    if len(parts) < 3:
        continue
    group, artifact, ver = parts[0], parts[1], parts[2]
    classifier = parts[3] if len(parts) > 3 else None

    # Skip non-Windows native classifiers
    if classifier and ('linux' in classifier or 'macos' in classifier or 'arm64' in classifier or 'x86' in classifier):
        continue

    rel_dir = os.path.join(*group.split('.'), artifact, ver)
    jar_name = f'{artifact}-{ver}-{classifier}.jar' if classifier else f'{artifact}-{ver}.jar'
    full = os.path.join(libs_dir, rel_dir, jar_name)
    if not os.path.exists(full):
        continue
    if classifier and 'windows' in classifier:
        with zipfile.ZipFile(full, 'r') as zf:
            for member in zf.namelist():
                if member.endswith('.dll'):
                    out = os.path.join(nat_dir, os.path.basename(member))
                    if not os.path.exists(out):
                        with open(out, 'wb') as wf:
                            wf.write(zf.read(member))
    if full not in seen:
        seen.add(full)
        cp.append(full)

cp.append(r'$clientJar')
with open(r'$cpFile', 'w', encoding='utf-8') as wf:
    wf.write(';'.join(cp))
print(f'Resolved {len(cp)} classpath entries.')
"

$cp = Get-Content $cpFile -Raw
$logOut = "$runDir\stdout.log"
$logErr = "$runDir\stderr.log"

$jvmArgs = @(
    "-Xmx3G",
    "-Xms1G",
    "-Djava.library.path=$nativesDir;F:\Projects\RustRender\target\release",
    "-Dfabric.gameJarPath=$clientJar",
    "-Drustrender.enabled=true",
    "-Drustrender.greedy=true",
    "-Drustrender.hud=true",
    "-Drustrender.surface=auto",
    "-cp", $cp,
    "net.fabricmc.loader.impl.launch.knot.KnotClient",
    "--username", "RustRenderBench",
    "--version", "1.21.1-RustRender",
    "--gameDir", $runDir,
    "--assetsDir", $assetsDir,
    "--assetIndex", "17",
    "--uuid", "00000000-0000-0000-0000-000000000001",
    "--accessToken", "0",
    "--userType", "legacy",
    "--width", "1280",
    "--height", "720"
)

if ($SmokeTest) {
    Write-Host "[RustRender] Launching live Minecraft 1.21.1 Fabric instance for ${SmokeSeconds}s verification..."
    $proc = Start-Process -FilePath $javaExe -ArgumentList $jvmArgs -WorkingDirectory $runDir -RedirectStandardOutput $logOut -RedirectStandardError $logErr -PassThru
    Start-Sleep -Seconds $SmokeSeconds
    if (-not $proc.HasExited) {
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        Write-Host "[RustRender] Instance ran cleanly for ${SmokeSeconds}s and was stopped."
    } else {
        Write-Host "[RustRender] Instance exited early with code $($proc.ExitCode)."
    }
    Write-Host "--- RUST-RENDER LOG EXCERPT ---"
    if (Test-Path $logOut) {
        Select-String -Path $logOut -Pattern "RustRender|FabricLoader|Loading Minecraft|ERROR|Exception|Vulkan" | Select-Object -First 40
    }
    if ((Test-Path $logErr) -and ((Get-Item $logErr).Length -gt 0)) {
        Write-Host "--- STDERR ---"
        Get-Content $logErr -Tail 25
    }
} else {
    Write-Host "[RustRender] Launching interactive Minecraft 1.21.1 Fabric + RustRender instance..."
    & $javaExe @jvmArgs
}
