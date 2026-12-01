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
.EXAMPLE
./tools/rgi/summarize-rgi-parity.ps1 -ResultsPath build/rgi-main-fullscreen `
    -Scenes TestScene2,TestScene8 -MaximumFpsDifference 5
#>
param(
    [Parameter(Mandatory = $true)][string]$ResultsPath,
    [Parameter(Mandatory = $true)][string[]]$Scenes,
    [ValidateSet('Forward', 'Deferred', 'TiledDeferredCPU', 'TiledDeferredGPU')]
    [string[]]$Paths = @('Forward', 'Deferred', 'TiledDeferredCPU', 'TiledDeferredGPU'),
    [ValidateRange(0, 1000)][double]$MaximumFpsDifference = 5,
    [string]$OutputPath
)

$ErrorActionPreference = 'Stop'
$culture = [Globalization.CultureInfo]::InvariantCulture
$resultsDirectory = (Resolve-Path -LiteralPath $ResultsPath).Path
if (!$OutputPath) {
    $OutputPath = Join-Path $resultsDirectory 'checked-summary'
}
New-Item -ItemType Directory -Force -Path $OutputPath | Out-Null

$runOrder = @('baseline-a1', 'current-b1', 'current-b2', 'baseline-a2')
$metricNames = @('frame', 'cpu_submit', 'platform_gap', 'gpu_render')
$failures = [Collections.Generic.List[string]]::new()
$perRun = [Collections.Generic.List[object]]::new()
$paired = [Collections.Generic.List[object]]::new()
$resultPattern = '^RESULT (?<metric>\w+) count=(?<count>\d+) median_ms=(?<median>[0-9.]+) p95_ms=(?<p95>[0-9.]+) fps=\S+$'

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
                    }
                } elseif ($line -match '^STATS (?<deferred>\d+) deferred, (?<forward>\d+) forward$') {
                    $geometry = "$($Matches.deferred)/$($Matches.forward)"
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
            $capture = Get-Item -LiteralPath "$prefix.rgba"
            if ($capture.Length -eq 0 -or $capture.Length % 4 -ne 0) {
                $failures.Add("${caseName}: invalid RGBA capture length in $run")
                continue
            }
            $row = [pscustomobject]@{
                Scene = $sceneTag
                RenderPath = $path
                Run = $run
                FrameMedianMs = $metrics.frame.Median
                FrameP95Ms = $metrics.frame.P95
                FrameSamples = $metrics.frame.Count
                Fps = 1000 / $metrics.frame.Median
                CpuSubmitMedianMs = $metrics.cpu_submit.Median
                CpuSubmitP95Ms = $metrics.cpu_submit.P95
                GpuRenderMedianMs = $metrics.gpu_render.Median
                GpuRenderP95Ms = $metrics.gpu_render.P95
                GpuSamples = $metrics.gpu_render.Count
                PlatformGapMedianMs = $metrics.platform_gap.Median
                PlatformGapP95Ms = $metrics.platform_gap.P95
                DeferredForwardGeometry = $geometry
                RgbaBytes = $capture.Length
                RgbaSha256 = (Get-FileHash -LiteralPath $capture.FullName -Algorithm SHA256).Hash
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
        if ([Math]::Abs($difference) -gt $MaximumFpsDifference) {
            $failures.Add("${caseName}: absolute FPS difference $difference exceeds $MaximumFpsDifference")
        }
        $paired.Add([pscustomobject]@{
            Scene = $sceneTag
            RenderPath = $path
            BaselineFrameMedianMs = $baselineMs
            CurrentFrameMedianMs = $currentMs
            BaselineFps = $baselineFps
            CurrentFps = $currentFps
            FpsDifference = $difference
            MaximumFpsDifference = $MaximumFpsDifference
            PixelMatch = $pixelMatch
            Pass = $failures.Count -eq $caseFailureCount
        })
    }
}

$perRun | Export-Csv -LiteralPath (Join-Path $OutputPath 'per-run-summary.csv') -NoTypeInformation
$paired | Export-Csv -LiteralPath (Join-Path $OutputPath 'paired-summary.csv') -NoTypeInformation
$paired | Format-Table Scene, RenderPath, BaselineFps, CurrentFps, FpsDifference, PixelMatch, Pass -AutoSize
if ($failures.Count -gt 0) {
    $failures | Set-Content -LiteralPath (Join-Path $OutputPath 'validation.txt')
    throw ($failures -join [Environment]::NewLine)
}
$summary = "PASS: $($paired.Count) scene/path pairs, identical ABBA pixels, absolute FPS difference <= $MaximumFpsDifference."
$summary | Set-Content -LiteralPath (Join-Path $OutputPath 'validation.txt')
Write-Output $summary
