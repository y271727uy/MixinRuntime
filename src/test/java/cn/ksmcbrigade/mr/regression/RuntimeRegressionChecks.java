package cn.ksmcbrigade.mr.regression;

import cn.ksmcbrigade.mr.transformers.ModLauncherClassTrackerTransformer;
import cn.ksmcbrigade.mr.transformers.util.ClassByteGetter;
import cn.ksmcbrigade.mr.utils.InstUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinProcessorUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinTransformerUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinUtils;
import cpw.mods.modlauncher.api.ITransformerActivity;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.IClassProcessor;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.IClassTracker;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Standalone regression checks: no game, account, world, or external test library. */
public final class RuntimeRegressionChecks {
    private static int passed;

    public static void main(String[] args) throws Exception {
        check("capture success and bytecode ownership", RuntimeRegressionChecks::captureSuccess);
        check("missing callback fails and cleans up", RuntimeRegressionChecks::missingCallback);
        check("retransform failure cleans up", RuntimeRegressionChecks::failedRetransform);
        check("unmodifiable target does not install a transformer", RuntimeRegressionChecks::unmodifiableTarget);
        check("capture callback is observe-only and class-specific", RuntimeRegressionChecks::observeOnly);
        check("real JVM bytecode capture", RuntimeRegressionChecks::nativeCapture);
        check("class tracker verifies and preserves guards across threads", RuntimeRegressionChecks::classTracker);
        check("config queues stay independent and registration is idempotent", RuntimeRegressionChecks::configQueues);
        check("direct transform actually applies once and normalizes names", RuntimeRegressionChecks::directTransform);
        check("target discovery does not initialize classes", RuntimeRegressionChecks::targetDiscovery);
        check("failed config preparation cannot report success on retry", RuntimeRegressionChecks::configPreparationFailure);
        System.out.println("PASS: " + passed + " runtime regression checks");
    }

    private static void captureSuccess() throws Exception {
        InstrumentationStub stub = new InstrumentationStub();
        byte[] result = InstUtils.getClassBytes(stub.proxy(), NativeTarget.class);
        require(result != stub.bytes && java.util.Arrays.equals(result, stub.bytes), "Captured bytes must be owned by the reader");
        require(stub.added == 1 && stub.removed == 1, "Temporary transformer was not balanced");
    }

    private static void missingCallback() throws Exception {
        InstrumentationStub stub = new InstrumentationStub();
        stub.deliver = false;
        expect(IllegalStateException.class, () -> InstUtils.getClassBytes(stub.proxy(), NativeTarget.class));
        require(stub.removed == 1, "Missing callback leaked the temporary transformer");
    }

    private static void failedRetransform() throws Exception {
        InstrumentationStub stub = new InstrumentationStub();
        stub.fail = true;
        expect(UnmodifiableClassException.class, () -> InstUtils.getClassBytes(stub.proxy(), NativeTarget.class));
        require(stub.removed == 1, "Failed retransformation leaked the temporary transformer");
    }

    private static void unmodifiableTarget() throws Exception {
        InstrumentationStub stub = new InstrumentationStub();
        stub.modifiable = false;
        expect(UnmodifiableClassException.class, () -> InstUtils.getClassBytes(stub.proxy(), NativeTarget.class));
        require(stub.added == 0, "Unmodifiable classes must be rejected before registering a transformer");
    }

    private static void observeOnly() throws Exception {
        ClassByteGetter getter = new ClassByteGetter(NativeTarget.class);
        byte[] bytes = {1, 2, 3};
        require(getter.transform(null, null, String.class, null, bytes) == null, "Observer changed another class");
        require(getter.bytes == ClassByteGetter.WAITING_BYTES, "Observer captured the wrong class");
        require(getter.transform(null, null, NativeTarget.class, null, bytes) == null, "Observer modified the transformation chain");
        bytes[0] = 9;
        require(getter.bytes[0] == 1, "Captured bytecode aliases a mutable callback buffer");
    }

