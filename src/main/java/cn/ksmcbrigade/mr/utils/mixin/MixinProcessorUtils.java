package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.utils.UnsafeUtils;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.tools.agent.MixinAgent;

import java.util.List;

public class MixinProcessorUtils {

    public static Object getProcessor(MixinAgent agent){
        return getProcessor(MixinAgentUtils.getTransformer(agent));
    }

    public static Object getProcessor(IMixinTransformer iTransformer){
        return UnsafeUtils.getFieldValue(iTransformer,"processor",Object.class);
    }

    //List<MixinConfig>
    public static List<Object> getConfigs(Object processor){
        return UnsafeUtils.getFieldValue(processor,"configs",List.class);
    }

    //List<MixinConfig>
    public static List<Object> getPendingConfigs(Object processor){
        return UnsafeUtils.getFieldValue(processor,"pendingConfigs",List.class);
    }

    //List<MixinConfig>
    public static void setConfigs(Object processor, List<Object> configs){
        UnsafeUtils.setFieldValue(processor,"configs",configs);
    }

    //List<MixinConfig>
    public static void setPendingConfigs(Object processor,List<Object> configs){
        UnsafeUtils.setFieldValue(processor,"pendingConfigs",configs);
    }

    public static boolean containsConfig(Object processor, IMixinConfig config) {
        List<Object> configs = getConfigs(processor);
        synchronized (processor) {
            return containsIdentity(configs, config);
        }
    }

    private static boolean containsIdentity(List<Object> configs, IMixinConfig config) {
        for (Object current : configs) {
            if (current == config) return true;
        }
        return false;
    }

    public static void addIntoProcessor(Object processor,IMixinConfig config){
        // applyMixins iterates configs under this monitor and clears pendingConfigs after selection.
        // Never alias the two lists or invoke config/plugin code while publishing the new entry.
        List<Object> configs = getConfigs(processor);
        if (configs == null) {
            throw new IllegalStateException("Mixin processor configs unavailable");
        }
        synchronized (processor) {
            if (!containsIdentity(configs, config)) configs.add(config);
        }
    }
}
