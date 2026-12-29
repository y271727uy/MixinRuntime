package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.mixin.CrossLayerMixinExtension;
import cn.ksmcbrigade.mr.policy.CrossLayerPolicy;
import cn.ksmcbrigade.mr.transformers.MixinProcessorTransformer;
import cn.ksmcbrigade.mr.transformers.ModLauncherClassTrackerTransformer;
import cn.ksmcbrigade.mr.transformers.TransformFailures;
import cn.ksmcbrigade.mr.transformers.compat.FastEventClassLoaderBridge;
import cn.ksmcbrigade.mr.transformers.compat.FastEventListenerFactoryTransformer;
import cn.ksmcbrigade.mr.transformers.debug.ModuleClassLoaderTransformer;
import cn.ksmcbrigade.mr.utils.InstUtils;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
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
    private static volatile CrossLayerPolicy crossLayerPolicy;
    private static final List<String> CALLBACK_CLASSES = List.of(
            "cn.ksmcbrigade.mr.transformers.TransformFailures",
            "cn.ksmcbrigade.mr.transformers.TransformFailures$Failure",
            "cn.ksmcbrigade.mr.policy.CrossLayerPolicy$Decision",
            "cn.ksmcbrigade.mr.policy.CrossLayerPolicy$BlockedEntry",
            "cn.ksmcbrigade.mr.transformers.compat.FastEventClassLoaderBridge");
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

    /**
     * Load everything the callbacks touch only on rare paths. A first load inside a parent
     * defineClass callback, or under Mixin's monitor, needs the GAME loader and the Mixin
     * pipeline while holding a lock that another thread in that pipeline can be waiting for.
     */
    private static void preloadCallbackClasses(ClassLoader gameLoader) throws ClassNotFoundException {
        for (String name : CALLBACK_CLASSES) Class.forName(name, true, gameLoader);
    }

    private static void installTransformers(Instrumentation inst) throws Exception {
        ClassLoader gameLoader = MixinUtils.class.getClassLoader();
        preloadCallbackClasses(gameLoader);
        CrossLayerPolicy policy = CrossLayerPolicy.loadDefault();
        policy.setOnFastEventApproved(() -> FastEventClassLoaderBridge.install(inst, gameLoader));

        IMixinTransformer mixinTransformer = Objects.requireNonNull(
                MixinAgentUtils.getTransformer(MixinAgentUtils.getFirstAgent()),
                "Active MixinTransformer unavailable");
        Object processorInstance = MixinProcessorUtils.getProcessor(mixinTransformer);
        ModuleClassLoaderTransformer parent = new ModuleClassLoaderTransformer(
                gameLoader, processorInstance,
                targetName -> hasApprovedMixinForTarget(processorInstance, policy, targetName));
        CrossLayerMixinExtension extension = new CrossLayerMixinExtension(parent::isParentTarget, policy);

        Class<?> processor = Class.forName("org.spongepowered.asm.mixin.transformer.MixinProcessor",
                false, ModLauncherClassTracker.class.getClassLoader());
        ClassFileTransformer[] transformers = {
                parent,
                new FastEventListenerFactoryTransformer(policy::isFastEventApproved),
                new ModLauncherClassTrackerTransformer(),
                new MixinProcessorTransformer()
        };
        int installed = 0;
        try {
            for (ClassFileTransformer transformer : transformers) {
                // Parent patches are made at initial definition only. HotSpot must
                // retain them when a later byte capture retransforms the target.
                inst.addTransformer(transformer, transformer != parent);
                installed++;
            }
            inst.retransformClasses(ModLauncherClassTracker.class, processor);
            if (mixinTransformer.getExtensions() instanceof Extensions extensions) {
                extensions.add(extension);
                if (!extensions.getActiveExtensions().contains(extension)) {
                    extensions.select(MixinEnvironment.getCurrentEnvironment());
                }
            }
            crossLayerPolicy = policy;
            parentTransformer = parent;
        } finally {
            if (parentTransformer == null) {
                while (installed > 0) inst.removeTransformer(transformers[--installed]);
            }
        }
    }

    private static boolean hasApprovedMixinForTarget(Object processor, CrossLayerPolicy policy, String targetName) {
        List<Object> configs = new ArrayList<>();
        synchronized (processor) {
            List<Object> active = MixinProcessorUtils.getConfigs(processor);
            if (active != null) configs.addAll(active);
            List<Object> pending = MixinProcessorUtils.getPendingConfigs(processor);
            if (pending != null) configs.addAll(pending);
        }

        boolean anyAllowed = false;
        for (Object config : configs) {
            List<IMixinInfo> infos;
            try {
                infos = MixinConfigUtils.getMixinsForTarget(config, targetName);
            } catch (ReflectiveOperationException e) {
                TransformFailures.record(targetName, e);
                continue;
            }
            for (IMixinInfo info : infos) {
                String mixinClass = info.getClassName();
                CrossLayerPolicy.Decision decision = policy.evaluate(info);
                if (decision.isAllowed()) {
                    anyAllowed = true;
                } else {
                    policy.recordBlocked(mixinClass, targetName, decision);
                }
            }
        }
        return anyAllowed;
    }

    public static void onModInitialized() {
        TransformFailures.report();
        CrossLayerPolicy policy = crossLayerPolicy;
        if (policy != null) {
            policy.enableImmediateLoggingAndReport();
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
            allowRuntimeConfig(config);

            // Prepared targets already reflect side, plugin and remapping decisions. Loading
            // every class in the global mixin set here also ran unrelated static initializers.
            applyTargets(config.getTargets());
        } finally {
            UPDATING.set(false);
            TransformFailures.report();
            CrossLayerPolicy policy = crossLayerPolicy;
            if (policy != null) policy.reportBlocked();
        }
    }

    public static void reapply(Class<?> mixinClass) {
        beginUpdate();
        try {
            CrossLayerPolicy policy = crossLayerPolicy;
            if (policy != null) {
                policy.allowRuntime(mixinClass.getName());
            }
            applyTargets(getMixinTargetsByASM(mixinClass));
        } finally {
            UPDATING.set(false);
            TransformFailures.report();
            CrossLayerPolicy policy = crossLayerPolicy;
            if (policy != null) policy.reportBlocked();
        }
    }

    private static void allowRuntimeConfig(IMixinConfig config) {
        CrossLayerPolicy policy = crossLayerPolicy;
        if (policy == null) return;
        try {
            for (IMixinInfo info : MixinConfigUtils.getPreparedMixins(config)) {
                policy.allowRuntime(info.getClassName());
            }
        } catch (ReflectiveOperationException e) {
            TransformFailures.record(config.getName(), e);
        }
    }

    private static void applyTargets(Collection<String> names) {
        Set<String> remaining = new HashSet<>();
        for (String name : names) remaining.add(name.replace('/', '.'));
        if (remaining.isEmpty()) return;

        Instrumentation inst = Objects.requireNonNull(MixinAgentUtils.getInst());
        List<Class<?>> loaded = new ArrayList<>();
        // Do not call Class.forName here. It can take another loader lock and run
        // the first-load transform immediately before a second application.
        for (Class<?> target : inst.getInitiatedClasses(MixinUtils.class.getClassLoader())) {
            if (remaining.remove(target.getName())) loaded.add(target);
            if (remaining.isEmpty()) break;
        }
        ModuleClassLoaderTransformer parent = parentTransformer;
        if (parent != null && !remaining.isEmpty()) {
            // A library may have defined the class before GAME ever requested it.
            for (Class<?> target : inst.getAllLoadedClasses()) {
                if (remaining.contains(target.getName()) && parent.owns(target)) {
                    remaining.remove(target.getName());
                    loaded.add(target);
                    if (remaining.isEmpty()) break;
                }
            }
            parent.addTargets(remaining);
        }
        for (Class<?> target : loaded) redefine(inst, target);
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
