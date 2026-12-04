param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$LibraryDirectory = "$PSScriptRoot/../../jmesdk/build/cluster/libs",
    [string]$NativeDirectory = "$PSScriptRoot/../../jmesdk/build/cluster/native-libs/windows/x86_64"
)
$ErrorActionPreference = 'Stop'
$engineRoot = Split-Path $PSScriptRoot -Parent
$outputDirectory = Join-Path $engineRoot 'build/foliage-verification'
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
if (!$JdkHome) {
    throw 'Set JAVA_HOME or pass -JdkHome (JDK 21 or later).'
}
$java = Join-Path $JdkHome 'bin/java.exe'
$javac = Join-Path $JdkHome 'bin/javac.exe'
$nativePath = (Resolve-Path -LiteralPath $NativeDirectory).Path
$classpathParts = @()
foreach ($module in @('jme3-core', 'jme3-effects', 'jme3-terrain', 'jme3-foliage-materials', 'jme3-examples')) {
    $classes = Join-Path $engineRoot "$module/build/classes/java/main"
    if (!(Test-Path -LiteralPath $classes)) {
        throw "Missing $classes. Compile the engine modules first; this script does not build the SDK."
    }
    $classpathParts += $classes
    $resources = Join-Path $engineRoot "$module/src/main/resources"
    if (Test-Path -LiteralPath $resources) {
        $classpathParts += $resources
    }
}
$classpathParts += @(Get-ChildItem -LiteralPath $LibraryDirectory -Filter '*.jar' | ForEach-Object FullName)
$classpath = (@($outputDirectory) + $classpathParts) -join ';'
function Quote-JavaArgument([string]$value) {
    return '"' + $value.Replace('\', '/') + '"'
}
$compileArguments = @('-encoding', 'UTF-8', '-proc:none', '-cp', (Quote-JavaArgument $classpath),
    '-d', (Quote-JavaArgument $outputDirectory))
foreach ($source in @('FoliageNativeAcceptance.java', 'FoliageMotionAcceptance.java', 'FoliageCoverageAcceptance.java')) {
    $compileArguments += Quote-JavaArgument (Join-Path $PSScriptRoot "foliage/$source")
}
$compileArguments += Quote-JavaArgument (Join-Path $engineRoot 'jme3-examples/src/main/java/jme3test/light/TestFoliageMaterials.java')
$compileFile = Join-Path $outputDirectory 'compile.args'
[IO.File]::WriteAllLines($compileFile, $compileArguments)
& $javac "@$compileFile"
if ($LASTEXITCODE -ne 0) {
    throw 'Foliage diagnostics compilation failed.'
}
$cases = @(
    @{Name='techniques'; Main='jme3test.light.TestFoliageMaterials'; Options=@(); Arguments=@('--verify')},
    @{Name='lighting'; Main='com.jme3.environment.gi.FoliageNativeAcceptance'; Options=@(); Arguments=@()},
    @{Name='coverage'; Main='com.jme3.foliage.FoliageCoverageAcceptance'; Options=@(); Arguments=@()},
    @{Name='motion-cpu'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@(); Arguments=@()},
    @{Name='motion-gpu'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@('-Dfoliage.motion.gpu=true'); Arguments=@()},
    @{Name='motion-legacy'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@('-Dfoliage.motion.legacy=true'); Arguments=@()},
    @{Name='motion-small-y'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@('-Dfoliage.motion.small=true'); Arguments=@()},
    @{Name='motion-small-z'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@('-Dfoliage.motion.small=true', '-Dfoliage.motion.zUp=true'); Arguments=@()},
    @{Name='motion-small-mirror'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@('-Dfoliage.motion.small=true', '-Dfoliage.motion.zUp=true', '-Dfoliage.motion.mirror=true'); Arguments=@()},
    @{Name='motion-small-gpu'; Main='com.jme3.foliage.FoliageMotionAcceptance'; Options=@('-Dfoliage.motion.small=true', '-Dfoliage.motion.zUp=true', '-Dfoliage.motion.gpu=true'); Arguments=@()},
    @{Name='coverage-small'; Main='com.jme3.foliage.FoliageCoverageAcceptance'; Options=@('-Dfoliage.coverage.small=true'); Arguments=@()}
)
foreach ($case in $cases) {
    $arguments = @('--enable-native-access=ALL-UNNAMED', '-Dcom.jme3.ExtractNativeLibraries=false',
        (Quote-JavaArgument "-Dcom.jme3.NativeLibraryExtractionFolder=$nativePath"))
    $arguments += $case.Options
    $arguments += @('-cp', (Quote-JavaArgument $classpath), $case.Main)
    $arguments += $case.Arguments
    $argumentFile = Join-Path $outputDirectory ($case.Name + '.args')
    [IO.File]::WriteAllLines($argumentFile, $arguments)
    & $java "@$argumentFile" *> (Join-Path $outputDirectory ($case.Name + '.log'))
    if ($LASTEXITCODE -ne 0) {
        throw "Failed: $($case.Name). See $outputDirectory."
    }
    Write-Output "FOLIAGE_CHECK_PASS $($case.Name)"
}
