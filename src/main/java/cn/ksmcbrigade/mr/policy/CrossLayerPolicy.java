package cn.ksmcbrigade.mr.policy;

import cn.ksmcbrigade.mr.Constants;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraftforge.fml.loading.FMLPaths;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Controls which Mixins may target classes owned by a parent {@code ModuleClassLoader}.
 *
 * <p>Precedence for startup discovery:
 * {@code deny > allow > @CrossLayer > default deny}.
 * Explicit runtime API calls ({@code MixinUtils.getMixins} / {@code reapply})
 * register their requested mixins via {@link #allowRuntime(Collection)} so they
 * pass without opening the target class to unrelated third-party mixins.
 */
public final class CrossLayerPolicy {
    public static final String CROSS_LAYER_DESC = "Lcn/ksmcbrigade/mr/api/CrossLayer;";
    public static final String FAST_EVENT_PREFIX = "zank.mods.fast_event.";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public enum Decision {
        RUNTIME_API,
        DENIED_BY_CONFIG,
        ALLOWED_BY_CONFIG,
        ALLOWED_BY_ANNOTATION,
        DENIED_BY_DEFAULT;

        public boolean isAllowed() {
            return this == RUNTIME_API || this == ALLOWED_BY_CONFIG || this == ALLOWED_BY_ANNOTATION;
        }
    }

    private record BlockedEntry(String mixinClass, String targetClass, Decision decision) {}

    private static final class ConfigData {
        List<String> allow = new ArrayList<>();
        List<String> deny = new ArrayList<>();
    }

    private final Path configPath;
    private final Set<String> allow;
    private final Set<String> deny;
    private final Set<String> runtimeAllowed = ConcurrentHashMap.newKeySet();
    private final Map<String, Boolean> annotationCache = new ConcurrentHashMap<>();
    private final Set<String> loggedBlocks = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<BlockedEntry> pendingBlocks = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean fastEventApproved = new AtomicBoolean();
    private final AtomicBoolean fastEventCallbackFired = new AtomicBoolean();
    private volatile Runnable onFastEventApproved;
    private volatile boolean loggingReady;

    private CrossLayerPolicy(Path configPath, Set<String> allow, Set<String> deny) {
        this.configPath = configPath;
        this.allow = Collections.unmodifiableSet(allow);
        this.deny = Collections.unmodifiableSet(deny);
        for (String entry : this.allow) {
            if (entry.startsWith(FAST_EVENT_PREFIX) && !this.deny.contains(entry)) {
                fastEventApproved.set(true);
                break;
            }
        }
    }

    public static Path defaultConfigPath() {
        Path configDir = null;
        try {
            configDir = FMLPaths.CONFIGDIR.get();
        } catch (Throwable ignored) {
            // Standalone tests run without FMLPaths initialized.
        }
        if (configDir == null) {
            configDir = Path.of("config");
        }
        return configDir.resolve("mixinruntime").resolve("whitelist.json");
    }

    public static CrossLayerPolicy loadDefault() {
        return load(defaultConfigPath());
    }

    public static CrossLayerPolicy load(Path path) {
        Set<String> allow = new LinkedHashSet<>();
        Set<String> deny = new LinkedHashSet<>();
        try {
            if (Files.notExists(path)) {
                Path parent = path.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(path, GSON.toJson(new ConfigData()) + System.lineSeparator(), StandardCharsets.UTF_8);
            } else {
                String json = Files.readString(path, StandardCharsets.UTF_8);
                ConfigData data = GSON.fromJson(json, ConfigData.class);
                if (data != null) {
                    addNormalized(allow, data.allow);
                    addNormalized(deny, data.deny);
                }
            }
        } catch (IOException | RuntimeException e) {
            Constants.LOGGER.error("Failed to load cross-layer whitelist from {}, defaulting to empty lists", path, e);
            allow.clear();
            deny.clear();
        }
        return new CrossLayerPolicy(path, allow, deny);
    }

    public static CrossLayerPolicy inMemory(Collection<String> allowEntries, Collection<String> denyEntries) {
        Set<String> allow = new LinkedHashSet<>();
        Set<String> deny = new LinkedHashSet<>();
        addNormalized(allow, allowEntries);
        addNormalized(deny, denyEntries);
        return new CrossLayerPolicy(Path.of("config", "mixinruntime", "whitelist.json"), allow, deny);
    }

    private static void addNormalized(Set<String> out, Collection<String> entries) {
        if (entries == null) return;
        for (String entry : entries) {
            if (entry == null) continue;
            String normalized = normalize(entry);
            if (!normalized.isEmpty()) {
                out.add(normalized);
            }
        }
    }

    private static String normalize(String className) {
        return className.trim().replace('/', '.');
    }

    public Path getConfigPath() {
        return configPath;
    }

    public Set<String> getAllowList() {
        return allow;
    }

    public Set<String> getDenyList() {
        return deny;
    }

    public void setOnFastEventApproved(Runnable callback) {
        this.onFastEventApproved = callback;
        if (fastEventApproved.get()) {
            fireFastEventCallback();
        }
    }

    public boolean isFastEventApproved() {
        return fastEventApproved.get();
    }

    public void allowRuntime(String mixinClassName) {
        if (mixinClassName == null || mixinClassName.isBlank()) return;
        String normalized = normalize(mixinClassName);
        runtimeAllowed.add(normalized);
        if (normalized.startsWith(FAST_EVENT_PREFIX)) {
            markFastEventApproved();
        }
    }

    public void allowRuntime(Collection<String> mixinClassNames) {
        if (mixinClassNames == null) return;
        for (String name : mixinClassNames) {
            allowRuntime(name);
        }
    }

    public Decision evaluate(String mixinClassName, Supplier<byte[]> classBytesSupplier) {
        String normalized = normalize(mixinClassName);
        Decision decision;
        if (runtimeAllowed.contains(normalized)) {
            decision = Decision.RUNTIME_API;
        } else if (deny.contains(normalized)) {
            decision = Decision.DENIED_BY_CONFIG;
        } else if (allow.contains(normalized)) {
            decision = Decision.ALLOWED_BY_CONFIG;
        } else if (hasCrossLayerAnnotation(normalized, classBytesSupplier)) {
            decision = Decision.ALLOWED_BY_ANNOTATION;
        } else {
            decision = Decision.DENIED_BY_DEFAULT;
        }
        if (decision.isAllowed() && normalized.startsWith(FAST_EVENT_PREFIX)) {
            markFastEventApproved();
        }
        return decision;
    }

    private boolean hasCrossLayerAnnotation(String normalizedName, Supplier<byte[]> classBytesSupplier) {
        Boolean cached = annotationCache.get(normalizedName);
        if (cached != null) return cached;
        if (classBytesSupplier == null) return false;
        byte[] bytes = classBytesSupplier.get();
        if (bytes == null || bytes.length == 0) return false;
        boolean found = scanCrossLayerAnnotation(bytes);
        annotationCache.put(normalizedName, found);
        return found;
    }

    public static boolean scanCrossLayerAnnotation(byte[] classBytes) {
        boolean[] found = {false};
        ClassReader reader = new ClassReader(classBytes);
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (!visible && CROSS_LAYER_DESC.equals(descriptor)) {
                    found[0] = true;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    private void markFastEventApproved() {
        fastEventApproved.set(true);
        fireFastEventCallback();
    }

    private void fireFastEventCallback() {
        Runnable callback = this.onFastEventApproved;
        if (callback != null && fastEventCallbackFired.compareAndSet(false, true)) {
            callback.run();
        }
    }

    public void recordBlocked(String mixinClassName, String targetClassName, Decision decision) {
        if (decision == null || decision.isAllowed()) return;
        String mixin = normalize(mixinClassName);
        String target = normalize(targetClassName);
        if (!loggedBlocks.add(mixin + "->" + target)) return;
        BlockedEntry entry = new BlockedEntry(mixin, target, decision);
        if (loggingReady) {
            logBlocked(entry);
        } else {
            pendingBlocks.add(entry);
        }
    }

    public void enableImmediateLoggingAndReport() {
        loggingReady = true;
        reportBlocked();
    }

    public void reportBlocked() {
        BlockedEntry entry;
        while ((entry = pendingBlocks.poll()) != null) {
            logBlocked(entry);
        }
    }

    private void logBlocked(BlockedEntry entry) {
        if (entry.decision == Decision.DENIED_BY_CONFIG) {
            Constants.LOGGER.warn(
                    "Blocked cross-layer mixin {} targeting {} (explicitly denied in {}). Remove it from \"deny\" to allow.",
                    entry.mixinClass, entry.targetClass, configPath);
        } else {
            Constants.LOGGER.warn(
                    "Blocked cross-layer mixin {} targeting {} (not whitelisted). Add @CrossLayer to the mixin or add \"{}\" to \"allow\" in {}.",
                    entry.mixinClass, entry.targetClass, entry.mixinClass, configPath);
        }
    }
}
