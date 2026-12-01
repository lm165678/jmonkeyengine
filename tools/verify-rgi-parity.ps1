<#
.SYNOPSIS
Compiles an immutable engine baseline and the current engine, then performs ABBA runs.
.DESCRIPTION
Uses existing dependency jars and pre-extracted native libraries; it never builds or
starts the SDK. The supplied classpath must contain the application's plugin and
native dependencies (including the matching Bullet implementation when needed).
The same read-only asset directory, fixed simulation time and output settings are
used in both variants. Close unrelated GPU workloads before measuring. Fullscreen
results include the ordinary window path; GPU time excludes final presentation.
ThreadCpuTiming defaults to disabled. If enabled, Windows may quantize individual
samples to 0/15.625 ms; inspect total accumulated CPU time, including native driver
work, without interpreting zero samples as zero work. It does not isolate Java
submission overhead or prove that the migration has zero CPU cost. RunOrder can
be overridden for a targeted diagnostic; the default remains baseline/current/
current/baseline. All collected images must match regardless of ordering.
.EXAMPLE
./tools/verify-rgi-parity.ps1 -JavaHome C:/Java/jdk-25.0.5+8 `
    -AssetRoot D:/Projects/TestGame/assets -DependencyClasspathFile build/dependencies.txt `
    -NativeFolder build/natives -BaselineRevision fd0e1c268 `
    -ResourceOverrides jme3-effects/src/main/resources/Common/MatDefs/Post/Cinematic/HorizonAO.frag `
    -Scenes Scenes/TestScene2.j3o -Paths TiledDeferredGPU -Display -Fullscreen
