package cn.ksmcbrigade.mr;

import cn.ksmcbrigade.mr.transformers.debug.ModuleClassLoaderTransformer;
import cn.ksmcbrigade.mr.transformers.util.ClassByteGetter;
import cn.ksmcbrigade.mr.utils.InstUtils;
import cn.ksmcbrigade.mr.utils.mixin.MixinAgentUtils;
import cpw.mods.cl.ModuleClassLoader;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.Proxy;
import java.lang.module.Configuration;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;

/** Run with gradlew checkRetransformation. The outer task also bounds native JVM stalls. */
public final class RetransformationCheck {
    private static final class Target {}

    public static void main(String[] args) throws Exception {
        checkSuppressedCallback();
        assert "premain".equals(System.getProperty("mixinruntime.agent.mode"));
        checkConcurrentCapture(MixinAgentUtils.findInstrumentation());
        checkParentForwarding();
    }

    private static class LoaderProbe extends ClassLoader {
        int calls;

        public byte[] maybeTransformClassBytes(byte[] bytes, String name, String reason) {
            calls++;
            assert name.equals("example.Target");
            assert reason.equals("classloading");
            return new byte[]{42};
        }
    }

    private static void checkParentForwarding() throws Exception {
        ModuleClassLoader parent = new ModuleClassLoader("probe", Configuration.empty(), List.of());
        LoaderProbe probe = new LoaderProbe();
        ModuleClassLoaderTransformer transformer = new ModuleClassLoaderTransformer(probe);
        byte[] original = {1};
        transformer.addTargets(Set.of("example.Target"));
        assert transformer.transform(parent, "other/Class", null, null, original) == null;
        assert transformer.transform(parent, "example/Target", Target.class, null, original) == null;
        assert transformer.transform(null, "example/Target", null, null, original) == null;
        assert probe.calls == 0;
        assert transformer.transform(parent, "example/Target", null, null, original)[0] == 42;
        assert probe.calls == 1;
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
