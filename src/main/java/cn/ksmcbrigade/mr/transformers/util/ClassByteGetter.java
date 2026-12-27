package cn.ksmcbrigade.mr.transformers.util;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

public class ClassByteGetter implements ClassFileTransformer {

    public static final byte[] WAITING_BYTES = new byte[]{1};

    private final Class<?> clazz;
    private final Thread owner = Thread.currentThread();
    public volatile byte[] bytes = WAITING_BYTES;

    public ClassByteGetter(Class<?> clazz){
        this.clazz = clazz;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        // Other threads may be redefining the same class while this transformer is installed.
        if (classBeingRedefined == clazz && Thread.currentThread() == owner && classfileBuffer != null) {
            bytes = classfileBuffer.clone();
        }
        return null;
    }
}
