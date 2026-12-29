import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * Game-free probe for the HotSwapAgent mechanism used by tools/hot-deploy:
 * a class is loaded from a child URLClassLoader (like Forge's LaunchClassLoader),
 * then only its .class file is replaced in the watched hot directory.
 */
public final class HotSwapProbe {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]).toAbsolutePath();
        Path hotDir = Path.of(args[1]).toAbsolutePath();
        Path v2Class = Path.of(args[2]).toAbsolutePath();

        try (URLClassLoader loader = new URLClassLoader(new URL[] { jar.toUri().toURL() },
                HotSwapProbe.class.getClassLoader())) {
            Class<?> c = Class.forName("com.rtsforeman.selftest.ModTarget", true, loader);
            Method version = c.getMethod("version");
            System.out.println("PROBE loader=" + loader.getClass().getName());
            System.out.println("PROBE initial=" + version.invoke(null));
            System.out.println("PROBE urls=" + Arrays.toString(loader.getURLs()));

            // Give HSA time to finish classloader init + watcher registration.
            Thread.sleep(3000L);

            Path target = hotDir.resolve("com/rtsforeman/selftest/ModTarget.class");
            Files.createDirectories(target.getParent());
            Files.copy(v2Class, target, StandardCopyOption.REPLACE_EXISTING);
            System.out.println("PROBE copied=" + target);

            String after = null;
            for (int i = 0; i < 20; i++) {
                Thread.sleep(500L);
                after = String.valueOf(version.invoke(null));
                if (after.startsWith("v2")) {
                    break;
                }
            }
            System.out.println("PROBE after=" + after);
            try {
                Method added = c.getMethod("added");
                System.out.println("PROBE added=" + added.invoke(null));
            } catch (Throwable t) {
                System.out.println("PROBE added=MISSING " + t);
            }
            boolean ok = "v2:42".equals(after);
            System.out.println(ok ? "PROBE RESULT=PASS" : "PROBE RESULT=FAIL");
            if (!ok) {
                System.exit(1);
            }
        }
    }
}
