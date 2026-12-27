package cn.ksmcbrigade.mr.regression.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(targets = "cn.ksmcbrigade.mr.regression.RuntimeGameChecks$StockTarget", remap = false)
public abstract class RuntimeStockValueMixin {
    /**
     * @author MixinRuntime regression checks
     * @reason Verify single application with a late-attached stock Mixin agent.
     */
    @Overwrite(remap = false)
    public static int value() { return 4; }
}
