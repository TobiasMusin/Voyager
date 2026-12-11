@echo off
rem Wall time and peak working set for one Voyager run. The file to measure is an
rem argument; nothing here names any particular data set.
rem
rem   bench.cmd <file> [--parse | --export-glb | --export-gltf | --import] [--runs N] [--xmx 512m]
rem
rem Classes come from */target/classes plus the runtime jars Maven resolves, so run
rem "mvn -DskipTests compile" first.
setlocal
set MODE=parse
set RUNS=1
set XMX=512m
set TARGET=

:args
if "%~1"=="" goto run
if /i "%~1"=="--parse"       (set MODE=parse & shift & goto args)
if /i "%~1"=="--export-glb"  (set MODE=export-glb & shift & goto args)
if /i "%~1"=="--export-gltf" (set MODE=export-gltf & shift & goto args)
if /i "%~1"=="--import"      (set MODE=import & shift & goto args)
if /i "%~1"=="--runs"        (set RUNS=%~2& shift & shift & goto args)
if /i "%~1"=="--xmx"         (set XMX=%~2& shift & shift & goto args)
if defined TARGET (
  echo Only one file can be measured at a time.
  exit /b 2
)
set TARGET=%~1
shift
goto args

:run
if not defined TARGET (
  echo Usage: bench.cmd ^<file^> [--parse ^|--export-glb ^|--export-gltf ^|--import] [--runs N] [--xmx 512m]
  exit /b 2
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0bench.ps1" -File "%TARGET%" -Mode %MODE% -Runs %RUNS% -Xmx %XMX%
endlocal