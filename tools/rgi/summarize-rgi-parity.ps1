<#
.SYNOPSIS
Checks completed ABBA runs for pixel equality and an absolute FPS tolerance.
.DESCRIPTION
Reads existing verify-rgi-parity.ps1 logs and raw RGBA captures. It does not compile,
launch a renderer or modify scene assets. Every requested scene/path must contain
baseline-a1, current-b1, current-b2 and baseline-a2. Timing CSVs preserve the CPU
callback, GPU and platform-gap measurements separately; platform gap is not an
isolated presentation measurement. Paired FPS is the reciprocal of the mean of
the two per-run frame medians, matching the migration report's calculation.
AllowFpsIncrease accepts performance gains of any size while retaining the
configured maximum FPS regression and the exact pixel equality requirement.
New measurements require a completed manifest and unchanged run files. Each
variant's two-run FPS spread is reported; a spread above MaximumFpsDifference
marks the measurement unstable independently of the old/new regression test.
Older logs remain available for an audit, without a verified PASS. GPU sample
coverage and P99 are reported separately from the wall-frame FPS acceptance.
.EXAMPLE
./tools/rgi/summarize-rgi-parity.ps1 -ResultsPath build/rgi-main-fullscreen `
    -Scenes TestScene6,TestScene8 -MaximumFpsDifference 10
#>
param(
    [Parameter(Mandatory = $true)][string]$ResultsPath,
    [Parameter(Mandatory = $true)][string[]]$Scenes,
    [ValidateSet('Forward', 'Deferred', 'TiledDeferredCPU', 'TiledDeferredGPU')]
    [string[]]$Paths = @('Forward', 'Deferred', 'TiledDeferredCPU', 'TiledDeferredGPU'),
    [ValidateRange(0, 1000)][double]$MaximumFpsDifference = 10,
    [switch]$AllowFpsIncrease,
    [string]$OutputPath
)

$ErrorActionPreference = 'Stop'
$culture = [Globalization.CultureInfo]::InvariantCulture
$resultsDirectory = (Resolve-Path -LiteralPath $ResultsPath).Path
$manifestPath = Join-Path $resultsDirectory 'measurement.json'
$manifest = $null
if (Test-Path -LiteralPath $manifestPath) {
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    if ($manifest.SchemaVersion -ne 1 -or $manifest.Status -ne 'Completed' -or !$manifest.RunId) {
        throw 'Measurement manifest is incomplete or unsupported; inspect its failure/status before summarizing'
    }
    foreach ($variant in @('baseline', 'current')) {
        $sourceRecord = Join-Path $resultsDirectory "$variant-source-hashes.json"
        if (!(Test-Path -LiteralPath $sourceRecord)) {
            throw "Missing source fingerprint for $variant"
        }
        $fingerprint = Get-Content -LiteralPath $sourceRecord -Raw | ConvertFrom-Json
        if (!$fingerprint.Sha256 -or $fingerprint.Sha256 -ne $manifest.Sources.$variant) {
            throw "Source fingerprint does not match measurement manifest: $variant"
        }
    }
} else {
    Write-Warning 'Legacy results have no measurement manifest. Output is an audit only, with unverified provenance/settings.'
}
if (!$OutputPath) {
    $OutputPath = Join-Path $resultsDirectory 'checked-summary'
}
New-Item -ItemType Directory -Force -Path $OutputPath | Out-Null

$runOrder = @('baseline-a1', 'current-b1', 'current-b2', 'baseline-a2')
$metricNames = @('frame', 'cpu_submit', 'platform_gap', 'gpu_render')
$failures = [Collections.Generic.List[string]]::new()
$perRun = [Collections.Generic.List[object]]::new()
$paired = [Collections.Generic.List[object]]::new()
$coverageWarnings = [Collections.Generic.List[string]]::new()
$resultPattern = '^RESULT (?<metric>\w+) count=(?<count>\d+) median_ms=(?<median>[0-9.]+) p95_ms=(?<p95>[0-9.]+)(?: p99_ms=(?<p99>[0-9.]+))? fps=\S+$'

foreach ($scene in $Scenes) {
    $sceneTag = [IO.Path]::GetFileNameWithoutExtension($scene)
    foreach ($path in $Paths) {
        $caseName = "$sceneTag/$path"
        $runs = @{}
        $caseFailureCount = $failures.Count
        foreach ($run in $runOrder) {
            $prefix = Join-Path $resultsDirectory "$sceneTag-$path-$run"
            if (!(Test-Path -LiteralPath "$prefix.log") -or !(Test-Path -LiteralPath "$prefix.rgba")) {
                $failures.Add("${caseName}: missing log or RGBA capture for $run")
                continue
            }
            $metrics = @{}
            $geometry = 'not reported'
            $captureMetadata = @()
            foreach ($line in Get-Content -LiteralPath "$prefix.log") {
                if ($line -match $resultPattern) {
                    $metric = $Matches.metric
                    if ($metrics.ContainsKey($metric)) {
                        $failures.Add("${caseName}: duplicate $metric result in $run")
                    }
                    $metrics[$metric] = [pscustomobject]@{
                        Count = [int]$Matches.count
                        Median = [double]::Parse($Matches.median, $culture)
                        P95 = [double]::Parse($Matches.p95, $culture)
                        P99 = if ($Matches.p99) { [double]::Parse($Matches.p99, $culture) } else { $null }
                    }
                } elseif ($line -match '^STATS (?<deferred>\d+) deferred, (?<forward>\d+) forward$') {
                    $geometry = "$($Matches.deferred)/$($Matches.forward)"
                } elseif ($line -match '^CAPTURE width=(?<width>\d+) height=(?<height>\d+) frame=(?<frame>\d+) path=(?<path>\w+) measurement=(?<id>\w+)$') {
                    $captureMetadata += [pscustomobject]@{
                        Width = [int]$Matches.width; Height = [int]$Matches.height
                        Frame = [int]$Matches.frame; RenderPath = $Matches.path; RunId = $Matches.id
                    }
                }
            }
            $valid = $true
            foreach ($metric in $metricNames) {
                if (!$metrics.ContainsKey($metric) -or $metrics[$metric].Count -le 0) {
                    $failures.Add("${caseName}: missing or empty $metric result in $run")
                    $valid = $false
                }
            }
            if (!$valid) {
                continue
            }
            if ($metrics.frame.Median -le 0) {
                $failures.Add("${caseName}: invalid frame median in $run")
                continue
            }
            if ($metrics.gpu_render.Count -gt $metrics.frame.Count) {
                $failures.Add("${caseName}: GPU sample count exceeds measured frames in $run")
                continue
            }
            $gpuCoverage = 100.0 * $metrics.gpu_render.Count / $metrics.frame.Count
            if ($metrics.gpu_render.Count -lt $metrics.frame.Count) {
                $coverageWarnings.Add("${caseName}/${run}: GPU samples $($metrics.gpu_render.Count)/$($metrics.frame.Count), coverage=$gpuCoverage percent; GPU timing is a subsample")
            }
            $capture = Get-Item -LiteralPath "$prefix.rgba"
            if ($capture.Length -eq 0 -or $capture.Length % 4 -ne 0) {
                $failures.Add("${caseName}: invalid RGBA capture length in $run")
                continue
            }
            $rgbaHash = (Get-FileHash -LiteralPath $capture.FullName -Algorithm SHA256).Hash
            if ($null -ne $manifest) {
                $records = @($manifest.Runs | Where-Object {
                    [IO.Path]::GetFileNameWithoutExtension($_.Scene) -eq $sceneTag -and
                    $_.RenderPath -eq $path -and $_.Run -eq $run
                })
                if ($records.Count -ne 1 -or $captureMetadata.Count -ne 1) {
                    $failures.Add("${caseName}: missing or duplicate manifest/capture record for $run")
                    continue
                }
                $record = $records[0]
                $metadata = $captureMetadata[0]
                if ($metadata.RunId -ne $manifest.RunId -or $metadata.RenderPath -ne $path -or
                    $metadata.Width -ne $manifest.Settings.Width -or $metadata.Height -ne $manifest.Settings.Height -or
                    $metadata.Frame -ne ($manifest.Settings.Warmup + $manifest.Settings.Samples + 33) -or
                    $record.Width -ne $metadata.Width -or $record.Height -ne $metadata.Height -or
                    $record.Frame -ne $metadata.Frame -or
                    $capture.Length -ne ([long]$metadata.Width * $metadata.Height * 4) -or
                    $record.RgbaBytes -ne $capture.Length -or $record.RgbaSha256 -ne $rgbaHash -or
                    $metrics.frame.Count -ne $manifest.Settings.Samples) {
                    $failures.Add("${caseName}: capture, configuration or run identity mismatch for $run")
                    continue
                }
                if (!(Test-Path -LiteralPath "$prefix.args") -or
                    (Get-FileHash -LiteralPath "$prefix.args").Hash -ne $record.ArgsSha256 -or
                    (Get-FileHash -LiteralPath "$prefix.log").Hash -ne $record.LogSha256) {
                    $failures.Add("${caseName}: log or argument file changed since measurement for $run")
                    continue
                }
                if ($null -eq $metrics.frame.P99) {
                    $failures.Add("${caseName}: new measurement lacks P99 for $run")
                    continue
                }
            }
            $row = [pscustomobject]@{
                Scene = $sceneTag
                RenderPath = $path
                Run = $run
                FrameMedianMs = $metrics.frame.Median
                FrameP95Ms = $metrics.frame.P95
                FrameP99Ms = $metrics.frame.P99
                FrameSamples = $metrics.frame.Count
                Fps = 1000 / $metrics.frame.Median
                CpuSubmitMedianMs = $metrics.cpu_submit.Median
                CpuSubmitP95Ms = $metrics.cpu_submit.P95
                CpuSubmitP99Ms = $metrics.cpu_submit.P99
                GpuRenderMedianMs = $metrics.gpu_render.Median
                GpuRenderP95Ms = $metrics.gpu_render.P95
                GpuRenderP99Ms = $metrics.gpu_render.P99
                GpuSamples = $metrics.gpu_render.Count
                GpuSampleCoveragePercent = $gpuCoverage
                PlatformGapMedianMs = $metrics.platform_gap.Median
                PlatformGapP95Ms = $metrics.platform_gap.P95
                PlatformGapP99Ms = $metrics.platform_gap.P99
                DeferredForwardGeometry = $geometry
                RgbaBytes = $capture.Length
                RgbaSha256 = $rgbaHash
            }
            $perRun.Add($row)
            $runs[$run] = $row
        }
        if ($runs.Count -ne $runOrder.Count) {
            continue
        }
        $pixelMatch = @($runs.Values.RgbaSha256 | Select-Object -Unique).Count -eq 1
        if (!$pixelMatch) {
            $failures.Add("${caseName}: RGBA captures differ across ABBA runs")
        }
        if (@($runs.Values.DeferredForwardGeometry | Select-Object -Unique).Count -gt 1) {
            $failures.Add("${caseName}: deferred/forward geometry counts differ across ABBA runs")
        }
        if (@($runs.Values.FrameSamples | Select-Object -Unique).Count -ne 1) {
            $failures.Add("${caseName}: frame sample counts differ across ABBA runs")
        }
        $baselineMs = ($runs['baseline-a1'].FrameMedianMs + $runs['baseline-a2'].FrameMedianMs) / 2
        $currentMs = ($runs['current-b1'].FrameMedianMs + $runs['current-b2'].FrameMedianMs) / 2
        $baselineFps = 1000 / $baselineMs
        $currentFps = 1000 / $currentMs
        $difference = $currentFps - $baselineFps
        $baselineSpread = [Math]::Abs($runs['baseline-a1'].Fps - $runs['baseline-a2'].Fps)
        $currentSpread = [Math]::Abs($runs['current-b1'].Fps - $runs['current-b2'].Fps)
        $stable = $baselineSpread -le $MaximumFpsDifference -and $currentSpread -le $MaximumFpsDifference
        if (!$stable -and $null -ne $manifest) {
            $failures.Add("${caseName}: UNSTABLE same-version FPS spread baseline=$baselineSpread current=$currentSpread exceeds $MaximumFpsDifference; repeat measurement")
        }
        $outsideTolerance = $difference -lt -$MaximumFpsDifference -or
            (!$AllowFpsIncrease -and $difference -gt $MaximumFpsDifference)
        if ($outsideTolerance) {
            $failures.Add("${caseName}: FPS difference $difference exceeds the configured tolerance (allow increase=$AllowFpsIncrease)")
        }
        $paired.Add([pscustomobject]@{
            Scene = $sceneTag
            RenderPath = $path
            BaselineFrameMedianMs = $baselineMs
            CurrentFrameMedianMs = $currentMs
            BaselineFps = $baselineFps
            CurrentFps = $currentFps
            FpsDifference = $difference
            BaselineFpsSpread = $baselineSpread
            CurrentFpsSpread = $currentSpread
            Stable = $stable
            ProvenanceVerified = $null -ne $manifest
            MaximumFpsDifference = $MaximumFpsDifference
            AllowFpsIncrease = $AllowFpsIncrease.IsPresent
            PixelMatch = $pixelMatch
            Pass = $null -ne $manifest -and $stable -and $failures.Count -eq $caseFailureCount
        })
    }
}

$perRun | Export-Csv -LiteralPath (Join-Path $OutputPath 'per-run-summary.csv') -NoTypeInformation
$paired | Export-Csv -LiteralPath (Join-Path $OutputPath 'paired-summary.csv') -NoTypeInformation
$paired | Format-Table Scene, RenderPath, BaselineFps, CurrentFps, FpsDifference, BaselineFpsSpread, CurrentFpsSpread, PixelMatch, Stable, Pass -AutoSize
if ($coverageWarnings.Count -gt 0) {
    $coverageWarnings | Set-Content -LiteralPath (Join-Path $OutputPath 'gpu-sample-coverage.txt')
    foreach ($warning in $coverageWarnings) {
        Write-Warning $warning
    }
}
if ($failures.Count -gt 0) {
    $failures | Set-Content -LiteralPath (Join-Path $OutputPath 'validation.txt')
    throw ($failures -join [Environment]::NewLine)
}
$summary = if ($null -ne $manifest) {
    "PASS: $($paired.Count) scene/path pairs, verified measurement=$($manifest.RunId), identical ABBA pixels, stable repeated measurements, FPS tolerance=$MaximumFpsDifference, allow increase=$AllowFpsIncrease."
} else {
    "AUDIT ONLY: $($paired.Count) legacy scene/path pairs, identical ABBA pixels and provisional FPS tolerance=$MaximumFpsDifference. Provenance/settings are unverified; inspect Stable and spread columns."
}
$summary | Set-Content -LiteralPath (Join-Path $OutputPath 'validation.txt')
Write-Output $summary
