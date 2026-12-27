package cn.ksmcbrigade.mr.bootstrap;

import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.forgespi.language.ILifecycleEvent;
import net.minecraftforge.forgespi.language.IModLanguageProvider;
import net.minecraftforge.forgespi.language.ModFileScanData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Forge discovers this library before building the GAME layer and selecting mixins. */
public final class MixinRuntimeBootstrap implements IModLanguageProvider {
    private static final Logger LOG = LogManager.getLogger("MixinRuntime/Bootstrap");
    private static final String AGENT = "MixinRuntimeAgent.jar";
    private static final String MODE = "mixinruntime.agent.mode";
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    public MixinRuntimeBootstrap() {
        // Forge can instantiate a service more than once while enumerating providers.
        if (!STARTED.compareAndSet(false, true)) return;
        if (System.getProperty(MODE) != null) {
            LOG.info("Using existing MixinRuntime agent ({})", System.getProperty(MODE));
            return;
        }
        try {
            Path agent = extract(FMLPaths.GAMEDIR.get().toAbsolutePath());
            if (!"false".equalsIgnoreCase(System.getProperty("mixinruntime.attach"))
                    && ModuleLayer.boot().findModule("jdk.attach").isPresent() && attach(agent)) {
                LOG.info("MixinRuntime agent attached before game class loading");
                return;
            }
            LOG.warn("Runtime mixins unavailable. To enable them, launch with -javaagent:\"{}\"", agent);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            LOG.warn("Agent startup interrupted", interrupted);
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Unable to start MixinRuntime agent, continuing without runtime mixins", failure);
        }
    }

    private static Path extract(Path directory) throws IOException {
        Path target = directory.resolve(AGENT);
        byte[] bytes;
        try (InputStream input = MixinRuntimeBootstrap.class.getResourceAsStream("/META-INF/mixinruntime/" + AGENT)) {
            bytes = Objects.requireNonNull(input, "Missing embedded agent").readAllBytes();
        }
        if (Files.isRegularFile(target) && Files.size(target) == bytes.length
                && Arrays.equals(Files.readAllBytes(target), bytes)) return target;

        Path temp = Files.createTempFile(directory, "mixinruntime-", ".tmp");
        try {
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static boolean attach(Path agent) throws IOException, InterruptedException {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = bin.resolve(Files.isRegularFile(bin.resolve("java.exe")) ? "java.exe" : "java");
        Process helper = new ProcessBuilder(java.toString(), "-jar", agent.toString(),
                Long.toString(ProcessHandle.current().pid())).inheritIO().start();
        try {
            if (!helper.waitFor(30, TimeUnit.SECONDS)) {
                LOG.warn("Agent helper timed out after 30 seconds");
                return false;
            }
            return helper.exitValue() == 0 && System.getProperty(MODE) != null;
        } finally {
            if (helper.isAlive()) helper.destroyForcibly();
        }
    }

    @Override public String name() { return "mixinruntime_bootstrap"; }
    @Override public Consumer<ModFileScanData> getFileVisitor() { return data -> {}; }
    @Override public <R extends ILifecycleEvent<R>> void consumeLifecycleEvent(Supplier<R> event) {}
}
