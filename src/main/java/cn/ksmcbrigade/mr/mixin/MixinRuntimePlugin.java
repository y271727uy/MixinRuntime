package cn.ksmcbrigade.mr.mixin;

import cn.ksmcbrigade.mr.Constants;
import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.modlauncher.TransformingClassLoader;
import org.spongepowered.asm.mixin.MixinEnvironment;
import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinUtils;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.lang.instrument.Instrumentation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public class MixinRuntimePlugin implements IMixinConfigPlugin {

    public static volatile boolean loaded;
    private static final AtomicBoolean INITIALIZING = new AtomicBoolean();

    @Override
    public void onLoad(String mixinPackage) {
        if (loaded || !INITIALIZING.compareAndSet(false, true)) return;
        try {
            if (loaded) return;
            Instrumentation inst = MixinAgentUtils.findInstrumentation();
            if (inst == null) {
                Constants.LOGGER.warn("No MixinRuntime agent. Runtime mixins disabled for this launch.");
                return;
            }
            openRuntimePackages(inst);
            MixinAgentUtils.initAndEnableMixinAgent(inst);
            MixinUtils.fixClassLoader(inst);
            loaded = true;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize MixinRuntime", e);
        } finally {
            INITIALIZING.set(false);
        }
        Constants.LOGGER.info("{} Loaded.", MixinRuntimePlugin.class.getSimpleName());
    }

    // onLoad runs under Mixin's processor monitor. Avoid walking every module pair
    // and changing access between unrelated libraries during class selection.
    private static void openRuntimePackages(Instrumentation inst) {
        Set<Module> target = Set.of(MixinRuntimePlugin.class.getModule());
        inst.redefineModule(MixinEnvironment.class.getModule(), Set.of(), Map.of(), Map.of(
                "org.spongepowered.asm.mixin.transformer", target,
                "org.spongepowered.asm.transformers", target,
                "org.spongepowered.asm.service", target,
                "org.spongepowered.tools.agent", target), Set.of(), Map.of());
        for (Class<?> loader : List.of(ModuleClassLoader.class, TransformingClassLoader.class)) {
            inst.redefineModule(loader.getModule(), Set.of(), Map.of(),
                    Map.of(loader.getPackageName(), target), Set.of(), Map.of());
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        MixinUtils.registerTargets(myTargets);
        MixinUtils.registerTargets(otherTargets);
    }

    @Override
    public List<String> getMixins() {
        return List.of();
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {

    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {

    }
}
