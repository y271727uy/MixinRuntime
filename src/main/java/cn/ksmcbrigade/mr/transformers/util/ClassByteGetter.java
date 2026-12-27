package cn.ksmcbrigade.mr.transformers.util;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.IllegalClassFormatException;
import java.security.ProtectionDomain;

public class ClassByteGetter implements ClassFileTransformer {

    public static final byte[] WAITING_BYTES = new byte[]{1};

    private final Class<?> clazz;
    public volatile byte[] bytes = WAITING_BYTES;

    public ClassByteGetter(Class<?> clazz){
        this.clazz = clazz;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined, ProtectionDomain protectionDomain, byte[] classfileBuffer) throws IllegalClassFormatException {
        if (clazz.equals(classBeingRedefined) && classfileBuffer != null) {
            bytes = classfileBuffer.clone();
        }
        // Observe only. Registration and removal belong to the caller.
        return null;
    }
}
