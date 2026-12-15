# Spike: LWJGL inside an OSGi framework, with its natives

Throwaway. It answers the second question the embedded renderer depends on: an RCP host
resolves everything through bundles, and the LWJGL jars on Maven Central are **not** bundles.
Can they be wrapped so that LWJGL still finds and loads its own .dll from inside the framework?

## What it does

`run.ps1` uses BND 7.0.0 to wrap four Maven Central jars:

| jar | becomes |
| --- | --- |
| `lwjgl-3.4.3.jar` | bundle `org.lwjgl` |
| `lwjgl-opengl-3.4.3.jar` | bundle `org.lwjgl.opengl` |
| `lwjgl-3.4.3-natives-windows.jar` | fragment of `org.lwjgl` |
| `lwjgl-opengl-3.4.3-natives-windows.jar` | fragment of `org.lwjgl.opengl` |

`OsgiNativeSpike` then starts Equinox programmatically (`EquinoxFactory`), installs every jar in
`target\` and starts the bundles. `LwjglProbe` is a `BundleActivator`, so everything it does runs
on an `EquinoxClassLoader` - the same situation Voyager's wrapped LWJGL would be in. It reports the
classloader that owns `Library`/`WGL`, whether the DLL is visible as a classloader resource, where
LWJGL's loader extracted it, and calls a real native (`WGL.wglGetCurrentContext`).

LWJGL caches extracted natives in `%TEMP%\lwjgl_<user>\<version>\x64`, and ordinary viewer runs
already fill that directory. Every run deletes it first and points
`Configuration.SHARED_LIBRARY_EXTRACT_PATH` at a fresh directory, so a hit can only come from the
bundle itself.

## Run

    .\run.ps1              # wrap, build, run all three cases
    .\run.ps1 -SkipWrap    # reuse the bundles already in target\

Needs `bnd-7.0.0.jar` in `..\..\..\spike-libs` and `org.eclipse.osgi` in the local Maven repository
(`mvn -q dependency:get -Dartifact=org.eclipse.platform:org.eclipse.osgi:3.19.0`). Nothing here is a
Maven module on purpose - the spike must not touch the build.

## Result

**Yes.** Run on Windows 11 x64 (10.0.26100), GraalVM JDK 25, Equinox `org.eclipse.osgi`
3.19.0.v20240213-1246, LWJGL 3.4.3 with `-Dorg.lwjgl.system.memoryBackend=ffm`.

**A - fragments attached (plain `Fragment-Host`), exit 0:**

    Library loaded by: org.eclipse.osgi.internal.loader.EquinoxClassLoader@...[org.lwjgl:3.4.3(id=4)]
    WGL     loaded by: org.eclipse.osgi.internal.loader.EquinoxClassLoader@...[org.lwjgl.opengl:3.4.3(id=3)]
    resource lwjgl        -> bundleresource://4.fwk...:1/windows/x64/org/lwjgl/lwjgl.dll
    resource lwjgl_opengl -> bundleresource://3.fwk...:1/windows/x64/org/lwjgl/opengl/lwjgl_opengl.dll
    default temp cache before load: false
    org.lwjgl.librarypath before load: null
    core native   = ...\target\extract-a\lwjgl.dll
    org.lwjgl.librarypath after load: ...\target\extract-a
    WGL.wglGetCurrentContext(null) = 0
    Version.getVersion() = 3.4.3+4

Both DLLs were extracted into the spike's own directory and the default temp cache was *not*
recreated, so the fragment resources were the only possible source.

**B - control, fragments not installed, exit 1:**

    resource lwjgl        -> null
    resource lwjgl_opengl -> null
    FAILED: java.lang.UnsatisfiedLinkError: Failed to locate library: lwjgl.dll

So A's success really is the fragment, not a leftover cache or the system path.

**C - fragments with `Eclipse-RegisterBuddy: org.eclipse.osgi`, exit 0:** identical to A. The buddy
policy is **not** needed; a plain `Fragment-Host` already makes the fragment's resources visible
through the host bundle's classloader, which is what `Library.getResource` uses.

What this proves for the embedded renderer:

- SWT itself needs no wrapping. Maven Central's `org.eclipse.swt` is already a proper bundle
  (`Bundle-SymbolicName: org.eclipse.swt; singleton:=true`, 3.125.0.v20240227-1638) and the win32
  fragment already declares `Fragment-Host: org.eclipse.swt`.
- LWJGL core and `lwjgl-opengl` do need wrapping, and their `-natives-windows` jars work as fragments
  attached to those wrapped hosts. BND keeps the raw `windows/x64/org/lwjgl/...` entries, which is
  the path LWJGL looks up.
- The DLL path differs per bundle: core is `windows/x64/org/lwjgl/lwjgl.dll`, opengl is
  `windows/x64/org/lwjgl/opengl/lwjgl_opengl.dll` (not `lwjgl_opengl/`).
- The wrapped bundles import everything with `resolution:=optional` and require
  `osgi.ee; singleversion="JavaSE 1.8"`, which resolves fine on Equinox 3.19 with JDK 25 - no
  `org.osgi.framework.system.capabilities.extra` hack was required.
- `Configuration.SHARED_LIBRARY_EXTRACT_PATH` is reachable from a bundle, so a host that wants a
  fixed writable extract directory can set it. `SharedLibraryLoader` is package-private, so
  pre-extracting by hand is only possible through `org.lwjgl.librarypath`.

## What this does not prove

- That Tycho resolves the wrapped jars from a target definition (`type="Maven"` locations) - the
  wrapping here is a BND CLI step, not a build integration.
- That the natives fragment works on a non-win32 platform; only `windows/x64` was wrapped.
- That the whole Voyager draw loop runs on such a context - `spike/swt-gl-context` covers the
  context, this one covers the classloading.
- Anything about two OSGi frameworks in one JVM, or about performance.

## Landmines found

- Equinox keeps the JVM alive with a non-daemon `Active Thread: Equinox Container`. Stopping the
  framework is not enough; the probe calls `System.exit`.
- `java -jar org.eclipse.osgi-3.19.0.jar -help` hangs. Use the `EquinoxFactory` API.
- A fragment reports state `INSTALLED` (2) right after install and only becomes `RESOLVED` once its
  host resolves - treating that as an error is a false alarm.
- The FFM backend warns about restricted methods called from an unnamed module inside the framework
  storage; `--enable-native-access=ALL-UNNAMED` silences it.
- BND's wrap turns the DLL directory into `Private-Package: windows.x64.org.lwjgl`, which is
  harmless, but the fragment must not be expected to export anything.
