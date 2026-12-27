package cn.ksmcbrigade.mr.regression;

import cn.ksmcbrigade.mr.Constants;

import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinProcessorUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinTransformerUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinUtils;
import net.neoforged.fml.common.Mod;
import org.spongepowered.asm.service.MixinService;

@Mod("mr_runtime_checks")
public final class RuntimeGameChecks {
    public RuntimeGameChecks() throws Exception {
        if (!Boolean.getBoolean("mixinruntime.runtimeSmoke")) {
            throw new IllegalStateException("The regression mod must only be loaded by runRuntimeSmoke");
        }
        if (Target.value() != 1) throw new AssertionError("Runtime target was modified before configuration registration");
        Object processor = MixinProcessorUtils.getProcessor(MixinTransformerUtils.getTransformer());
        int before = MixinProcessorUtils.getConfigs(processor).size();
        MixinUtils.reapplyMixinConfigs("mr-runtime-regression.mixins.json");
        if (Target.value() != 2) throw new AssertionError("Runtime mixin did not redefine the already loaded target");
        int registered = MixinProcessorUtils.getConfigs(processor).size();
        if (registered != before + 1) throw new AssertionError("Runtime config was lost or registered more than once");
        MixinUtils.reapplyMixinConfigs("mr-runtime-regression.mixins.json");
        if (Target.value() != 2 || MixinProcessorUtils.getConfigs(processor).size() != registered) {
            throw new AssertionError("Repeated runtime reapplication damaged the target/config registry");
        }
        if (MixinProcessorUtils.getConfigs(processor) == MixinProcessorUtils.getPendingConfigs(processor)
                || !MixinProcessorUtils.getPendingConfigs(processor).isEmpty()) {
            throw new AssertionError("Runtime config preparation corrupted the pending queue");
        }
        if (!MixinService.getService().getClassTracker().isClassLoaded(Target.class.getName())) {
            throw new AssertionError("Runtime preparation leaked the early-class-load bypass");
        }
        if (MixinAgentUtils.agentTransformsRedefinitions()) {
            throw new AssertionError("Default initialization unexpectedly installed a global Mixin redefinition hook");
        }
        Constants.LOGGER.info("PASS: NeoForge runtime mixin registration and repeated redefinition (1 -> 2 -> 2)");
        // Exercise the same path as a later stock agentmain, without updating any
        // MixinRuntime flag. Detection must inspect the live transformer registry.
        org.spongepowered.tools.agent.MixinAgent.init(MixinAgentUtils.getInst());
        if (!MixinAgentUtils.agentTransformsRedefinitions()) throw new AssertionError("Late stock agent was not detected");
        if (StockTarget.value() != 3) throw new AssertionError("Stock target changed before runtime registration");
        MixinUtils.reapplyMixinConfigs("mr-runtime-stock-regression.mixins.json");
        if (StockTarget.value() != 4) throw new AssertionError("Stock agent failed the initial runtime redefinition");
        MixinUtils.reapplyMixinConfigs("mr-runtime-stock-regression.mixins.json");
        if (StockTarget.value() != 4) throw new AssertionError("Stock agent duplicated/damaged repeated reapplication");
        MixinUtils.reapplyMixinConfigs("mr-runtime-regression.mixins.json");
        if (Target.value() != 2) throw new AssertionError("Late stock attachment damaged an existing runtime target");
        Constants.LOGGER.info("PASS: late stock Mixin agent registration and repeated redefinition (3 -> 4 -> 4)");
        java.nio.file.Files.writeString(java.nio.file.Path.of("runtime-smoke.ok"), "PASS\n");
        // Development launchers can bypass the EULA gate. End this isolated
        // test JVM explicitly before server/world startup instead of waiting.
        System.exit(0);
    }

    public static final class Target {
        public static int value() { return 1; }
    }

    public static final class StockTarget {
        public static int value() { return 3; }
    }
}
