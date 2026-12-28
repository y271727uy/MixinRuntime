package cn.ksmcbrigade.mr.transformers.debug;

import cn.ksmcbrigade.mr.transformers.TransformFailures;
import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.modlauncher.TransformingClassLoader;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Never enter ModLauncher from a parent loader's defineClass callback. The caller
 * holds its class-loading lock and another thread in Mixin can need that very class.
 */
public final class ModuleClassLoaderTransformer implements ClassFileTransformer {
    private record Patch(byte[] original, byte[] result) {}

    private static final class Target {
        final ClassLoader loader;
        volatile Patch patch;

        Target(ClassLoader loader) {
            this.loader = loader;
        }
    }

    private final Map<String, Target> targets = new ConcurrentHashMap<>();
    private final Map<String, ClassLoader> parents;
    private final ClassLoader gameLoader;
    private final MethodHandle forward;
    private final Object processor;
    private final Predicate<String> targetAllowed;
    private final ThreadLocal<Set<String>> pending = new ThreadLocal<>();

    public ModuleClassLoaderTransformer(ClassLoader gameLoader, Object processor) throws ReflectiveOperationException {
        this(gameLoader, processor, name -> true);
    }

    @SuppressWarnings("unchecked")
    public ModuleClassLoaderTransformer(ClassLoader gameLoader, Object processor,
                                        Predicate<String> targetAllowed) throws ReflectiveOperationException {
        this.gameLoader = gameLoader;
        this.processor = processor;
        this.targetAllowed = targetAllowed == null ? name -> true : targetAllowed;
        Class<?> owner = gameLoader instanceof TransformingClassLoader
                ? TransformingClassLoader.class : gameLoader.getClass();
        Method method = owner.getDeclaredMethod("maybeTransformClassBytes",
                byte[].class, String.class, String.class);
        method.setAccessible(true);
        forward = MethodHandles.lookup().unreflect(method).bindTo(gameLoader);
        Field field = ModuleClassLoader.class.getDeclaredField("parentLoaders");
        field.setAccessible(true);
        parents = (Map<String, ClassLoader>) field.get(gameLoader);
    }

    private ClassLoader parentFor(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? null : parents.get(name.substring(0, dot));
    }

    public boolean isParentTarget(String name) {
        ClassLoader parent = parentFor(name);
        return parent instanceof ModuleClassLoader && !(parent instanceof TransformingClassLoader);
    }

    public boolean owns(Class<?> target) {
        return target.getClassLoader() instanceof ModuleClassLoader
                && target.getClassLoader() == parentFor(target.getName());
    }

    public void addTargets(Set<String> names) {
        Set<String> batch = new LinkedHashSet<>();
        for (String name : names) {
            ClassLoader parent = parentFor(name);
            if (!(parent instanceof ModuleClassLoader) || parent instanceof TransformingClassLoader) continue;
            String internal = name.replace('.', '/');
            targets.put(internal, new Target(parent));
            batch.add(internal);
        }
        if (batch.isEmpty()) return;
        if (Thread.holdsLock(processor)) {
            // acceptTargets runs before postInitialise. The first outer GAME definition
            // on this same thread follows config validation and release of the monitor.
            Set<String> previous = pending.get();
            if (previous == null) pending.set(batch);
            else previous.addAll(batch);
        } else {
            for (String target : batch) prepare(target);
        }
    }

    private void prepare(String internal) {
        Target waiting = targets.get(internal);
        if (waiting == null || waiting.patch != null) return;
        String name = internal.replace('/', '.');
        if (!targetAllowed.test(name)) {
            targets.remove(internal, waiting);
            return;
        }
        try (InputStream input = waiting.loader.getResourceAsStream(internal + ".class")) {
            if (input == null) throw new IOException("Missing class resource for " + name);
            byte[] original = input.readAllBytes();
            byte[] result = (byte[]) forward.invokeExact(original, name, "classloading");
            if (result != null && !Arrays.equals(result, original)) {
                // A parent that already defined the class consumes the pending entry.
                // Never publish a stale patch after losing that race.
                waiting.patch = new Patch(original, result);
            } else {
                targets.remove(internal, waiting);
            }
        } catch (Throwable failure) {
            targets.remove(internal, waiting);
            TransformFailures.record(name, failure);
        }
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> redefined,
                            ProtectionDomain domain, byte[] bytes) {
        if (redefined != null || name == null || targets.isEmpty()) return null;
        if (loader == gameLoader) {
            Set<String> batch = pending.get();
            if (batch != null && !Thread.holdsLock(processor)) {
                pending.remove();
                for (String target : batch) prepare(target);
            }
            return null;
        }
        Target target = targets.get(name);
        if (target == null || target.loader != loader) return null;
        // Never overwrite another agent's edits, or bytes from a different module.
        if (!targets.remove(name, target)) return null;
        Patch patch = target.patch;
        if (patch == null) {
            TransformFailures.record(name, new IllegalStateException("Parent class loaded before patch was ready"));
            return null;
        }
        if (!Arrays.equals(bytes, patch.original)) {
            TransformFailures.record(name, new IllegalStateException("Parent class bytes changed before definition"));
            return null;
        }
        return patch.result;
    }
}
