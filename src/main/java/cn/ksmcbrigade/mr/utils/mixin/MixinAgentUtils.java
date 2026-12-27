package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.utils.UnsafeUtils;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.tools.agent.MixinAgent;

import javax.annotation.Nullable;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;

public class MixinAgentUtils {
    static {
        try {
            // Unsafe static-field reads do not trigger JVM class initialization.
            Class.forName(MixinAgent.class.getName(), true, MixinAgent.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static volatile boolean initialized;
    private static volatile boolean agentTransformsRedefinitions;
    private static java.util.Set<Class<?>> loadedBeforeRecorder = java.util.Set.of();

    @SuppressWarnings("unchecked")
    public static List<MixinAgent> getAgents() {
        List<MixinAgent> agents = UnsafeUtils.getFieldValue(MixinAgent.class, "agents", List.class);
        if (agents == null) {
            throw new IllegalStateException("Cannot access the Mixin agent registry");
        }
        return agents;
    }

    public static MixinAgent getFirstAgent() {
        List<MixinAgent> agents = getAgents();
        if (agents.isEmpty()) {
            throw new IllegalStateException("MixinRuntime has not been initialized");
        }
        return agents.getFirst();
    }

    public static void setAgents(List<MixinAgent> agents) throws IllegalAccessException {
        Field field;
        try {
            field = MixinAgent.class.getDeclaredField("agents");
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("Unsupported Mixin agent registry", e);
        }
        field.setAccessible(true);
        field.set(null, Objects.requireNonNull(agents));
    }

    public static void setInst(Instrumentation inst) throws IllegalAccessException {
        try {
            Field field = MixinAgent.class.getDeclaredField("instrumentation");
            field.setAccessible(true);
            field.set(null, inst);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("Unsupported Mixin instrumentation field", e);
        }
    }

    @Nullable
    public static Instrumentation getInst() {
        return UnsafeUtils.getFieldValue(MixinAgent.class, "instrumentation", Instrumentation.class);
    }

    @Nullable
    public static IMixinTransformer getTransformer(MixinAgent agent) {
        return UnsafeUtils.getFieldValue(agent, "classTransformer", IMixinTransformer.class);
    }

    public static void initAgent(MixinAgent agent) throws Throwable {
        if (agentTransformsRedefinitions()) return;
        Method method = MixinAgent.class.getDeclaredMethod("initTransformer");
        method.setAccessible(true);
        method.invoke(agent);
        agentTransformsRedefinitions = true;
    }

    public static MixinAgent create() {
        if (!(MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof IMixinTransformer transformer)) {
            throw new IllegalStateException("The active Mixin transformer is not available yet");
        }
        // The constructor registers itself. Do not add it to agents a second time.
        return new MixinAgent(transformer);
    }

    public static void setSystemConfigs() {
        // Match the 1.20.1 branch: export/decompilation are opt-in diagnostics.
        if (!Boolean.getBoolean("mixinruntime.debug")) return;
        System.setProperty("mixin.debug.hotswap", "true");
        System.setProperty("mixin.debug.export", "true");
        System.setProperty("mixin.dumpTargetOnFailure", "true");
        System.setProperty("mixin.debug", "true");
        System.setProperty("mixin.debug.export.decompile", "true");
        System.setProperty("mixin.logging.level", "DEBUG");
        System.setProperty("mixin.debug.verbose", "true");
    }

    public static boolean agentTransformsRedefinitions() {
        Instrumentation inst = getInst();
        long installedCount = inst == null ? 0 : cn.ksmcbrigade.mr.utils.InstUtils.getTransformers(inst, true).stream()
                .filter(Objects::nonNull)
                .filter(transformer -> transformer.getClass().getName().equals("org.spongepowered.tools.agent.MixinAgent$Transformer")
                        && transformer.getClass().getClassLoader() == MixinAgent.class.getClassLoader()).count();
        if (installedCount > 1) {
            throw new IllegalStateException("Multiple stock Mixin redefinition hooks are installed; restart with one agent");
        }
        boolean installed = installedCount == 1;
        if (installed) MixinUtils.requireAgentCaptureGuard();
        agentTransformsRedefinitions = installed;
        return installed;
    }

    public static void initAndEnableMixinAgent() {
        if (initialized) return;
        setSystemConfigs();
        try {
            Instrumentation existing = getInst();
            Object attached = System.getProperties().get("inst");
            Instrumentation inst = existing != null ? existing
                    : attached instanceof Instrumentation value ? value : null;
            if (inst == null) {
                throw new IllegalStateException("The agent did not provide Instrumentation");
            }
            if (!inst.isRedefineClassesSupported() || !inst.isRetransformClassesSupported()) {
                throw new UnsupportedOperationException("The JVM must support class redefinition and retransformation");
            }

            MixinAgent agent;
            if (getAgents().isEmpty()) {
                // With no existing Mixin instrumentation this creates a metadata
                // cache, not a second global redefinition transformer. Our runtime
                // pipeline applies mixins explicitly, once, before redefineClasses.
                agent = create();
                agentTransformsRedefinitions = existing != null;
            } else {
                agent = getFirstAgent();
                agentTransformsRedefinitions = existing != null;
            }
            setInst(inst);
            IMixinTransformer transformer = Objects.requireNonNull(getTransformer(agent), "Missing Mixin transformer");
            Object processor = Objects.requireNonNull(MixinProcessorUtils.getProcessor(transformer), "Missing Mixin processor");
            java.util.Set<Class<?>> earlyClasses = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Class<?> loaded : inst.getAllLoadedClasses()) earlyClasses.add(loaded);
            loadedBeforeRecorder = earlyClasses;
            // onLoad runs after MixinTransformer construction. Setting a system
            // property here is too late to install its hot-swap metadata recorder.
            setHotSwapper(transformer, agent);
            setHotSwapper(processor, agent);
            initialized = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("Failed to initialize the Mixin runtime agent", e);
        }
    }

    private static void setHotSwapper(Object owner, MixinAgent agent) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField("hotSwapper");
        Object current = UnsafeUtils.getFieldValue(field, owner, Object.class);
        if (current == null) {
            UnsafeUtils.setFieldValue(field, owner, agent);
            if (UnsafeUtils.getFieldValue(field, owner, Object.class) != agent) {
                throw new IllegalStateException("Cannot install the Mixin hot-swap bytecode recorder");
            }
        }
    }

    public static byte[] getOriginalTargetBytecode(Class<?> target) {
        Object classLoader = Objects.requireNonNull(
                UnsafeUtils.getFieldValue(MixinAgent.class, "classLoader", Object.class), "Missing Mixin bytecode cache");
        try {
            Method method = classLoader.getClass().getDeclaredMethod("getOriginalTargetBytecode", String.class);
            method.setAccessible(true);
            byte[] bytes = (byte[]) method.invoke(classLoader, target.getName());
            if (bytes == null && initialized && !loadedBeforeRecorder.contains(target)) {
                // No target was recorded on first load, so this class has not
                // been mixed yet. The capture guard skips any stock Mixin agent
                // on this thread while obtaining the pre-mixin JVM baseline.
                agentTransformsRedefinitions();
                bytes = cn.ksmcbrigade.mr.utils.InstUtils.getClassBytes(
                        Objects.requireNonNull(getInst()), target);
            }
            if (bytes == null) {
                throw new IllegalStateException("No pre-mixin bytecode was recorded for " + target.getName()
                        + "; restart with MixinRuntime enabled before this class is loaded");
            }
            return bytes.clone();
        } catch (ReflectiveOperationException | java.lang.instrument.UnmodifiableClassException e) {
            throw new IllegalStateException("Cannot read original bytecode for " + target.getName(), e);
        }
    }
}
