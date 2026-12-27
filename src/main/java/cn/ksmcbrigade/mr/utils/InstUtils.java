package cn.ksmcbrigade.mr.utils;


import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.transformers.util.ClassByteGetter;

import java.lang.instrument.UnmodifiableClassException;
import java.util.ArrayList;
import java.util.List;

public class InstUtils {
    public static final String BYTECODE_READERS_KEY = "cn.ksmcbrigade.mr.bytecodeReaders";
    private static final java.util.Set<Thread> BYTECODE_READERS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static {
        System.getProperties().put(BYTECODE_READERS_KEY, BYTECODE_READERS);
    }

    public static void initializeCaptureContext() {
        // Ensure the bootstrap-visible context exists before patching the agent.
    }

    public static List<ClassFileTransformerInfo> getTransformersInfo(Instrumentation inst, boolean retransformable){
        ArrayList<ClassFileTransformerInfo> transformerArrayList = new ArrayList<>();
        Object transformerManager;
        if(retransformable){
            transformerManager = UnsafeUtils.getFieldValue(inst,"mRetransfomableTransformerManager", Object.class);
            if(transformerManager==null){
                Constants.LOGGER.warn("The retransformable transformer manager of {} is null.",inst);
                return transformerArrayList;
            }
        }
        else{
            transformerManager = UnsafeUtils.getFieldValue(inst,"mTransformerManager", Object.class);
        }

        Object[] transformerInfo = UnsafeUtils.getFieldValue(transformerManager,"mTransformerList", Object[].class);
        if(transformerInfo==null){
            Constants.LOGGER.warn("The transformerInfo of {} is null.Retransformable: {}",inst,retransformable);
            return transformerArrayList;
        }

        for (Object o : transformerInfo) {
            transformerArrayList.add(
                    new ClassFileTransformerInfo(
                            UnsafeUtils.getFieldValue(o,"mTransformer", ClassFileTransformer.class),
                            UnsafeUtils.getFieldValue(o,"mPrefix", String.class)
                    )
            );
        }

        return transformerArrayList;
    }

    public static List<ClassFileTransformer> getTransformers(Instrumentation inst, boolean retransformable){
        return getTransformersInfo(inst,retransformable).stream().map((info)->info.classFileTransformer).toList();
    }

    public static byte[] getClassBytes(Instrumentation inst,Class<?> clazz) throws UnmodifiableClassException {
        java.util.Objects.requireNonNull(inst, "Instrumentation is not available");
        java.util.Objects.requireNonNull(clazz, "Class must not be null");
        if (!inst.isRetransformClassesSupported()) {
            throw new UnsupportedOperationException("This JVM does not support class retransformation");
        }
        if (!inst.isModifiableClass(clazz)) {
            throw new UnmodifiableClassException(clazz.getName());
        }

        ClassByteGetter getter = new ClassByteGetter(clazz);
        Thread thread = Thread.currentThread();
        if (!BYTECODE_READERS.add(thread)) {
            throw new IllegalStateException("Nested bytecode capture is not supported");
        }
        boolean registered = false;
        try {
            inst.addTransformer(getter, true);
            registered = true;
            // Retransformation is synchronous. A missing callback is an error, not
            // something that can be fixed by spinning on the game thread.
            inst.retransformClasses(clazz);
            if (getter.bytes == ClassByteGetter.WAITING_BYTES) {
                throw new IllegalStateException("No bytecode was captured for " + clazz.getName());
            }
            return getter.bytes;
        } finally {
            try {
                if (registered) inst.removeTransformer(getter);
            } finally {
                BYTECODE_READERS.remove(thread);
            }
        }
    }

    public record ClassFileTransformerInfo(ClassFileTransformer classFileTransformer,String prefix){}
}