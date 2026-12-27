package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.transformers.ModLauncherClassTrackerTransformer;
import cn.ksmcbrigade.mr.utils.UnsafeUtils;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.tools.agent.MixinAgent;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Properties;

public class MixinProcessorUtils {
    private static volatile Throwable registrationFailure;

    public static void requireHealthy() {
        if (registrationFailure != null) {
            throw new IllegalStateException("A previous runtime Mixin configuration failed during preparation; "
                    + "restart before registering or reapplying runtime mixins", registrationFailure);
        }
    }
    public static Object getProcessor(MixinAgent agent) {
        return getProcessor(MixinAgentUtils.getTransformer(agent));
    }

    public static Object getProcessor(IMixinTransformer transformer) {
        return UnsafeUtils.getFieldValue(Objects.requireNonNull(transformer), "processor", Object.class);
    }

    public static List<Object> getConfigs(Object processor) {
        return UnsafeUtils.getFieldValue(processor, "configs", List.class);
    }

    public static List<Object> getPendingConfigs(Object processor) {
        return UnsafeUtils.getFieldValue(processor, "pendingConfigs", List.class);
    }

    public static void setConfigs(Object processor, List<Object> configs) {
        synchronized (processor) {
            List<Object> copy = new ArrayList<>(configs);
            List<Object> active = Objects.requireNonNull(getConfigs(processor));
            active.clear();
            active.addAll(copy);
        }
    }

    public static void setPendingConfigs(Object processor, List<Object> configs) {
        synchronized (processor) {
            List<Object> copy = new ArrayList<>(configs);
            List<Object> pending = Objects.requireNonNull(getPendingConfigs(processor));
            pending.clear();
            pending.addAll(copy);
        }
    }

    public static void addIntoProcessor(Object processor, IMixinConfig config) {
        synchronized (processor) {
            List<Object> configs = Objects.requireNonNull(getConfigs(processor));
            if (!configs.contains(config)) {
                configs.add(config);
                sortConfigs(configs);
            }
            // Never point pendingConfigs at configs. Mixin clears pendingConfigs
            // after preparing it, which would otherwise erase every active config.
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void sortConfigs(List<Object> configs) {
        Collections.sort((List) configs);
    }

    public static IMixinConfig findConfig(Object processor, String name) {
        synchronized (processor) {
            for (Object config : Objects.requireNonNull(getConfigs(processor))) {
                if (config instanceof IMixinConfig mixinConfig && mixinConfig.getName().equals(name)) {
                    return mixinConfig;
                }
            }
            return null;
        }
    }

    public static void prepareConfig(Object processor, IMixinConfig config, IMixinTransformer transformer)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        requireHealthy();
        if (Thread.holdsLock(processor)) {
            throw new IllegalStateException("Runtime mixins cannot be registered from a Mixin transformation callback");
        }
        Method prepare = processor.getClass().getDeclaredMethod("prepareConfigs", MixinEnvironment.class, Extensions.class);
        prepare.setAccessible(true);
        try {
            // This loads/configures the plugin and optional refmap wrapper. Do
            // not hold the processor monitor while initializing those classes.
            MixinConfigUtils.onSelect(config);
        } catch (NoSuchMethodException | InvocationTargetException | IllegalAccessException | RuntimeException | Error e) {
            registrationFailure = e;
            throw e;
        }
        synchronized (processor) {
            requireHealthy();
            List<Object> pending = Objects.requireNonNull(getPendingConfigs(processor));
            List<Object> active = Objects.requireNonNull(getConfigs(processor));
            if (pending == active || !pending.isEmpty()) {
                throw new IllegalStateException("Mixin is already preparing configurations");
            }
            Properties properties = System.getProperties();
            String key = ModLauncherClassTrackerTransformer.PREPARING_THREAD_KEY;
            Object previous = properties.put(key, Thread.currentThread());
            boolean complete = false;
            try {
                pending.add(config);
                // Use the native listener/side/plugin/postInitialise lifecycle.
                prepare.invoke(processor, MixinEnvironment.getCurrentEnvironment(), transformer.getExtensions());
                complete = true;
            } catch (InvocationTargetException | IllegalAccessException | RuntimeException | Error e) {
                // Mixin also caches prepared flags, mixin info and global names.
                // List rollback alone cannot make a failed config safe to retry.
                registrationFailure = e;
                throw e;
            } finally {
                if (!complete) {
                    pending.remove(config);
                    active.remove(config);
                }
                if (previous == null) properties.remove(key);
                else properties.put(key, previous);
            }
        }
    }
}