    private static void nativeCapture() throws Exception {
        Object attached = System.getProperties().get("inst");
        require(attached instanceof Instrumentation, "Run this check with the embedded -javaagent");
        Instrumentation inst = (Instrumentation) attached;
        byte[] bytes = InstUtils.getClassBytes(inst, NativeTarget.class);
        require(new ClassReader(bytes).getClassName().equals(Type.getInternalName(NativeTarget.class)), "Wrong native capture");
        require(NativeTarget.value() == 7, "Capturing bytecode changed target behavior");
    }

    private static void classTracker() throws Exception {
        String name = "org.spongepowered.asm.service.modlauncher.ModLauncherClassTracker";
        byte[] input;
        try (InputStream stream = RuntimeRegressionChecks.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            require(stream != null, "Real class tracker bytecode is missing");
            input = stream.readAllBytes();
        }
        ModLauncherClassTrackerTransformer transformer = new ModLauncherClassTrackerTransformer();
        require(transformer.transform(null, "example/OtherClass", null, null, input) == null, "Unrelated class was patched");
        byte[] output = transformer.transform(null, name.replace('.', '/'), null, null, input);
        require(transformer.wasTransformed(), "Tracker patch did not match");
        Class<?> patched = new BytecodeLoader().define(name, output);
        Object instance = patched.getDeclaredConstructor().newInstance();
        IClassTracker tracker = (IClassTracker) instance;
        IClassProcessor processor = (IClassProcessor) instance;
        processor.processClass(null, new ClassNode(), Type.getType(NativeTarget.class), ITransformerActivity.CLASSLOADING_REASON);
        String target = NativeTarget.class.getName();
        require(tracker.isClassLoaded(target), "Normal loaded-class detection was disabled");
        String key = ModLauncherClassTrackerTransformer.PREPARING_THREAD_KEY;
        Object previous = System.getProperties().put(key, Thread.currentThread());
        try {
            require(!tracker.isClassLoaded(target), "Runtime preparation did not allow a loaded target");
            try (var executor = Executors.newSingleThreadExecutor()) {
                require(executor.submit(() -> tracker.isClassLoaded(target)).get(5, TimeUnit.SECONDS),
                        "Runtime preparation escaped to another thread");
            }
            tracker.registerInvalidClass("example.InvalidMixin");
            expect(NoClassDefFoundError.class, () -> processor.handlesClass(Type.getObjectType("example/InvalidMixin"), false,
                    ITransformerActivity.CLASSLOADING_REASON));
        } finally {
            if (previous == null) System.getProperties().remove(key);
            else System.getProperties().put(key, previous);
        }
        require(tracker.isClassLoaded(target), "Loaded-class detection was not restored");
    }

    private static void configQueues() {
        FakeProcessor processor = new FakeProcessor();
        IMixinConfig first = config("first");
        IMixinConfig second = config("second");
        List<Object> activeIdentity = processor.configs;
        List<Object> pendingIdentity = processor.pendingConfigs;
        MixinProcessorUtils.addIntoProcessor(processor, first);
        MixinProcessorUtils.addIntoProcessor(processor, second);
        MixinProcessorUtils.addIntoProcessor(processor, second);
        require(processor.configs.size() == 2, "Duplicate runtime config registration");
        require(processor.pendingConfigs.isEmpty(), "Active configs leaked into the pending queue");
        MixinProcessorUtils.setPendingConfigs(processor, processor.configs);
        processor.pendingConfigs.clear();
        require(processor.configs.size() == 2, "Clearing pending configs erased active configs");
        MixinProcessorUtils.setConfigs(processor, processor.configs);
        require(processor.configs == activeIdentity && processor.pendingConfigs == pendingIdentity,
                "Native config list identity was replaced");
        require(processor.configs.size() == 2, "Setting the list to itself erased configs");
    }

