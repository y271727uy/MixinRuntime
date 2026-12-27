package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.transformers.ModLauncherClassTrackerTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.modlauncher.ModLauncherClassTracker;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.InvocationTargetException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

public class MixinUtils {
    private static final AtomicBoolean TRACKER_INSTALLED = new AtomicBoolean();
    private static final ReentrantLock RUNTIME_OPERATION = new ReentrantLock();
    private static volatile cn.ksmcbrigade.mr.transformers.MixinAgentTransformerGuard agentGuard;

    public static void fixClassLoader(Instrumentation inst) throws Exception {
        Objects.requireNonNull(inst, "Instrumentation is not available");
        if (!TRACKER_INSTALLED.compareAndSet(false, true)) return;
        ModLauncherClassTrackerTransformer tracker = new ModLauncherClassTrackerTransformer();
        var guard = new cn.ksmcbrigade.mr.transformers.MixinAgentTransformerGuard();
        boolean trackerRegistered = false;
        boolean guardRegistered = false;
        try {
            if (!inst.isRetransformClassesSupported() || !inst.isModifiableClass(ModLauncherClassTracker.class)) {
                throw new UnsupportedOperationException("Cannot install the runtime Mixin class tracker");
            }
            cn.ksmcbrigade.mr.utils.InstUtils.initializeCaptureContext();
            inst.addTransformer(guard, true);
            guardRegistered = true;
            agentGuard = guard;
            for (Class<?> loaded : inst.getAllLoadedClasses()) {
                if (loaded.getName().equals(cn.ksmcbrigade.mr.transformers.MixinAgentTransformerGuard.TARGET.replace('/', '.'))) {
                    inst.retransformClasses(loaded);
                    requireAgentCaptureGuard();
                }
            }
            inst.addTransformer(tracker, true);
            trackerRegistered = true;
            inst.retransformClasses(ModLauncherClassTracker.class);
            if (!tracker.wasTransformed()) {
                throw new IllegalStateException("The runtime Mixin class tracker patch was not applied");
            }
            // Do not patch ModuleClassLoader or MixinProcessor. Normal class loads
            // keep their original loaders and Mixin's illegal-class/reentry guards.
        } catch (Exception | LinkageError e) {
            if (trackerRegistered) inst.removeTransformer(tracker);
            if (guardRegistered) inst.removeTransformer(guard);
            agentGuard = null;
            TRACKER_INSTALLED.set(false);
            throw e;
        }
    }

    public static void requireAgentCaptureGuard() {
        if (agentGuard == null || !agentGuard.wasTransformed()) {
            throw new IllegalStateException("The stock Mixin agent cannot be used without its bytecode-capture guard");
        }
    }

    public static Config toConfig(String configFile) {
        return Objects.requireNonNull(Config.create(configFile, MixinEnvironment.getCurrentEnvironment()),
                "Mixin configuration could not be created: " + configFile);
    }

    public static void reapplyMixinConfigs(String configFile)
            throws InvocationTargetException, NoSuchMethodException, IllegalAccessException {
        Objects.requireNonNull(configFile, "Mixin configuration name must not be null");
        IMixinTransformer transformer = MixinTransformerUtils.getTransformer();
        Object processor = Objects.requireNonNull(MixinProcessorUtils.getProcessor(transformer));
        beginOperation(processor);
        try {
            IMixinConfig config = MixinProcessorUtils.findConfig(processor, configFile);
            if (config == null) {
                config = toConfig(configFile).getConfig();
                MixinProcessorUtils.prepareConfig(processor, config, transformer);
            } else {
                // Refresh selected mixin bytecode without defining or initializing
                // the real mixin classes in the game class loader.
                for (String mixin : MixinConfigUtils.getSelectedMixinList(config)) {
                    ClassNode node = readMixinNode(mixin);
                    synchronized (processor) {
                        transformer.reload(mixin, node);
                    }
                }
            }
            applyTargets(resolveLoadedTargets(config.getTargets()), transformer, processor);
        } finally {
            RUNTIME_OPERATION.unlock();
        }
    }

    // Retain the public entry point used by the user's 1.20.1 integrations.
    public static void getMixins(String configFile)
            throws InvocationTargetException, NoSuchMethodException, IllegalAccessException {
        reapplyMixinConfigs(configFile);
    }

    public static void reapply(Class<?> mixinClass) {
        Objects.requireNonNull(mixinClass, "Mixin class must not be null");
        IMixinTransformer transformer = MixinTransformerUtils.getTransformer();
        Object processor = Objects.requireNonNull(MixinProcessorUtils.getProcessor(transformer));
        beginOperation(processor);
        try {
            ClassNode mixin = readMixinNode(mixinClass.getName());
            List<String> targets;
            synchronized (processor) {
                targets = transformer.reload(mixinClass.getName(), mixin);
            }
            applyTargets(resolveLoadedTargets(targets), transformer, processor);
        } catch (Exception | LinkageError e) {
            Constants.LOGGER.error("Failed to reapply mixin {}", mixinClass.getName(), e);
        } finally {
            RUNTIME_OPERATION.unlock();
        }
    }