#>
param(
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [Parameter(Mandatory = $true)][string]$AssetRoot,
    [Parameter(Mandatory = $true)][string]$DependencyClasspathFile,
    [Parameter(Mandatory = $true)][string]$NativeFolder,
    [string]$BaselineRevision = 'HEAD',
    [string[]]$ResourceOverrides = @(),
    [string[]]$Scenes = @('Scenes/TestScene2.j3o'),
    [string[]]$Paths = @('Forward', 'Deferred', 'TiledDeferredCPU', 'TiledDeferredGPU'),
    [string]$ResultsPath = 'build/rgi-parity-check',
    [int]$Width = 2560,
    [int]$Height = 1440,
    [int]$Warmup = 1000,
    [int]$Samples = 1200,
    # Adds native current-thread CPU timing overhead; disabled for normal A/B.
    [switch]$ThreadCpuTiming,
    [string[]]$RunOrder = @('baseline-a1', 'current-b1', 'current-b2', 'baseline-a2'),
    [switch]$Display,
    [switch]$Fullscreen
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
Push-Location $repo
try {
    $java = Join-Path $JavaHome 'bin/java.exe'
    $javac = Join-Path $JavaHome 'bin/javac.exe'
    $results = [IO.Path]::GetFullPath((Join-Path $repo $ResultsPath))
    New-Item -ItemType Directory -Force $results | Out-Null
    $baseline = Join-Path $results 'baseline'
    # A fresh output tree prevents removed/renamed classes surviving a rerun.
    $compilationRoot = Join-Path $results ('compiled-' + [Guid]::NewGuid().ToString('N'))
    Set-Content -LiteralPath (Join-Path $results 'latest-compilation.txt') $compilationRoot
    $dependencies = (Get-Content -LiteralPath $DependencyClasspathFile -Raw).Trim()
    $nativeDirectory = (Resolve-Path -LiteralPath $NativeFolder).Path.Replace('\', '/')
    $assets = (Resolve-Path -LiteralPath $AssetRoot).Path.Replace('\', '/')
    $revision = (& git rev-parse $BaselineRevision).Trim()
    if ($LASTEXITCODE -ne 0) {
        throw 'Cannot resolve baseline revision'
    }
    $manifest = Join-Path $baseline 'revision.txt'
    if (Test-Path -LiteralPath $manifest) {
        if ((Get-Content -LiteralPath $manifest -Raw).Trim() -ne $revision) {
            throw 'ResultsPath already contains a different baseline; choose another ResultsPath'
        }
    } else {
        New-Item -ItemType Directory -Force $baseline | Out-Null
        $archive = Join-Path $results 'baseline.tar'
        & git archive --format=tar --output=$archive $revision jme3-core/src jme3-effects/src jme3-desktop/src jme3-lwjgl3/src
        if ($LASTEXITCODE -ne 0) {
            throw 'Cannot snapshot baseline'
        }
        & tar -xf $archive -C $baseline
        if ($LASTEXITCODE -ne 0) {
            throw 'Cannot extract baseline'
        }
        Set-Content -LiteralPath $manifest $revision
    }
    foreach ($resource in $ResourceOverrides) {
        $destination = Join-Path $baseline $resource
        Copy-Item -LiteralPath $resource -Destination $destination
        Get-FileHash -LiteralPath $resource | Format-List | Out-File (Join-Path $results 'resource-overrides.txt') -Append
    }
    foreach ($variant in @('baseline', 'current')) {
        $sourceRoot = if ($variant -eq 'baseline') { $baseline } else { $repo }
        $variantRoot = Join-Path $compilationRoot $variant
        $classes = Join-Path $variantRoot 'classes'
        New-Item -ItemType Directory -Force $classes | Out-Null
        $sources = @('jme3-core', 'jme3-effects', 'jme3-desktop', 'jme3-lwjgl3') | ForEach-Object {
            & rg --files (Join-Path $sourceRoot "$_/src") -g '*.java' | Where-Object { $_ -notmatch '[\\/]test[\\/]' }
        }
        $compileArgs = Join-Path $variantRoot 'compile.args'
        $arguments = @('--release', '11', '-encoding', 'UTF-8', '-cp', ('"' + $dependencies + '"'), '-d', ('"' + $classes.Replace('\', '/') + '"'))
        $arguments += $sources | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }
        $arguments | Set-Content -LiteralPath $compileArgs
        & $javac '-J-Duser.language=en' "@$compileArgs" *> (Join-Path $variantRoot 'compile.log')
        if ($LASTEXITCODE -ne 0) {
            throw "Engine compilation failed: $variantRoot/compile.log"
        }
        $toolArgs = @('--release', '11', '-encoding', 'UTF-8', '-cp', ('"' + $classes.Replace('\', '/') + ';' + $dependencies + '"'), '-d', ('"' + $classes.Replace('\', '/') + '"'), 'tools/rgi/RgiSceneBenchmark.java')
        $toolArgs | Set-Content -LiteralPath $compileArgs
        & $javac '-J-Duser.language=en' "@$compileArgs" *> (Join-Path $variantRoot 'tool-compile.log')
        if ($LASTEXITCODE -ne 0) {
            throw "Harness compilation failed: $variantRoot/tool-compile.log"
        }
    }
    foreach ($scene in $Scenes) {
        $before = (Get-FileHash -LiteralPath (Join-Path $assets $scene)).Hash
        $sceneTag = [IO.Path]::GetFileNameWithoutExtension($scene)
        foreach ($path in $Paths) {
            $images = @{}
            foreach ($run in $RunOrder) {
                $variant = $run.Split('-')[0]
                if ($variant -ne 'baseline' -and $variant -ne 'current') {
                    throw "RunOrder must contain baseline-* or current-* labels"
                }
                $sourceRoot = if ($variant -eq 'baseline') { $baseline } else { $repo }
                $prefix = Join-Path $results "$sceneTag-$path-$run"
                $cp = (Join-Path $compilationRoot "$variant/classes") + ';'
                $cp += (Join-Path $sourceRoot 'jme3-core/src/main/resources') + ';'
                $cp += (Join-Path $sourceRoot 'jme3-effects/src/main/resources') + ';'
                $cp += (Join-Path $sourceRoot 'jme3-desktop/src/main/resources') + ';' + $dependencies
                $arguments = @('-Xmx5g', '--enable-native-access=ALL-UNNAMED', '--add-opens=java.base/java.nio=ALL-UNNAMED', '-Duser.language=en', '-Dcom.jme3.BufferAllocatorImplementation=com.jme3.util.PrimitiveAllocator')
                $properties = @{
                    assetRoot = $assets; nativeFolder = $nativeDirectory; scene = $scene; path = $path
                    output = $prefix.Replace('\', '/'); width = $Width; height = $Height
                    warmup = $Warmup; samples = $Samples
                    threadCpuTiming = $ThreadCpuTiming.IsPresent.ToString().ToLower()
                    display = $Display.IsPresent.ToString().ToLower(); fullscreen = $Fullscreen.IsPresent.ToString().ToLower()
                }
                foreach ($key in $properties.Keys) {
                    $arguments += '"-D' + $key + '=' + $properties[$key] + '"'
                }
                $arguments += @('-cp', ('"' + $cp.Replace('\', '/') + '"'), 'jme3tools.rgi.RgiSceneBenchmark')
                $arguments | Set-Content -LiteralPath "$prefix.args"
                & $java "@$prefix.args" *> "$prefix.log"
                if ($LASTEXITCODE -ne 0) {
                    throw "Native run failed: $prefix.log"
                }
                Write-Output "$sceneTag $path $run"
                Select-String -LiteralPath "$prefix.log" -Pattern '^RESULT|^STATS' | ForEach-Object { $_.Line }
                $images[$run] = (Get-FileHash -LiteralPath "$prefix.rgba").Hash
            }
            $images | ConvertTo-Json | Set-Content (Join-Path $results "$sceneTag-$path-image-hashes.json")
            Write-Output "Pixel equality across $($RunOrder -join ', '): $(($images.Values | Select-Object -Unique).Count -eq 1)"
            if (($images.Values | Select-Object -Unique).Count -ne 1) {
                throw "Pixel parity failed for $sceneTag/$path; inspect the saved images and logs"
            }
        }
        $after = (Get-FileHash -LiteralPath (Join-Path $assets $scene)).Hash
        if ($before -ne $after) {
            throw "Source scene changed during measurement: $scene"
        }
        "$scene $after" | Add-Content (Join-Path $results 'asset-hashes.txt')
    }
} finally {
    Pop-Location
}
