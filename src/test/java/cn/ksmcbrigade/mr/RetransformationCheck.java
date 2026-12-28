package cn.ksmcbrigade.mr;

import cn.ksmcbrigade.mr.policy.CrossLayerPolicy;
import cn.ksmcbrigade.mr.transformers.compat.FastEventListenerFactoryTransformer;
import cn.ksmcbrigade.mr.transformers.debug.ModuleClassLoaderTransformer;
import cn.ksmcbrigade.mr.transformers.util.ClassByteGetter;
import cn.ksmcbrigade.mr.utils.InstUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cpw.mods.cl.ModuleClassLoader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.Proxy;
import java.lang.module.Configuration;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Run with gradlew checkRetransformation. The outer task also bounds native JVM stalls. */
public final class RetransformationCheck {
    private static final class Target {}

    public static void main(String[] args) throws Exception {
        checkSuppressedCallback();
        assert "premain".equals(System.getProperty("mixinruntime.agent.mode"));
        String hotSwap = System.getProperty("mixin.hotSwap");
        System.setProperty("mixinruntime.debug", "true");
        MixinAgentUtils.setSystemConfigs();
        assert java.util.Objects.equals(hotSwap, System.getProperty("mixin.hotSwap"));
        checkConcurrentCapture(MixinAgentUtils.findInstrumentation());
        checkCrossLayerPolicy();
        checkParentForwarding();
        checkParallelDefinitions(MixinAgentUtils.findInstrumentation());
    }

