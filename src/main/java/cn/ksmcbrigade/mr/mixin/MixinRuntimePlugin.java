package cn.ksmcbrigade.mr.mixin;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.utils.ModuleUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinUtils;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.lang.instrument.Instrumentation;
import java.util.List;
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
            ModuleUtils.openAllModules();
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
