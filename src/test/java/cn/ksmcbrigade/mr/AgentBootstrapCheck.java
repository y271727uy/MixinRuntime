package cn.ksmcbrigade.mr;

import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.forgespi.language.IModLanguageProvider;

import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.ServiceLoader;

/** Exercise service discovery, extraction and child-process attach without -javaagent. */
public final class AgentBootstrapCheck {
    public static void main(String[] args) throws Exception {
        Path gameDir = Path.of("").toAbsolutePath();
        FMLPaths.loadAbsolutePaths(gameDir);
        String originalSetting = System.getProperty("jdk.attach.allowAttachSelf");
        assert MixinAgentUtils.findInstrumentation() == null;
        var provider = ServiceLoader.load(IModLanguageProvider.class).stream()
                .filter(p -> p.type().getName().equals("cn.ksmcbrigade.mr.bootstrap.MixinRuntimeBootstrap"))
                .findFirst().orElseThrow();
        provider.get();
        assert Files.isRegularFile(gameDir.resolve("MixinRuntimeAgent.jar"));
        assert "attach".equals(System.getProperty("mixinruntime.agent.mode"));
        Instrumentation inst = Objects.requireNonNull(MixinAgentUtils.findInstrumentation());
        assert inst.isRetransformClassesSupported() && inst.isRedefineClassesSupported();
        provider.get();
        assert MixinAgentUtils.findInstrumentation() == inst;
        assert Objects.equals(originalSetting, System.getProperty("jdk.attach.allowAttachSelf"));
    }
}
