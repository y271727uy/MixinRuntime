package cn.ksmcbrigade.mr.mixin;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.utils.ModuleUtils;
import cn.ksmcbrigade.mr.utils.UnsafeUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinUtils;
import cpw.mods.modlauncher.TransformingClassLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.io.File;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public class MixinRuntimePlugin implements IMixinConfigPlugin {
    public static volatile boolean loaded;
    private static final AtomicBoolean LOADING = new AtomicBoolean();

    @Override
    public void onLoad(String mixinPackage) {
        if (loaded) return;
        if (!LOADING.compareAndSet(false, true)) {
            throw new IllegalStateException("MixinRuntime initialization is already in progress");
        }
        try {
            Constants.LOGGER.info("{} Loading...", MixinRuntimePlugin.class.getSimpleName());
            if (MixinRuntimePlugin.class.getClassLoader() instanceof TransformingClassLoader loader) {
                System.getProperties().put("transforming_class_loader", loader);
            }

            if (MixinAgentUtils.getInst() == null && !(System.getProperties().get("inst") instanceof Instrumentation)) {
                File agent = new File("MixinRuntimeAgent.jar").getAbsoluteFile();
                try (InputStream input = Objects.requireNonNull(
                        MixinRuntimePlugin.class.getResourceAsStream("/MixinRuntimeAgent-1.0.jar"), "Missing embedded agent JAR")) {
                    Files.copy(input, agent.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                UnsafeUtils.loadAgent(agent.getPath());
            }
            Instrumentation inst = MixinAgentUtils.getInst();
            if (inst == null && System.getProperties().get("inst") instanceof Instrumentation attached) inst = attached;
            Objects.requireNonNull(inst, "Agent attachment did not provide Instrumentation");

            // Open JDK reflection access to this module, not every module to every
            // other module. Preserve NeoForge's normal module/class-loader graph.
            ModuleUtils.openAllModulesToModule(MixinRuntimePlugin.class.getModule());
            MixinUtils.fixClassLoader(inst);
            MixinAgentUtils.initAndEnableMixinAgent();
            loaded = true;
            Constants.LOGGER.info("{} Loaded.", MixinRuntimePlugin.class.getSimpleName());
        } catch (Exception | LinkageError e) {
            throw new IllegalStateException("Failed to initialize MixinRuntime", e);
        } finally {
            LOADING.set(false);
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
