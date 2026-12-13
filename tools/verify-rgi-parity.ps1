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
Each measurement requires a fresh results directory and writes measurement.json
with source fingerprints, settings, per-run hashes and completion state.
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
    # Optional current-host diagnostic; older baselines without this API fail explicitly.
    [switch]$WindowTiming,
    # Use for the generated independent-Draw submission baseline, in both variants.
    [switch]$DisableGpuScene,
    [string[]]$RunOrder = @('baseline-a1', 'current-b1', 'current-b2', 'baseline-a2'),
    [switch]$Display,
    [switch]$Fullscreen
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$measurement = $null
$measurementPath = $null
function Save-Measurement {
    $measurement | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $measurementPath -Encoding utf8
}
function Get-SourceFingerprint([string]$SourceRoot) {
    $records = foreach ($module in @('jme3-core', 'jme3-effects', 'jme3-desktop', 'jme3-lwjgl3')) {
        foreach ($file in (& rg --files (Join-Path $SourceRoot "$module/src") -g '!**/test/**')) {
            $absolute = [IO.Path]::GetFullPath($file)
            [pscustomobject]@{
                Path = [IO.Path]::GetRelativePath($SourceRoot, $absolute).Replace('\', '/')
                Sha256 = (Get-FileHash -LiteralPath $absolute -Algorithm SHA256).Hash
            }
        }
    }
    $records = @($records | Sort-Object Path)
    $text = ($records | ForEach-Object { "$($_.Path)`t$($_.Sha256)" }) -join "`n"
    $algorithm = [Security.Cryptography.SHA256]::Create()
    try {
        $hash = [BitConverter]::ToString($algorithm.ComputeHash([Text.Encoding]::UTF8.GetBytes($text))).Replace('-', '')
    } finally {
        $algorithm.Dispose()
    }
    [pscustomobject]@{ Sha256 = $hash; Files = $records }
}
Push-Location $repo
try {
    $java = Join-Path $JavaHome 'bin/java.exe'
    $javac = Join-Path $JavaHome 'bin/javac.exe'
    $results = if ([IO.Path]::IsPathRooted($ResultsPath)) {
        [IO.Path]::GetFullPath($ResultsPath)
    } else {
        [IO.Path]::GetFullPath((Join-Path $repo $ResultsPath))
    }
    if (Test-Path -LiteralPath $results) {
        $priorRuns = @(Get-ChildItem -LiteralPath $results -File | Where-Object {
            $_.Extension -in @('.log', '.rgba') -or $_.Name -eq 'measurement.json'
        })
        if ($priorRuns.Count -gt 0) {
            throw 'ResultsPath already contains measurement data; choose a fresh ResultsPath'
        }
    }
    if ($Width -le 0 -or $Height -le 0 -or $Warmup -lt 0 -or $Samples -lt 2) {
        throw 'Positive dimensions, nonnegative warmup and at least two samples are required'
    }
    if ($RunOrder.Count -eq 0 -or @($RunOrder | Select-Object -Unique).Count -ne $RunOrder.Count) {
        throw 'RunOrder must contain unique labels'
    }
    if ($Scenes.Count -eq 0 -or $Paths.Count -eq 0) {
        throw 'At least one scene and render path are required'
    }
    $sceneTags = @($Scenes | ForEach-Object { [IO.Path]::GetFileNameWithoutExtension($_) })
    if (@($sceneTags | Select-Object -Unique).Count -ne $sceneTags.Count) {
        throw 'Scene filenames must be distinct to avoid output collisions'
    }
    New-Item -ItemType Directory -Force $results | Out-Null
    $baseline = Join-Path $results 'baseline'
    # A fresh output tree prevents removed/renamed classes surviving a rerun.
    $compilationRoot = Join-Path $results ('compiled-' + [Guid]::NewGuid().ToString('N'))
    Set-Content -LiteralPath (Join-Path $results 'latest-compilation.txt') $compilationRoot
    # Java argument files treat backslashes as escapes inside quoted paths.
    $dependencies = (Get-Content -LiteralPath $DependencyClasspathFile -Raw).Trim().Replace('\', '/')
    $nativeDirectory = (Resolve-Path -LiteralPath $NativeFolder).Path.Replace('\', '/')
    $assets = (Resolve-Path -LiteralPath $AssetRoot).Path.Replace('\', '/')
    $revision = (& git rev-parse $BaselineRevision).Trim()
    if ($LASTEXITCODE -ne 0) {
        throw 'Cannot resolve baseline revision'
    }
    $measurementPath = Join-Path $results 'measurement.json'
    $measurement = [ordered]@{
        SchemaVersion = 1
        RunId = [Guid]::NewGuid().ToString('N')
        Status = 'Preparing'
        StartedUtc = [DateTime]::UtcNow.ToString('o')
        BaselineRevision = $revision
        HarnessSha256 = (Get-FileHash -LiteralPath 'tools/rgi/RgiSceneBenchmark.java').Hash
        Settings = [ordered]@{
            JavaHome = [IO.Path]::GetFullPath($JavaHome); AssetRoot = $assets
            DependencyClasspath = $dependencies; NativeFolder = $nativeDirectory
            Width = $Width; Height = $Height; Warmup = $Warmup; Samples = $Samples
            Display = $Display.IsPresent; Fullscreen = $Fullscreen.IsPresent
            ThreadCpuTiming = $ThreadCpuTiming.IsPresent
            WindowTiming = $WindowTiming.IsPresent
            GpuSceneEnabled = !$DisableGpuScene.IsPresent
            Scenes = @($Scenes); Paths = @($Paths); RunOrder = @($RunOrder)
            ResourceOverrides = @($ResourceOverrides)
        }
        Sources = [ordered]@{}
        Runs = @()
    }
    Save-Measurement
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
        $sourceFingerprint = Get-SourceFingerprint $sourceRoot
        $measurement.Sources[$variant] = $sourceFingerprint.Sha256
        $sourceFingerprint | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $results "$variant-source-hashes.json") -Encoding utf8
        Save-Measurement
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
    $measurement.Status = 'Running'
    Save-Measurement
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
                    measurementId = $measurement.RunId
                    warmup = $Warmup; samples = $Samples
                    threadCpuTiming = $ThreadCpuTiming.IsPresent.ToString().ToLower()
                    windowTiming = $WindowTiming.IsPresent.ToString().ToLower()
                    gpuScene = (!$DisableGpuScene.IsPresent).ToString().ToLower()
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
                $captureLines = @(Select-String -LiteralPath "$prefix.log" -Pattern '^CAPTURE ')
                if ($captureLines.Count -ne 1 -or $captureLines[0].Line -notmatch '^CAPTURE width=(\d+) height=(\d+) frame=(\d+) path=(\w+) measurement=(\w+)$') {
                    throw "Missing or invalid capture metadata: $prefix.log"
                }
                $captureWidth = [int]$Matches[1]
                $captureHeight = [int]$Matches[2]
                $captureFrame = [int]$Matches[3]
                if ($captureWidth -ne $Width -or $captureHeight -ne $Height -or $Matches[4] -ne $path -or $Matches[5] -ne $measurement.RunId) {
                    throw "Actual capture configuration differs from requested measurement: $prefix.log"
                }
                $captureBytes = (Get-Item -LiteralPath "$prefix.rgba").Length
                if ($captureBytes -ne ([long]$captureWidth * $captureHeight * 4)) {
                    throw "RGBA byte count does not match actual dimensions: $prefix.rgba"
                }
                $images[$run] = (Get-FileHash -LiteralPath "$prefix.rgba").Hash
                $measurement.Runs += [ordered]@{
                    Scene = $scene; SceneSha256 = $before; RenderPath = $path; Run = $run
                    Width = $captureWidth; Height = $captureHeight; Frame = $captureFrame
                    RgbaBytes = $captureBytes; RgbaSha256 = $images[$run]
                    LogSha256 = (Get-FileHash -LiteralPath "$prefix.log").Hash
                    ArgsSha256 = (Get-FileHash -LiteralPath "$prefix.args").Hash
                }
                Save-Measurement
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
    foreach ($variant in @('baseline', 'current')) {
        $sourceRoot = if ($variant -eq 'baseline') { $baseline } else { $repo }
        if ((Get-SourceFingerprint $sourceRoot).Sha256 -ne $measurement.Sources[$variant]) {
            throw "Source files changed during measurement: $variant"
        }
    }
    if ((Get-FileHash -LiteralPath 'tools/rgi/RgiSceneBenchmark.java').Hash -ne $measurement.HarnessSha256) {
        throw 'Benchmark harness changed during measurement'
    }
    $measurement.Status = 'Completed'
    $measurement.CompletedUtc = [DateTime]::UtcNow.ToString('o')
    Save-Measurement
} catch {
    if ($null -ne $measurement) {
        $measurement.Status = 'Failed'
        $measurement.Failure = $_.Exception.Message
        Save-Measurement
    }
    throw
} finally {
    Pop-Location
}
