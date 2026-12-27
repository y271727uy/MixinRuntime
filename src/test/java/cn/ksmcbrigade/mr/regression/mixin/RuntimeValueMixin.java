package cn.ksmcbrigade.mr.regression.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(targets = "cn.ksmcbrigade.mr.regression.RuntimeGameChecks$Target", remap = false)
public abstract class RuntimeValueMixin {
    /**
     * @author MixinRuntime regression checks
     * @reason Verify runtime method-body replacement without changing the JVM class schema.
     */
    @Overwrite(remap = false)
    public static int value() { return 2; }
}
