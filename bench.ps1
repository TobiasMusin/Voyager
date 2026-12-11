# Samples the child process' working set until it exits and reports the peak next to
# the wall time. Kept next to bench.cmd so the pair can be run from any working directory.
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$File,
    [string]$Mode = 'parse',
    [int]$Runs = 1,
    [string]$Xmx = '512m'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

switch ($Mode) {
    'parse'        { $cli = @('--parse') }
    'export-glb'   { $cli = @('--export', '--format', 'glb') }
    'export-gltf'  { $cli = @('--export', '--format', 'gltf') }
    'import'       { $cli = @('--import') }
    default { Write-Error "Unknown mode '$Mode' (use parse, export-glb, export-gltf or import)"; exit 2 }
}

# Runtime jars, resolved offline and cached; the packaged module jars are left out so the
# freshly compiled target/classes directories always win.
$cpCache = Join-Path $env:TEMP 'voyager-bench-classpath.txt'
if (-not (Test-Path $cpCache)) {
    $mvn = (Get-Command mvn.cmd, mvn -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    if (-not $mvn) { Write-Error 'Maven is not on PATH; cannot resolve the runtime classpath.'; exit 1 }
    & $env:ComSpec /c "cd /d ""$root"" && ""$mvn"" -o -B -q -pl cli dependency:build-classpath -Dmdep.outputFile=""$cpCache"" 1>nul 2>&1"
    if (-not (Test-Path $cpCache)) { Write-Error 'Could not resolve the runtime classpath. Run mvn compile first.'; exit 1 }
}
$jars = (Get-Content $cpCache -Raw).Trim().Split(';') | Where-Object { $_ -notmatch 'voyager-(core|viewer)-0\.0\.1\.jar' }
$cp = (@("$root\cli\target\classes", "$root\core\target\classes", "$root\viewer\target\classes") + $jars) -join ';'

foreach ($run in 1..$Runs) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'java'
    $psi.Arguments = '-Xmx{0} -cp "{1}" io.github.tomusin.voyager.cli.Main {2} "{3}"' -f $Xmx, $cp, ($cli -join ' '), $File
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
    $process = [System.Diagnostics.Process]::Start($psi)
    # Drain both pipes concurrently: the CLI's log output is far larger than the 4 KB
    # pipe buffer, and a full pipe deadlocks the child before it can exit.
    $outTask = $process.StandardOutput.ReadToEndAsync()
    $errTask = $process.StandardError.ReadToEndAsync()
    $peak = 0L
    while (-not $process.HasExited) {
        $process.Refresh()
        if ($process.WorkingSet64 -gt $peak) { $peak = $process.WorkingSet64 }
        Start-Sleep -Milliseconds 20
    }
    $stopwatch.Stop()
    $null = $outTask.Wait(10000)
    $null = $errTask.Wait(10000)
    $process.WaitForExit()

    Write-Output ('BENCH mode={0} run={1} peakMB={2} wallS={3} exit={4}' -f `
        $Mode, $run, [math]::Round($peak / 1MB, 0).ToString('0', [Globalization.CultureInfo]::InvariantCulture), `
        $stopwatch.Elapsed.TotalSeconds.ToString('0.00', [Globalization.CultureInfo]::InvariantCulture), $process.ExitCode)
}
