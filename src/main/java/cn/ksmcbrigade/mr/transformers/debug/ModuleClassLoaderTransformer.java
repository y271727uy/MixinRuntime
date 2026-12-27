package cn.ksmcbrigade.mr.transformers.debug;

import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.modlauncher.TransformingClassLoader;

import java.lang.instrument.ClassFileTransformer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Only forward declared parent-layer targets. Rewriting ModuleClassLoader itself made
 * even Mixin's own dependencies enter ModLauncher under their class-loading locks.
 */
public final class ModuleClassLoaderTransformer implements ClassFileTransformer {
    private final Set<String> targets = ConcurrentHashMap.newKeySet();
    private final MethodHandle forward;
    private final AtomicBoolean forwarding = new AtomicBoolean();

    public ModuleClassLoaderTransformer(ClassLoader gameLoader) throws ReflectiveOperationException {
        // Resolve on the Forge thread, before registering the transformer. No system
        // loader bridge or global reference to the GAME loader is needed.
        Class<?> owner = gameLoader instanceof TransformingClassLoader
                ? TransformingClassLoader.class : gameLoader.getClass();
        Method method = owner.getDeclaredMethod("maybeTransformClassBytes",
                byte[].class, String.class, String.class);
        method.setAccessible(true);
        forward = MethodHandles.lookup().unreflect(method).bindTo(gameLoader);
    }

    public void addTargets(Set<String> names) {
        for (String name : names) {
            targets.add(name.replace('.', '/'));
        }
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> redefined,
                            ProtectionDomain domain, byte[] bytes) {
        if (redefined != null || name == null || !targets.contains(name)
                || !(loader instanceof ModuleClassLoader) || loader instanceof TransformingClassLoader) {
            return null;
        }
        if (!forwarding.compareAndSet(false, true)) return null;
        try {
            return (byte[]) forward.invokeExact(bytes, name.replace('/', '.'), "classloading");
        } catch (Throwable failure) {
            throw new IllegalStateException("Cannot forward " + name, failure);
        } finally {
            forwarding.set(false);
        }
    }
}
