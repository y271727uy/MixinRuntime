package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.utils.UnsafeUtils;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry;
import org.spongepowered.tools.agent.MixinAgent;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class MixinConfigUtils {
    private static volatile Field mixinMappingField;
    private static volatile Field preparedMixinsField;
    private static volatile Method mixinBytesMethod;
    public static Map<String,Object> getDecorations(IMixinConfig iMixinConfig){
        return UnsafeUtils.getFieldValue(iMixinConfig,"decorations",Map.class);
    }

    public static List<String> getMixins(IMixinConfig iMixinConfig){
        return (List<String>) UnsafeUtils.getFieldValue(iMixinConfig,"mixinClasses", List.class);
    }

    public static List<String> getMixinsClient(IMixinConfig iMixinConfig){
        return (List<String>) UnsafeUtils.getFieldValue(iMixinConfig,"mixinClassesClient", List.class);
    }

    public static List<String> getMixinsServer(IMixinConfig iMixinConfig){
        return (List<String>) UnsafeUtils.getFieldValue(iMixinConfig,"mixinClassesServer", List.class);
    }

    public static Set<String> getUnhandledTargets(IMixinConfig iMixinConfig){
        return UnsafeUtils.getFieldValue(iMixinConfig,"unhandledTargets", Set.class);
    }

    public static Set<String> getGlobalMixinList(IMixinConfig iMixinConfig){
        return UnsafeUtils.getFieldValue(iMixinConfig,"globalMixinList", Set.class);
    }

    public static void onSelect(IMixinConfig config) throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method = config.getClass().getDeclaredMethod("onSelect");
        method.setAccessible(true);
        method.invoke(config);
    }

    public static void prepare(IMixinConfig config, MixinAgent agent) throws InvocationTargetException, NoSuchMethodException, IllegalAccessException {
        prepare(config, Objects.requireNonNull(MixinAgentUtils.getTransformer(agent)));
    }

    public static void prepare(IMixinConfig config, IMixinTransformer transformer) throws InvocationTargetException, NoSuchMethodException, IllegalAccessException {
        prepare(config,transformer.getExtensions());
    }

    public static void prepare(IMixinConfig config, IExtensionRegistry extensions) throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method = config.getClass().getDeclaredMethod("prepare", Extensions.class);
        method.setAccessible(true);
        method.invoke(config,extensions);
    }

    public static void postInitialise(IMixinConfig config, IExtensionRegistry extensions)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method = config.getClass().getDeclaredMethod("postInitialise", Extensions.class);
        method.setAccessible(true);
        method.invoke(config, extensions);
    }

    @SuppressWarnings("unchecked")
    public static List<IMixinInfo> getMixinsForTarget(Object mixinConfig, String targetClassName)
            throws ReflectiveOperationException {
        Field field = mixinMappingField;
        if (field == null) {
            field = mixinConfig.getClass().getDeclaredField("mixinMapping");
            field.setAccessible(true);
            mixinMappingField = field;
        }
        Map<String, List<IMixinInfo>> mapping = (Map<String, List<IMixinInfo>>) field.get(mixinConfig);
        if (mapping == null || mapping.isEmpty()) return List.of();
        List<IMixinInfo> found = mapping.get(targetClassName);
        if (found == null) {
            found = mapping.get(targetClassName.replace('.', '/'));
        }
        return found == null ? List.of() : new ArrayList<>(found);
    }

    @SuppressWarnings("unchecked")
    public static List<IMixinInfo> getPreparedMixins(Object mixinConfig) throws ReflectiveOperationException {
        Field field = preparedMixinsField;
        if (field == null) {
            field = mixinConfig.getClass().getDeclaredField("mixins");
            field.setAccessible(true);
            preparedMixinsField = field;
        }
        List<IMixinInfo> mixins = (List<IMixinInfo>) field.get(mixinConfig);
        return mixins == null ? List.of() : new ArrayList<>(mixins);
    }

    public static byte[] getMixinBytes(IMixinInfo info) throws ReflectiveOperationException {
        Method method = mixinBytesMethod;
        if (method == null) {
            method = info.getClass().getDeclaredMethod("getClassBytes");
            method.setAccessible(true);
            mixinBytesMethod = method;
        }
        return (byte[]) method.invoke(info);
    }
}
