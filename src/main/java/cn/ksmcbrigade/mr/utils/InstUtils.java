package cn.ksmcbrigade.mr.utils;


import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;

import cn.ksmcbrigade.mr.Constants;
import cn.ksmcbrigade.mr.transformers.util.ClassByteGetter;

import java.lang.instrument.UnmodifiableClassException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class InstUtils {
    private static final ThreadLocal<Boolean> CAPTURING = new ThreadLocal<>();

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
        Objects.requireNonNull(clazz);
        if (CAPTURING.get() != null) {
            throw new IllegalStateException("Recursive bytecode capture for " + clazz.getName());
        }
        CAPTURING.set(true);
        try {
            ClassByteGetter getter = new ClassByteGetter(clazz);
            inst.addTransformer(getter, true);
            try {
                // HotSpot runs transformers synchronously. A suppressed callback cannot arrive later.
                inst.retransformClasses(clazz);
                byte[] bytes = getter.bytes;
                if (bytes == ClassByteGetter.WAITING_BYTES) {
                    throw new IllegalStateException("No retransformation callback for " + clazz.getName());
                }
                return bytes;
            } finally {
                inst.removeTransformer(getter);
            }
        } finally {
            CAPTURING.remove();
        }
    }

    public record ClassFileTransformerInfo(ClassFileTransformer classFileTransformer,String prefix){}
}
