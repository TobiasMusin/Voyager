package spike;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import org.eclipse.osgi.launch.EquinoxFactory;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;

/**
 * Starts Equinox programmatically, installs the wrapped LWJGL bundles (and, in run A,
 * their natives fragments) plus the probe bundle, then starts the probe. The probe
 * prints the report and exits the JVM, so this class never returns normally.
 *
 * Usage: spike.OsgiNativeSpike <jarDir> <extractDir> [nofragments]
 */
public final class OsgiNativeSpike {

    public static void main(String[] args) throws Exception {
        Path jarDir = Path.of(args[0]);
        Path extractDir = Path.of(args[1]);
        boolean withFragments = args.length < 3 || !"nofragments".equals(args[2]);

        System.setProperty("spike.extract", extractDir.toString());
        System.setProperty("spike.report", jarDir.resolve("report-" + extractDir.getFileName() + ".txt").toString());

        Map<String, String> config = new HashMap<>();
        config.put("org.osgi.framework.storage", jarDir.resolve("equinox-storage").toString());
        config.put("org.osgi.framework.storage.clean", "onFirstInit");

        org.osgi.framework.launch.Framework framework = new EquinoxFactory().newFramework(config);
        framework.init();
        BundleContext context = framework.getBundleContext();
        framework.start();
        System.out.println("framework: " + context.getBundle().getSymbolicName()
                + " " + context.getBundle().getVersion());

        File[] jars = jarDir.toFile().listFiles((d, n) -> n.endsWith(".jar"));
        if (jars == null) {
            throw new IllegalStateException("no jars in " + jarDir);
        }
        for (File jar : jars) {
            String host = fragmentHostOf(jar);
            if (!withFragments && host != null) {
                System.out.println("skip (control): " + jar.getName());
                continue;
            }
            Bundle b = context.installBundle(jar.toURI().toString());
            System.out.printf("install %-40s state=%d %s%n", jar.getName(), b.getState(),
                    host == null ? "" : "fragment-of " + host);
        }

        for (Bundle b : context.getBundles()) {
            if (b.getState() == Bundle.UNINSTALLED || b.getHeaders().get("Fragment-Host") != null) {
                continue;
            }
            b.start();
            System.out.printf("start   %-40s state=%d%n", b.getSymbolicName(), b.getState());
        }

        // The probe calls System.exit. Reaching here means it never ran.
        System.out.println("probe did not exit the JVM; probe state="
                + (context.getBundle("spike.probe") == null ? "missing"
                        : context.getBundle("spike.probe").getState()));
        System.exit(2);
    }

    private static String fragmentHostOf(File jar) throws Exception {
        try (JarFile jf = new JarFile(jar)) {
            Manifest mf = jf.getManifest();
            if (mf == null) {
                return null;
            }
            Attributes attrs = mf.getMainAttributes();
            return attrs.getValue("Fragment-Host");
        }
    }
}
