package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.transformers.compat.FastEventListenerFactoryTransformer;
import cn.ksmcbrigade.mr.transformers.MixinProcessorTransformer;
import cn.ksmcbrigade.mr.transformers.ModLauncherClassTrackerTransformer;
import cn.ksmcbrigade.mr.transformers.debug.ModuleClassLoaderTransformer;
import cn.ksmcbrigade.mr.utils.InstUtils;
import cn.ksmcbrigade.mr.transformers.compat.FastEventClassLoaderBridge;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.modlauncher.ModLauncherClassTracker;

import java.lang.instrument.ClassDefinition;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.InvocationTargetException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class MixinUtils {
    private static volatile ModuleClassLoaderTransformer parentTransformer;
    private static final AtomicBoolean INSTALLING = new AtomicBoolean();
    private static final AtomicBoolean UPDATING = new AtomicBoolean();

    public static void fixClassLoader(Instrumentation inst) throws Exception {
        if (parentTransformer != null) return;
        if (!INSTALLING.compareAndSet(false, true)) {
            throw new IllegalStateException("Transformer installation already in progress");
        }
        try {
            if (parentTransformer == null) installTransformers(inst);
        } finally {
            INSTALLING.set(false);
        }
    }

    private static void installTransformers(Instrumentation inst) throws Exception {
        ClassLoader gameLoader = MixinUtils.class.getClassLoader();
        FastEventClassLoaderBridge.install(gameLoader);
        ModuleClassLoaderTransformer parent = new ModuleClassLoaderTransformer(gameLoader);
        Class<?> processor = Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor",
                false, ModLauncherClassTracker.class.getClassLoader());
        ClassFileTransformer[] transformers = {
                parent, new FastEventListenerFactoryTransformer(),
                new ModLauncherClassTrackerTransformer(), new MixinProcessorTransformer()
        };
        int installed = 0;
        try {
            for (ClassFileTransformer transformer : transformers) {
                inst.addTransformer(transformer, true);
                installed++;
            }
            inst.retransformClasses(ModLauncherClassTracker.class, processor);
            parentTransformer = parent;
        } finally {
            if (parentTransformer == null) {
                while (installed > 0) inst.removeTransformer(transformers[--installed]);
            }
        }
    }

    public static void registerTargets(Set<String> names) {
        ModuleClassLoaderTransformer parent = parentTransformer;
        if (parent != null) parent.addTargets(names);
    }

    public static Config toConfig(String configFile){return Config.create(configFile, MixinEnvironment.getCurrentEnvironment());}

    private static Object beginUpdate() {
        Object processor = MixinProcessorUtils.getProcessor(MixinAgentUtils.getFirstAgent());
        if (Thread.holdsLock(processor)) {
            throw new IllegalStateException("Cannot update mixins from a Mixin processor callback");
        }
        // Waiting here can deadlock a caller that already holds a class-loading lock.
        if (!UPDATING.compareAndSet(false, true)) {
            throw new IllegalStateException("A runtime mixin update is already in progress");
        }
        return processor;
    }

    public static void getMixins(String configFile) throws InvocationTargetException, NoSuchMethodException, IllegalAccessException {
        Object processor = beginUpdate();
        try {
            IMixinTransformer transformer = MixinTransformerUtils.getTransformer();
            IMixinConfig config = Objects.requireNonNull(toConfig(configFile), configFile).getConfig();
            if (!MixinProcessorUtils.containsConfig(processor, config)) {
                MixinConfigUtils.onSelect(config);
                MixinConfigUtils.prepare(config, transformer);
                MixinConfigUtils.postInitialise(config, transformer.getExtensions());
                MixinProcessorUtils.addIntoProcessor(processor, config);
            }

            // Prepared targets already reflect side, plugin and remapping decisions. Loading
            // every class in the global mixin set here also ran unrelated static initializers.
            Set<String> targets = Set.copyOf(config.getTargets());
            registerTargets(targets);
            if (targets.isEmpty()) return;
            Instrumentation inst = Objects.requireNonNull(MixinAgentUtils.getInst());
            for (Class<?> target : inst.getInitiatedClasses(MixinUtils.class.getClassLoader())) {
                if (targets.contains(target.getName())) {
                    redefine(inst, target);
                }
            }
        } finally {
            UPDATING.set(false);
        }
    }

    public static void reapply(Class<?> mixinClass) {
        beginUpdate();
        try {
            Instrumentation inst = Objects.requireNonNull(MixinAgentUtils.getInst());
            for (Class<?> target : getTargetClasses(mixinClass)) {
                redefine(inst, target);
            }
        } finally {
            UPDATING.set(false);
        }
    }

    private static void redefine(Instrumentation inst, Class<?> target) {
        try {
            inst.redefineClasses(new ClassDefinition(target, MixinTransformerUtils.transform(target)));
        } catch (ClassNotFoundException | UnmodifiableClassException | UnsupportedOperationException e) {
            Constants.LOGGER.error("Failed to redefine class {}", target, e);
        }
    }

    public static List<Class<?>> getTargetClasses(Class<?> mixinClass) {
        ArrayList<Class<?>> classes = new ArrayList<>();
        for (String string : getMixinTargetsByASM(mixinClass)) {
            try {
                classes.add(Class.forName(string.replace('/', '.'), false, mixinClass.getClassLoader()));
            }
            catch (Throwable e){
                Constants.LOGGER.error(" Can't get the target class for the mixin class {} : {}", mixinClass, string,e);
            }
        }
        return classes;
    }

    public static List<String> getMixinTargetsByASM(Class<?> mixinClass) {
        List<String> targets = new ArrayList<>();

        try {
            ClassReader reader = new ClassReader(InstUtils.getClassBytes(Objects.requireNonNull(MixinAgentUtils.getInst()),mixinClass));
            ClassNode classNode = new ClassNode();
            reader.accept(classNode, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            if (classNode.invisibleAnnotations != null) {
                for (AnnotationNode annotation : classNode.invisibleAnnotations) {
                    if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) {
                        if (annotation.values != null) {
                            for (int i = 0; i < annotation.values.size(); i += 2) {
                                String key = (String) annotation.values.get(i);
                                Object value = annotation.values.get(i + 1);

                                if ("value".equals(key)) {
                                    List<?> typeArray = (List<?>) value;
                                    for (Object typeObj : typeArray) {
                                        if(typeObj instanceof Type type){
                                            targets.add(type.getClassName());
                                        }
                                    }
                                } else if ("targets".equals(key)) {
                                    List<?> stringArray = (List<?>) value;
                                    for (Object strObj : stringArray) {
                                        if(strObj instanceof String s){
                                            targets.add(s);
                                        }
                                        if(strObj instanceof Type type){
                                            targets.add(type.getClassName());
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        catch (Throwable e){
            e.printStackTrace();
        }

        return targets;
    }

}
