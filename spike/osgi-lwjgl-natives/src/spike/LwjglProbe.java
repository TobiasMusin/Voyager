package spike;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import org.lwjgl.Version;
import org.lwjgl.opengl.WGL;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.Library;
import org.lwjgl.system.SharedLibrary;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

/**
 * The bundle under test. Everything here runs inside the OSGi framework, loaded by an
 * Equinox bundle classloader, which is exactly the situation Voyager's wrapped LWJGL
 * bundles will be in.
 *
 * It answers three questions:
 * 1. Can the host bundle see LWJGL's bundled .dll as a classloader resource?
 * 2. Does LWJGL's own loader find and load it with the shared temp cache removed?
 * 3. Does a native call through lwjgl_opengl.dll actually execute?
 *
 * The natives must be looked up through the LWJGL bundles' own classloaders - that is
 * what LWJGL does internally (it passes its own Class to Library.loadNative) and what
 * a fragment attached to the host bundle makes visible.
 */
public final class LwjglProbe implements BundleActivator {

    @Override
    public void start(BundleContext bc) {
        StringBuilder report = new StringBuilder();
        int exit = 0;
        try {
            ClassLoader coreLoader = Library.class.getClassLoader();
            ClassLoader glLoader = WGL.class.getClassLoader();
            report.append("Library loaded by: ").append(coreLoader).append('\n');
            report.append("WGL     loaded by: ").append(glLoader).append('\n');

            // 1. Is the DLL visible as a resource of the host bundle's classloader?
            report.append("resource lwjgl        -> ")
                  .append(coreLoader.getResource("windows/x64/org/lwjgl/lwjgl.dll")).append('\n');
            report.append("resource lwjgl_opengl -> ")
                  .append(glLoader.getResource("windows/x64/org/lwjgl/opengl/lwjgl_opengl.dll")).append('\n');

            // 2. Point the extract path at a directory we control, so a hit cannot come
            //    from the shared %TEMP% cache that ordinary viewer runs leave behind.
            String extractDir = System.getProperty("spike.extract");
            report.append("default temp cache before load: ")
                  .append(Files.exists(Path.of(System.getProperty("java.io.tmpdir"),
                          "lwjgl_" + System.getProperty("user.name")))).append('\n');
            report.append("SHARED_LIBRARY_EXTRACT_PATH property = ")
                  .append(Configuration.SHARED_LIBRARY_EXTRACT_PATH.getProperty()).append('\n');
            Configuration.SHARED_LIBRARY_EXTRACT_PATH.set(extractDir);
            report.append("SHARED_LIBRARY_EXTRACT_PATH effective = ")
                  .append(Configuration.SHARED_LIBRARY_EXTRACT_PATH.get()).append('\n');
            report.append("org.lwjgl.librarypath before load: ")
                  .append(System.getProperty("org.lwjgl.librarypath")).append('\n');

            SharedLibrary core = Library.loadNative(Library.class, "org.lwjgl", "lwjgl");
            report.append("core native   = ").append(core.getPath()).append('\n');
            report.append("org.lwjgl.librarypath after load: ")
                  .append(System.getProperty("org.lwjgl.librarypath")).append('\n');

            // 3. A real native call. WGL's static initializer loads lwjgl_opengl.dll
            //    through the org.lwjgl.opengl bundle's own classloader. With no GL
            //    context current it must return 0 and must not throw UnsatisfiedLinkError.
            report.append("WGL.wglGetCurrentContext(null) = ")
                  .append(WGL.wglGetCurrentContext(null)).append('\n');
            report.append("Version.getVersion() = ")
                  .append(Version.getVersion()).append('\n');
        } catch (Throwable t) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            report.append("FAILED: ").append(sw);
            exit = 1;
        }
        System.out.print(report);
        try {
            Files.writeString(Path.of(System.getProperty("spike.report")), report.toString());
        } catch (Exception ignored) {
            // the report is already on stdout
        }
        // Equinox keeps the JVM alive with its non-daemon container thread.
        System.exit(exit);
    }

    @Override
    public void stop(BundleContext bc) {
        // nothing to release
    }
}
