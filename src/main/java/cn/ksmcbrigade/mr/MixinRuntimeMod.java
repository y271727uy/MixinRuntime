package cn.ksmcbrigade.mr;

import net.neoforged.fml.common.Mod;

@Mod("mr")
public class MixinRuntimeMod {

    public MixinRuntimeMod() {
        if (!cn.ksmcbrigade.mr.mixin.MixinRuntimePlugin.loaded) {
            throw new IllegalStateException("MixinRuntime plugin initialization failed; see the earlier startup error");
        }
        Constants.LOGGER.info("{} Loaded.",MixinRuntimeMod.class.getSimpleName());
    }
}
