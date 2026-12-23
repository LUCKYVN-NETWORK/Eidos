package me.stella.eidos.cook.nms.cli;

import me.stella.eidos.cook.nms.bundle.BundleJavaVersion;
import me.stella.eidos.cook.nms.bundle.BundleScanner;
import me.stella.eidos.cook.nms.bundle.PaperclipPatcher;
import me.stella.eidos.cook.nms.bundle.VersionListEntry;
import me.stella.eidos.cook.nms.libs.FileDigests;
import me.stella.eidos.cook.nms.libs.TestLibsAssembler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * CLI entrypoint extracting Mojang-mapped Paper/Leaper server JARs without booting Minecraft.
 */
public final class CookNmsMain {

    private CookNmsMain() {
    }

    public static void main(String[] args) throws Exception {
        if (args == null || args.length == 0) {
            System.err.println("usage: java -cp ... me.stella.eidos.cook.nms.cli.CookNmsMain <dir-or-jar>...");
            System.exit(2);
            return;
        }
        run(CookNmsOptions.fromArgs(args));
    }

    /**
     * Scans inputs and extracts any missing or outdated server binaries and optional test libraries.
     */
    public static int run(CookNmsOptions options) throws Exception {
        Objects.requireNonNull(options, "options cannot be null");
        Files.createDirectories(options.outDir());

        List<Path> bundles = BundleScanner.scan(options.inputs());
        int cooked = 0;
        for (Path jar : bundles) {
            VersionListEntry entry = VersionListEntry.readFrom(jar);
            if (entry == null) {
                System.out.println("[cook-nms] " + jar.getFileName() + ": already an NMS binary - nothing to cook");
                continue;
            }
            Path target = options.outDir().resolve(entry.fileName());
            Path instance = options.instancesDir().resolve(stripJar(jar.getFileName().toString()));
            Path testLibsDir = options.outDir().resolve("test-libs-" + entry.id());

            boolean jarUpToDate = !options.force()
                    && Files.isRegularFile(target)
                    && Files.getLastModifiedTime(target).compareTo(Files.getLastModifiedTime(jar)) >= 0
                    && entry.sha256().equalsIgnoreCase(FileDigests.sha256(target));
            boolean libsUpToDate = !options.testLibs()
                    || Files.isRegularFile(testLibsDir.resolve("_classpath.jar"));

            if (jarUpToDate && libsUpToDate) {
                System.out.println("[cook-nms] " + jar.getFileName() + ": up-to-date -> "
                        + options.cookDir().relativize(target));
                continue;
            }
            if (!jarUpToDate || !Files.isDirectory(instance.resolve("libraries"))) {
                int requiredJava = BundleJavaVersion.required(jar);
                if (requiredJava > options.javaVersion()) {
                    System.out.println("[cook-nms] " + jar.getFileName() + ": skipped, needs Java " + requiredJava
                            + " (running on " + options.javaVersion() + ")");
                    continue;
                }
                PaperclipPatcher.cook(options.javaExecutable(), jar, entry, instance, target);
                cooked++;
            }
            if (options.testLibs() && (!libsUpToDate || options.force())) {
                TestLibsAssembler.assemble(instance.resolve("libraries"), testLibsDir);
            }
        }
        System.out.println("[cook-nms] done (" + cooked + " cooked)");
        return cooked;
    }

    private static String stripJar(String name) {
        return name.endsWith(".jar") ? name.substring(0, name.length() - 4) : name;
    }
}
