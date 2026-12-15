# Builds and runs the OSGi + LWJGL natives spike.
#
#   .\run.ps1              wrap, build, run
#   .\run.ps1 -SkipWrap    reuse the bundles already in target\
param(
    [switch]$SkipWrap
)

$ErrorActionPreference = 'Continue'
$spike = Split-Path -Parent $MyInvocation.MyCommand.Path
$target = Join-Path $spike 'target'
$libs = Join-Path (Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $spike))) 'spike-libs'
$m2 = Join-Path $env:USERPROFILE '.m2\repository\org\lwjgl'
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$javac = Join-Path $env:JAVA_HOME 'bin\javac.exe'
$jar = Join-Path $env:JAVA_HOME 'bin\jar.exe'
$bnd = Join-Path $libs 'bnd-7.0.0.jar'

function Step($m) { Write-Host "== $m" -ForegroundColor Cyan }

New-Item -ItemType Directory -Force -Path $target | Out-Null

$coreJar   = "$m2\lwjgl\3.4.3\lwjgl-3.4.3.jar"
$coreNativ = "$m2\lwjgl\3.4.3\lwjgl-3.4.3-natives-windows.jar"
$glJar     = "$m2\lwjgl-opengl\3.4.3\lwjgl-opengl-3.4.3.jar"
$glNativ   = "$m2\lwjgl-opengl\3.4.3\lwjgl-opengl-3.4.3-natives-windows.jar"

function Wrap-Fragments([string]$outDir, [string]$hostCore, [string]$hostGl, [bool]$buddy) {
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $buddyLine = if ($buddy) { "Eclipse-RegisterBuddy: org.eclipse.osgi`n" } else { '' }
    [System.IO.File]::WriteAllText("$outDir\core-frag.bnd", "Fragment-Host: org.lwjgl;bundle-version=`"3.4.3`"`n$buddyLine")
    [System.IO.File]::WriteAllText("$outDir\gl-frag.bnd",   "Fragment-Host: org.lwjgl.opengl;bundle-version=`"3.4.3`"`n$buddyLine")
    & $java -jar $bnd wrap -f -p "$outDir\core-frag.bnd" -o "$outDir\org.lwjgl.natives_3.4.3.jar"        -b org.lwjgl.natives        -v 3.4.3 -c $hostCore "$coreNativ"
    & $java -jar $bnd wrap -f -p "$outDir\gl-frag.bnd"   -o "$outDir\org.lwjgl.opengl.natives_3.4.3.jar" -b org.lwjgl.opengl.natives -v 3.4.3 -c $hostGl   "$glNativ"
}

if (-not $SkipWrap) {
    Step 'wrapping LWJGL jars into bundles'
    & $java -jar $bnd wrap -f -o "$target\org.lwjgl_3.4.3.jar"        -b org.lwjgl        -v 3.4.3 $coreJar
    & $java -jar $bnd wrap -f -o "$target\org.lwjgl.opengl_3.4.3.jar" -b org.lwjgl.opengl -v 3.4.3 $glJar
    # A plain Fragment-Host is enough; the buddy variant is wrapped into nb\ for run C.
    Wrap-Fragments $target "$target\org.lwjgl_3.4.3.jar" "$target\org.lwjgl.opengl_3.4.3.jar" $false
    Wrap-Fragments "$target\nb" "$target\org.lwjgl_3.4.3.jar" "$target\org.lwjgl.opengl_3.4.3.jar" $true
    Copy-Item "$target\org.lwjgl_3.4.3.jar", "$target\org.lwjgl.opengl_3.4.3.jar" "$target\nb\" -Force
}

$equinox = Get-ChildItem (Join-Path $env:USERPROFILE '.m2\repository\org\eclipse\platform\org.eclipse.osgi') -Recurse -Filter 'org.eclipse.osgi-*.jar' |
    Where-Object { $_.Name -notlike '*sources*' } | Sort-Object Name -Descending | Select-Object -First 1
if (-not $equinox) { throw 'org.eclipse.osgi not found in the local repository' }
Write-Host "   equinox: $($equinox.FullName)"

$lwjar = "$target\org.lwjgl_3.4.3.jar"
$gljar = "$target\org.lwjgl.opengl_3.4.3.jar"

Step 'compiling the probe (bundle code)'
$probeClasses = Join-Path $target 'probe-classes'
New-Item -ItemType Directory -Force -Path $probeClasses | Out-Null
& $javac -encoding UTF-8 -d $probeClasses -cp "$($equinox.FullName);$lwjar;$gljar" "$spike\src\spike\LwjglProbe.java"
if ($LASTEXITCODE) { throw 'probe compile failed' }
& $jar --create --file "$target\spike.probe_1.0.0.jar" --manifest "$spike\probe.mf" -C $probeClasses .
if ($LASTEXITCODE) { throw 'probe jar failed' }

Step 'compiling the harness (plain classpath code)'
$classes = Join-Path $target 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
& $javac -encoding UTF-8 -d $classes -cp "$($equinox.FullName)" "$spike\src\spike\OsgiNativeSpike.java"
if ($LASTEXITCODE) { throw 'harness compile failed' }

# LWJGL caches extracted natives in %TEMP%\lwjgl_<user>\<version>\x64. If that
# directory already exists the loader never has to look inside the bundle, so it
# must be removed before each run and the extract path pointed somewhere fresh.
$lwjglTemp = Join-Path $env:LOCALAPPDATA "Temp\lwjgl_$env:USERNAME"

function Run([string]$label, [string]$jarDir, [string]$extractDir, [string[]]$harnessArgs) {
    Step "run ${label}: $extractDir"
    Remove-Item $lwjglTemp -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item $extractDir -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path $extractDir | Out-Null
    & $java "-Dorg.lwjgl.system.memoryBackend=ffm" "--enable-native-access=ALL-UNNAMED" `
        -cp "$($equinox.FullName);$classes" spike.OsgiNativeSpike $jarDir $extractDir @harnessArgs
    Write-Host "   exit=$LASTEXITCODE"
    Write-Host '   extracted by the run:'
    Get-ChildItem $extractDir -Recurse -File -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "     $($_.FullName.Substring($extractDir.Length + 1))" }
    Write-Host "   default temp cache recreated: $(Test-Path $lwjglTemp)"
}

Run 'A, natives fragments with plain Fragment-Host' $target (Join-Path $target 'extract-a') @()
Run 'B, control without natives fragments' $target (Join-Path $target 'extract-b') @('nofragments')
Copy-Item "$target\spike.probe_1.0.0.jar" "$target\nb\" -Force
Run 'C, natives fragments with Eclipse-RegisterBuddy' "$target\nb" (Join-Path $target 'extract-c') @()