    private static byte[] annotatedMixinBytes(String internalName, boolean invisibleCrossLayer, boolean visibleCrossLayer) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        if (invisibleCrossLayer) {
            writer.visitAnnotation(CrossLayerPolicy.CROSS_LAYER_DESC, false).visitEnd();
        }
        if (visibleCrossLayer) {
            writer.visitAnnotation(CrossLayerPolicy.CROSS_LAYER_DESC, true).visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void checkCrossLayerPolicy() throws Exception {
        Path tempDir = Files.createTempDirectory("mixinruntime-policy-");
        try {
            Path configFile = tempDir.resolve("mixinruntime").resolve("whitelist.json");
            CrossLayerPolicy emptyPolicy = CrossLayerPolicy.load(configFile);
            assert Files.isRegularFile(configFile) : "Default whitelist.json was not created";
            assert emptyPolicy.getAllowList().isEmpty();
            assert emptyPolicy.getDenyList().isEmpty();
            assert !emptyPolicy.isFastEventApproved();

            byte[] annotated = annotatedMixinBytes("example/AnnotatedMixin", true, false);
            byte[] wrongRetention = annotatedMixinBytes("example/VisibleOnlyMixin", false, true);
            byte[] plain = annotatedMixinBytes("example/PlainMixin", false, false);

            assert CrossLayerPolicy.scanCrossLayerAnnotation(annotated);
            assert !CrossLayerPolicy.scanCrossLayerAnnotation(wrongRetention);
            assert !CrossLayerPolicy.scanCrossLayerAnnotation(plain);

            Files.writeString(configFile, """
                    {
                      "allow": [
                        "zank.mods.fast_event.mixin.MixinASMEventHandler",
                        "example.BothAllowAndDenyMixin",
                        "example.ConfigAllowedMixin"
                      ],
                      "deny": [
                        "example.BothAllowAndDenyMixin",
                        "example.DeniedAnnotatedMixin"
                      ]
                    }
                    """, StandardCharsets.UTF_8);

            CrossLayerPolicy policy = CrossLayerPolicy.load(configFile);
            AtomicInteger fastEventCallbacks = new AtomicInteger();
            policy.setOnFastEventApproved(fastEventCallbacks::incrementAndGet);
            assert policy.isFastEventApproved();
            assert fastEventCallbacks.get() == 1;

            // Precedence: deny > allow > @CrossLayer > default deny
            assert policy.evaluate("example.BothAllowAndDenyMixin", () -> annotated)
                    == CrossLayerPolicy.Decision.DENIED_BY_CONFIG;
            assert policy.evaluate("example.DeniedAnnotatedMixin", () -> annotated)
                    == CrossLayerPolicy.Decision.DENIED_BY_CONFIG;
            assert policy.evaluate("example.ConfigAllowedMixin", () -> plain)
                    == CrossLayerPolicy.Decision.ALLOWED_BY_CONFIG;
            assert policy.evaluate("example.AnnotatedMixin", () -> annotated)
                    == CrossLayerPolicy.Decision.ALLOWED_BY_ANNOTATION;
            assert policy.evaluate("example.VisibleOnlyMixin", () -> wrongRetention)
                    == CrossLayerPolicy.Decision.DENIED_BY_DEFAULT;
            assert policy.evaluate("example.PlainMixin", () -> plain)
                    == CrossLayerPolicy.Decision.DENIED_BY_DEFAULT;

            // Runtime API explicit allow overrides startup default-deny
            policy.allowRuntime("example.PlainMixin");
            assert policy.evaluate("example.PlainMixin", () -> plain)
                    == CrossLayerPolicy.Decision.RUNTIME_API;

            // FastEventListenerFactoryTransformer respects enabled flag
            FastEventListenerFactoryTransformer disabledFastEvent = new FastEventListenerFactoryTransformer(() -> false);
            assert disabledFastEvent.transform(null, "zank/mods/fast_event/EventListenerFactory$Constants",
                    null, null, new byte[]{1, 2, 3}) == null;

            // Gate 1: ModuleClassLoaderTransformer skips disallowed parent targets without entering GAME transformer
            ModuleClassLoader parent = new ModuleClassLoader("policy-parent", Configuration.empty(), List.of()) {
                @Override
                public InputStream getResourceAsStream(String name) {
                    return new ByteArrayInputStream(new byte[]{1});
                }
            };
            LoaderProbe probe = new LoaderProbe(parent);
            Object processor = new Object();
            ModuleClassLoaderTransformer gated = new ModuleClassLoaderTransformer(
                    probe, processor, "example.AllowedTarget"::equals);
            assert gated.isParentTarget("example.AllowedTarget");
            assert !gated.isParentTarget("other.GameTarget");
            gated.addTargets(Set.of("example.AllowedTarget", "example.BlockedTarget"));
            assert probe.calls == 1 : "Blocked target unexpectedly entered ModLauncher";
            assert gated.transform(parent, "example/BlockedTarget", null, null, new byte[]{1}) == null;
            assert gated.transform(parent, "example/AllowedTarget", null, null, new byte[]{1})[0] == 42;
        } finally {
            Files.deleteIfExists(tempDir.resolve("mixinruntime").resolve("whitelist.json"));
            Files.deleteIfExists(tempDir.resolve("mixinruntime"));
            Files.deleteIfExists(tempDir);
        }
    }

    private static class LoaderProbe extends ModuleClassLoader {
        int calls;
        final CountDownLatch preparing = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);

        @SuppressWarnings("unchecked")
        LoaderProbe(ModuleClassLoader parent) throws Exception {
            super("game", Configuration.empty(), List.of());
            var field = ModuleClassLoader.class.getDeclaredField("parentLoaders");
            field.setAccessible(true);
            ((Map<String, ClassLoader>) field.get(this)).put("example", parent);
        }

        @Override
        public synchronized byte[] maybeTransformClassBytes(byte[] bytes, String name, String reason) {
            calls++;
            assert name.startsWith("example.");
            assert reason.equals("classloading");
            if (name.startsWith("example.Concurrent")) {
                return classBytes(name, Integer.parseInt(name.substring("example.Concurrent".length())));
            }
            if (name.equals("example.Early")) {
                preparing.countDown();
                try {
                    if (!resume.await(5, TimeUnit.SECONDS)) throw new AssertionError("Preparation stalled");
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }
            return new byte[]{42};
        }
    }

    private static byte[] classBytes(String name, int value) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "value", "()I", null, null);
        method.visitCode();
        method.visitLdcInsn(value);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static final class ParallelParent extends ModuleClassLoader {
        static { registerAsParallelCapable(); }

        ParallelParent() {
            super("parallel-parent", Configuration.empty(), List.of());
        }

        @Override
        public InputStream getResourceAsStream(String resource) {
            String name = resource.substring(0, resource.length() - ".class".length()).replace('/', '.');
            return new ByteArrayInputStream(classBytes(name, -1));
        }

        Class<?> define(String name) {
            byte[] original = classBytes(name, -1);
            synchronized (getClassLoadingLock(name)) {
                return defineClass(name, original, 0, original.length);
            }
        }
    }

