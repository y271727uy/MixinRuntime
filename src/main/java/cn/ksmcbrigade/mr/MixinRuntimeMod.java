package cn.ksmcbrigade.mr;

import cn.ksmcbrigade.mr.utils.mixin.MixinUtils;
import net.minecraftforge.fml.common.Mod;

@Mod("mr")
public class MixinRuntimeMod {

    public MixinRuntimeMod() {
        MixinUtils.onModInitialized();
        Constants.LOGGER.info("{} Loaded.",MixinRuntimeMod.class.getSimpleName());
    }
}
