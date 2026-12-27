package cn.ksmcbrigade.mr.transformers.compat;

import cn.ksmcbrigade.mr.Constants;
import cpw.mods.cl.ModuleClassLoader;
import net.minecraftforge.eventbus.api.IEventListener;

import java.lang.reflect.Field;
import java.util.Map;

/** FastEvent emits listener wrappers in the event bus loader which reference mod classes. */
public final class FastEventClassLoaderBridge {
    private FastEventClassLoaderBridge() {}

    @SuppressWarnings("unchecked")
    public static void install(ClassLoader gameLoader) {
        if (!(gameLoader instanceof ModuleClassLoader)) return;
        try {
            Field packages = ModuleClassLoader.class.getDeclaredField("packageLookup");
            packages.setAccessible(true);
            Map<String, ?> gamePackages = (Map<String, ?>) packages.get(gameLoader);
            if (!gamePackages.containsKey("zank.mods.fast_event")) return;

            ClassLoader eventLoader = IEventListener.class.getClassLoader();
            if (eventLoader == gameLoader || !(eventLoader instanceof ModuleClassLoader)) return;
            Field parents = ModuleClassLoader.class.getDeclaredField("parentLoaders");
            parents.setAccessible(true);
            Map<String, ClassLoader> routes = (Map<String, ClassLoader>) parents.get(eventLoader);
            for (String name : gamePackages.keySet()) {
                routes.putIfAbsent(name, gameLoader);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Constants.LOGGER.warn("Could not install FastEvent class loader bridge", e);
        }
    }
}