    private static void checkParallelDefinitions(Instrumentation inst) throws Exception {
        ParallelParent parent = new ParallelParent();
        LoaderProbe game = new LoaderProbe(parent);
        Object processor = new Object();
        ModuleClassLoaderTransformer transformer = new ModuleClassLoaderTransformer(game, processor);
        Set<String> names = new HashSet<>();
        for (int i = 0; i < 200; i++) names.add("example.Concurrent" + i);
        synchronized (processor) {
            transformer.addTargets(names);
        }
        transformer.transform(game, "game/First", null, null, new byte[0]);
        assert game.calls == names.size();

        ExecutorService workers = Executors.newFixedThreadPool(4);
        CyclicBarrier start = new CyclicBarrier(4);
        inst.addTransformer(transformer, false);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                int first = i;
                results.add(workers.submit(() -> {
                    start.await();
                    int passed = 0;
                    for (int index = first; index < 200; index += 4) {
                        Class<?> type = parent.define("example.Concurrent" + index);
                        var value = type.getMethod("value");
                        if ((int) value.invoke(null) != index) continue;
                        if (index == first) {
                            InstUtils.getClassBytes(inst, type);
                            assert (int) value.invoke(null) == index : "Capture reverted " + type;
                        }
                        passed++;
                    }
                    return passed;
                }));
            }
            int passed = 0;
            for (Future<Integer> result : results) passed += result.get(10, TimeUnit.SECONDS);
            System.out.printf("Parallel parent definitions: %d/200 patched (4 threads)%n", passed);
            assert passed == 200;
            assert game.calls == 200 : "Parent definition re-entered the GAME transformer";
        } finally {
            inst.removeTransformer(transformer);
            workers.shutdownNow();
        }
    }

    private static void checkParentForwarding() throws Exception {
        ModuleClassLoader parent = new ModuleClassLoader("parent", Configuration.empty(), List.of()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                return new ByteArrayInputStream(new byte[]{1});
            }
        };
        LoaderProbe probe = new LoaderProbe(parent);
        Object processor = new Object();
        ModuleClassLoaderTransformer transformer = new ModuleClassLoaderTransformer(probe, processor);
        byte[] original = {1};
        synchronized (processor) {
            transformer.addTargets(Set.of("example.Target", "example.Another"));
            transformer.transform(probe, "game/Nested", null, null, original);
            assert probe.calls == 0;
        }
        transformer.transform(probe, "game/First", null, null, original);
        assert probe.calls == 2;
        assert transformer.transform(parent, "other/Class", null, null, original) == null;
        assert transformer.transform(parent, "example/Target", Target.class, null, original) == null;
        assert transformer.transform(null, "example/Target", null, null, original) == null;
        // Simulate a Mixin thread holding the pipeline monitor while both parent
        // loaders need their transformed bytes. Neither callback may re-enter it.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            synchronized (probe) {
                List<Future<byte[]>> work = new ArrayList<>();
                for (String name : List.of("example/Target", "example/Another")) {
                    work.add(pool.submit(() -> transformer.transform(parent, name, null, null, original)));
                }
                for (Future<byte[]> result : work) assert result.get(3, TimeUnit.SECONDS)[0] == 42;
            }
            assert probe.calls == 2;
            Future<?> prepare = pool.submit(() -> transformer.addTargets(Set.of("example.Early")));
            assert probe.preparing.await(3, TimeUnit.SECONDS);
            Future<byte[]> early = pool.submit(() ->
                    transformer.transform(parent, "example/Early", null, null, original));
            assert early.get(3, TimeUnit.SECONDS) == null;
            probe.resume.countDown();
            prepare.get(3, TimeUnit.SECONDS);
            assert transformer.transform(parent, "example/Early", null, null, original) == null;
            transformer.addTargets(Set.of("example.Modified"));
            assert transformer.transform(parent, "example/Modified", null, null, new byte[]{2}) == null;
        } finally {
            probe.resume.countDown();
            pool.shutdownNow();
        }
    }

    private static void checkSuppressedCallback() throws Exception {
        List<ClassFileTransformer> installed = new ArrayList<>();
        Instrumentation stub = (Instrumentation) Proxy.newProxyInstance(
                Instrumentation.class.getClassLoader(), new Class<?>[]{Instrumentation.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "addTransformer" -> installed.add((ClassFileTransformer) args[0]);
                    case "removeTransformer" -> installed.remove(args[0]);
                    case "retransformClasses" -> {
                        assert installed.size() == 1;
                        if (((Class<?>[]) args[0])[0] == int.class) {
                            throw new UnmodifiableClassException();
                        }
                        try {
                            InstUtils.getClassBytes((Instrumentation) proxy, Target.class);
                            throw new AssertionError("Recursive capture was allowed");
                        } catch (IllegalStateException expected) {
                            assert expected.getMessage().contains("Recursive");
                        }
                        yield null;
                    }
                    default -> throw new AssertionError(method);
                });
        try {
            InstUtils.getClassBytes(stub, Target.class);
            throw new AssertionError("Missing callback was ignored");
        } catch (IllegalStateException expected) {
            assert expected.getMessage().contains(Target.class.getName());
        }
        assert installed.isEmpty();
        try {
            InstUtils.getClassBytes(stub, int.class);
            throw new AssertionError("Retransformation error was ignored");
        } catch (UnmodifiableClassException expected) {
            assert installed.isEmpty();
        }
    }

    private static void checkConcurrentCapture(Instrumentation inst) throws Exception {
        ClassByteGetter observer = new ClassByteGetter(Target.class);
        inst.addTransformer(observer, true);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CyclicBarrier start = new CyclicBarrier(4);
            List<Future<?>> work = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                work.add(pool.submit(() -> {
                    start.await();
                    for (int run = 0; run < 25; run++) {
                        byte[] bytes = InstUtils.getClassBytes(inst, Target.class);
                        assert ByteBuffer.wrap(bytes).getInt() == 0xCAFEBABE;
                    }
                    return null;
                }));
            }
            for (Future<?> task : work) task.get(15, TimeUnit.SECONDS);
            assert observer.bytes == ClassByteGetter.WAITING_BYTES : "Captured another thread's bytes";
        } finally {
            inst.removeTransformer(observer);
            pool.shutdownNow();
        }
    }
}
