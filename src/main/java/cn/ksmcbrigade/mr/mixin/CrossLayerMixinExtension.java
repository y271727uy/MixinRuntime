package cn.ksmcbrigade.mr.mixin;

import cn.ksmcbrigade.mr.policy.CrossLayerPolicy;
import cn.ksmcbrigade.mr.transformers.TransformFailures;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;
import org.spongepowered.asm.mixin.transformer.ext.ITargetClassContext;
import org.objectweb.asm.tree.ClassNode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.SortedSet;
import java.util.function.Predicate;

/**
 * Second-stage gate for parent-layer targets: once a parent-layer class enters Mixin,
 * strips any MixinInfo targeting it that is not approved by {@link CrossLayerPolicy}.
 * Classes owned by the GAME loader are ignored with zero overhead.
 */
public final class CrossLayerMixinExtension implements IExtension {
    private final Predicate<String> isParentTarget;
    private final CrossLayerPolicy policy;
    private final Field mixinsField;
    private final Method getClassBytesMethod;

    public CrossLayerMixinExtension(Predicate<String> isParentTarget, CrossLayerPolicy policy)
            throws ReflectiveOperationException {
        this.isParentTarget = isParentTarget;
        this.policy = policy;
        ClassLoader mixinLoader = ITargetClassContext.class.getClassLoader();
        Class<?> targetContextClass = Class.forName(
                "org.spongepowered.asm.mixin.transformer.TargetClassContext", false, mixinLoader);
        this.mixinsField = targetContextClass.getDeclaredField("mixins");
        this.mixinsField.setAccessible(true);
        Class<?> mixinInfoClass = Class.forName(
                "org.spongepowered.asm.mixin.transformer.MixinInfo", false, mixinLoader);
        this.getClassBytesMethod = mixinInfoClass.getDeclaredMethod("getClassBytes");
        this.getClassBytesMethod.setAccessible(true);
    }

    @Override
    public boolean checkActive(MixinEnvironment environment) {
        return true;
    }

    @Override
    public void preApply(ITargetClassContext context) {
        ClassInfo classInfo = context.getClassInfo();
        if (classInfo == null) return;
        String targetName = classInfo.getName().replace('/', '.');
        if (!isParentTarget.test(targetName)) return;

        try {
            @SuppressWarnings("unchecked")
            SortedSet<IMixinInfo> mixins = (SortedSet<IMixinInfo>) mixinsField.get(context);
            if (mixins == null || mixins.isEmpty()) return;

            Iterator<IMixinInfo> iterator = mixins.iterator();
            while (iterator.hasNext()) {
                IMixinInfo info = iterator.next();
                String mixinClass = info.getClassName();
                CrossLayerPolicy.Decision decision = policy.evaluate(mixinClass, () -> readBytes(info, mixinClass));
                if (!decision.isAllowed()) {
                    iterator.remove();
                    policy.recordBlocked(mixinClass, targetName, decision);
                }
            }
        } catch (ReflectiveOperationException e) {
            TransformFailures.record(targetName, e);
        }
    }

    private byte[] readBytes(IMixinInfo info, String mixinClass) {
        try {
            return (byte[]) getClassBytesMethod.invoke(info);
        } catch (ReflectiveOperationException e) {
            TransformFailures.record(mixinClass, e);
            return null;
        }
    }

    @Override
    public void postApply(ITargetClassContext context) {
    }

    @Override
    public void export(MixinEnvironment env, String name, boolean force, ClassNode classNode) {
    }
}