    private static IMixinConfig config(String name) {
        return (IMixinConfig) Proxy.newProxyInstance(RuntimeRegressionChecks.class.getClassLoader(),
                new Class<?>[]{IMixinConfig.class, Comparable.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "toString" -> name;
                    case "compareTo" -> name.compareTo(((IMixinConfig) args[0]).getName());
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static void directTransform() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        byte[] expected = {4, 5, 6};
        IMixinTransformer transformer = (IMixinTransformer) Proxy.newProxyInstance(RuntimeRegressionChecks.class.getClassLoader(),
                new Class<?>[]{IMixinTransformer.class}, (proxy, method, args) -> {
                    require(method.getName().equals("transformClassBytes"), "Direct transform bypassed the Mixin transformer");
                    require("example.Target".equals(args[0]) && "example.Target".equals(args[1]), "Wrong class name format");
                    calls.incrementAndGet();
                    return expected;
                });
        byte[] result = MixinTransformerUtils.transformClassBytesDirect(transformer, "example/Target", new byte[]{0});
        require(result == expected && calls.get() == 1, "Direct transform did not apply exactly once");
        byte[] unchanged = {8};
        require(MixinTransformerUtils.transformClassBytesDirect(transformer, "unused", null, unchanged) == unchanged,
                "Null transformed names must pass through");
        require(calls.get() == 1, "Pass-through unexpectedly called Mixin");
    }

    private static void targetDiscovery() throws Exception {
        String key = "mixinruntime.test.targetInitialized";
        require(System.getProperty(key) == null, "Target was initialized before the check");
        String mixinName = "example.DiscoveryMixin";
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, mixinName.replace('.', '/'), null, "java/lang/Object", null);
        AnnotationVisitor annotation = writer.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false);
        AnnotationVisitor values = annotation.visitArray("value");
        values.visit(null, Type.getType(NeverInitializedTarget.class));
        values.visitEnd();
        AnnotationVisitor strings = annotation.visitArray("targets");
        strings.visit(null, "example.NotLoaded");
        strings.visitEnd();
        annotation.visitEnd();
        writer.visitEnd();
        byte[] bytes = writer.toByteArray();
        Class<?> mixin = new BytecodeLoader(mixinName.replace('.', '/') + ".class", bytes).define(mixinName, bytes);
        Instrumentation previous = MixinAgentUtils.getInst();
        InstrumentationStub stub = new InstrumentationStub();
        stub.loaded = new Class<?>[]{NeverInitializedTarget.class};
        Object previousLoader = System.getProperties().remove("transforming_class_loader");
        MixinAgentUtils.setInst(stub.proxy());
        try {
            List<Class<?>> targets = MixinUtils.getTargetClasses(mixin);
            require(targets.equals(List.of(NeverInitializedTarget.class)), "Discovery loaded or selected the wrong targets");
            require(System.getProperty(key) == null, "Discovery ran the target class initializer");
            require(stub.added == 0, "Reading a mixin annotation entered Instrumentation");
        } finally {
            MixinAgentUtils.setInst(previous);
            if (previousLoader != null) System.getProperties().put("transforming_class_loader", previousLoader);
        }
    }

