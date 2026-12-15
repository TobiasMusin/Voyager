# Builds and runs the spike against the jars in ..\..\..\spike-libs and the local Maven repo.
param(
    [int]$Auto = 0,
    [switch]$Fbo
)

$ErrorActionPreference = 'Continue'
$jdk = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { throw 'JAVA_HOME must point at a JDK 25+' }
$m2 = "$env:USERPROFILE\.m2\repository"
$libs = Join-Path $PSScriptRoot '..\..\..\spike-libs'
$out = Join-Path $PSScriptRoot 'target'

$cp = @(
    (Join-Path $libs 'org.eclipse.swt-3.125.0.jar'),
    (Join-Path $libs 'org.eclipse.swt.win32.win32.x86_64-3.125.0.jar'),
    (Join-Path $m2 'org\lwjgl\lwjgl\3.4.3\lwjgl-3.4.3.jar'),
    (Join-Path $m2 'org\lwjgl\lwjgl-opengl\3.4.3\lwjgl-opengl-3.4.3.jar'),
    (Join-Path $m2 'org\lwjgl\lwjgl\3.4.3\lwjgl-3.4.3-natives-windows.jar'),
    (Join-Path $m2 'org\lwjgl\lwjgl-opengl\3.4.3\lwjgl-opengl-3.4.3-natives-windows.jar')
) -join ';'

New-Item -ItemType Directory -Force -Path $out | Out-Null
& "$jdk\javac.exe" -cp $cp -d $out (Join-Path $PSScriptRoot 'src\SwtGlSpike.java')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$javaArgs = @('-Dorg.lwjgl.system.memoryBackend=ffm', '-cp', "$out;$cp", 'SwtGlSpike')
if ($Auto -gt 0) { $javaArgs += @('--auto', "$Auto") }
if ($Fbo) { $javaArgs += '--fbo' }
& "$jdk\java.exe" @javaArgs