    private static void beginOperation(Object processor) {
        MixinProcessorUtils.requireHealthy();
        if (Thread.holdsLock(processor)) {
            throw new IllegalStateException("Runtime mixins cannot run from a Mixin transformation callback");
        }
        if (RUNTIME_OPERATION.isHeldByCurrentThread() || !RUNTIME_OPERATION.tryLock()) {
            throw new IllegalStateException("Another runtime Mixin operation is already in progress");
        }
    }

    private static ClassNode readMixinNode(String mixin) {
        // ModLauncher rejects getClassNode(name, false). Reading the class
        // resource also avoids reentering its transformation chain on reload.
        String resource = mixin.replace('.', '/') + ".class";
        try (InputStream input = MixinService.getService().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing mixin class resource: " + resource);
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, ClassReader.EXPAND_FRAMES);
            return node;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read mixin bytecode: " + mixin, e);
        }
    }

    private static void applyTargets(List<Class<?>> targets, IMixinTransformer transformer, Object processor) {
        Instrumentation inst = Objects.requireNonNull(MixinAgentUtils.getInst(), "Instrumentation is not available");
        List<ClassDefinition> definitions = new ArrayList<>();
        boolean usesAgent = MixinAgentUtils.agentTransformsRedefinitions();
        try {
            for (Class<?> target : targets) {
                if (!inst.isModifiableClass(target)) {
                    Constants.LOGGER.warn("Cannot redefine unmodifiable target {}", target.getName());
                    continue;
                }
                // A stock Mixin agent supplied by the launcher already transforms
                // redefinitions. Feed it the original once; otherwise apply manually.
                byte[] bytes = usesAgent
                        ? MixinAgentUtils.getOriginalTargetBytecode(target)
                        : MixinTransformerUtils.transform(transformer, inst, target);
                definitions.add(new ClassDefinition(target, bytes));
            }
            if (definitions.isEmpty()) return;
            // Never enter Instrumentation while holding MixinProcessor's monitor:
            // callbacks may need the processor or another class loader's lock.
            if (Thread.holdsLock(processor)) {
                throw new IllegalStateException("Cannot redefine classes while transforming a Mixin");
            }
            if (usesAgent != MixinAgentUtils.agentTransformsRedefinitions()) {
                throw new IllegalStateException("The Mixin agent changed while preparing redefinition; retry the runtime operation");
            }
            inst.redefineClasses(definitions.toArray(ClassDefinition[]::new));
        } catch (UnsupportedOperationException | UnmodifiableClassException e) {
            throw new IllegalStateException("The JVM rejected runtime mixin redefinition. Adding/removing fields, methods, "
                    + "interfaces or changing inheritance requires a JVM with structural hot-swap support or a restart.", e);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("A runtime Mixin target disappeared during redefinition", e);
        }
    }

    public static List<Class<?>> getTargetClasses(Class<?> mixinClass) {
        return resolveLoadedTargets(getMixinTargetsByASM(mixinClass));
    }

    private static List<Class<?>> resolveLoadedTargets(Collection<String> targetNames) {
        Set<String> names = new LinkedHashSet<>();
        for (String name : targetNames) names.add(name.replace('/', '.'));
        Instrumentation inst = Objects.requireNonNull(MixinAgentUtils.getInst(), "Instrumentation is not available");
        Map<String, Class<?>> targets = new LinkedHashMap<>();
        Object gameLoader = System.getProperties().get("transforming_class_loader");
        Set<Class<?>> visible = null;
        if (gameLoader instanceof ClassLoader loader) {
            visible = new HashSet<>();
            for (Class<?> initiated : inst.getInitiatedClasses(loader)) visible.add(initiated);
        }
        for (Class<?> loaded : inst.getAllLoadedClasses()) {
            if (!names.contains(loaded.getName()) || (visible != null && !visible.contains(loaded))) continue;
            Class<?> previous = targets.putIfAbsent(loaded.getName(), loaded);
            if (previous != null && previous != loaded) {
                throw new IllegalStateException("Ambiguous class loaders for runtime Mixin target " + loaded.getName());
            }
        }
        // Classes not loaded yet are intentionally left alone. The normal game
        // transformation pipeline will apply the registered config on first load.
        return new ArrayList<>(targets.values());
    }

    public static List<String> getMixinTargetsByASM(Class<?> mixinClass) {
        Objects.requireNonNull(mixinClass, "Mixin class must not be null");
        String resource = "/" + mixinClass.getName().replace('.', '/') + ".class";
        try (InputStream input = mixinClass.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Class resource is unavailable: " + resource);
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            Set<String> targets = new LinkedHashSet<>();
            if (node.invisibleAnnotations != null) {
                for (AnnotationNode annotation : node.invisibleAnnotations) {
                    if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;") || annotation.values == null) continue;
                    for (int i = 0; i < annotation.values.size(); i += 2) {
                        Object key = annotation.values.get(i);
                        if (!"value".equals(key) && !"targets".equals(key)) continue;
                        for (Object value : (List<?>) annotation.values.get(i + 1)) {
                            if (value instanceof Type type) targets.add(type.getClassName());
                            else if (value instanceof String name) targets.add(name.replace('/', '.'));
                        }
                    }
                }
            }
            return new ArrayList<>(targets);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read mixin targets from " + mixinClass.getName(), e);
        }
    }
}