    private static void configPreparationFailure() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        String name = "example/BrokenRuntimeConfig";
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object",
                new String[]{Type.getInternalName(IMixinConfig.class)});
        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        MethodVisitor onSelect = writer.visitMethod(Opcodes.ACC_PUBLIC, "onSelect", "()V", null, null);
        onSelect.visitCode();
        onSelect.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException");
        onSelect.visitInsn(Opcodes.DUP);
        onSelect.visitLdcInsn("simulated plugin initialization failure");
        onSelect.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "(Ljava/lang/String;)V", false);
        onSelect.visitInsn(Opcodes.ATHROW);
        onSelect.visitMaxs(3, 1);
        onSelect.visitEnd();
        writer.visitEnd();
        IMixinConfig config = (IMixinConfig) new BytecodeLoader().define(name.replace('/', '.'), writer.toByteArray())
                .getDeclaredConstructor().newInstance();
        FakeProcessor processor = new FakeProcessor();
        IMixinTransformer transformer = (IMixinTransformer) Proxy.newProxyInstance(RuntimeRegressionChecks.class.getClassLoader(),
                new Class<?>[]{IMixinTransformer.class}, (proxy, method, args) -> { throw new AssertionError("Unexpected transform"); });
        expect(java.lang.reflect.InvocationTargetException.class,
                () -> MixinProcessorUtils.prepareConfig(processor, config, transformer));
        expect(IllegalStateException.class,
                () -> MixinProcessorUtils.prepareConfig(processor, config, transformer));
        require(processor.configs.isEmpty() && processor.pendingConfigs.isEmpty(), "Failed configuration entered the active registry");
        require(System.getProperties().get(ModLauncherClassTrackerTransformer.PREPARING_THREAD_KEY) == null,
                "Failed configuration leaked its temporary thread marker");
    }

    private static void check(String name, CheckedRunnable action) throws Exception {
        action.run();
        passed++;
        System.out.println("PASS: " + name);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expect(Class<? extends Throwable> expected, CheckedRunnable action) throws Exception {
        try {
            action.run();
        } catch (Throwable error) {
            if (expected.isInstance(error)) return;
            throw new AssertionError("Expected " + expected.getSimpleName() + ", got " + error, error);
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }

    @FunctionalInterface
    private interface CheckedRunnable { void run() throws Exception; }

    private static final class InstrumentationStub implements InvocationHandler {
        ClassFileTransformer transformer;
        byte[] bytes = {1, 2, 3};
        Class<?>[] loaded = new Class<?>[0];
        boolean deliver = true;
        boolean fail;
        boolean modifiable = true;
        int added;
        int removed;

        Instrumentation proxy() {
            return (Instrumentation) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Instrumentation.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Exception {
            return switch (method.getName()) {
                case "isRetransformClassesSupported", "isRedefineClassesSupported" -> true;
                case "isModifiableClass" -> modifiable;
                case "addTransformer" -> { transformer = (ClassFileTransformer) args[0]; added++; yield null; }
                case "removeTransformer" -> { require(args[0] == transformer, "Removed the wrong transformer"); removed++; yield true; }
                case "retransformClasses" -> {
                    if (fail) throw new UnmodifiableClassException("simulated failure");
                    if (deliver) transformer.transform(null, null, ((Class<?>[]) args[0])[0], null, bytes);
                    yield null;
                }
                case "getAllLoadedClasses", "getInitiatedClasses" -> loaded;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static final class FakeProcessor {
        private final List<Object> configs = new ArrayList<>();
        private final List<Object> pendingConfigs = new ArrayList<>();
        @SuppressWarnings("unused")
        private int prepareConfigs(org.spongepowered.asm.mixin.MixinEnvironment environment,
                                   org.spongepowered.asm.mixin.transformer.ext.Extensions extensions) {
            throw new AssertionError("A failed plugin must not reach native config preparation");
        }
    }

    private static final class BytecodeLoader extends ClassLoader {
        private final String resource;
        private final byte[] bytes;
        BytecodeLoader() { this(null, null); }
        BytecodeLoader(String resource, byte[] bytes) {
            super(RuntimeRegressionChecks.class.getClassLoader());
            this.resource = resource;
            this.bytes = bytes;
        }
        Class<?> define(String name, byte[] bytes) { return defineClass(name, bytes, 0, bytes.length); }
        @Override public InputStream getResourceAsStream(String name) {
            return name.equals(resource) ? new ByteArrayInputStream(bytes) : super.getResourceAsStream(name);
        }
    }

    public static final class NativeTarget { public static int value() { return 7; } }
    public static final class NeverInitializedTarget {
        static { System.setProperty("mixinruntime.test.targetInitialized", "true"); }
    }
}
