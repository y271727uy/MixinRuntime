package cn.ksmcbrigade.mr.transformers;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

public class ModLauncherClassTrackerTransformer implements ClassFileTransformer {
    public static final String PREPARING_THREAD_KEY = "cn.ksmcbrigade.mr.preparingConfigThread";
    private static final String TARGET = "org/spongepowered/asm/service/modlauncher/ModLauncherClassTracker";
    private volatile boolean transformed;

    public boolean wasTransformed() {
        return transformed;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (!TARGET.equals(className) || classfileBuffer == null) return null;

        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(classfileBuffer).accept(node, ClassReader.EXPAND_FRAMES);
        int matches = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("isClassLoaded") || !method.desc.equals("(Ljava/lang/String;)Z")) continue;
            if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                throw new IllegalStateException("Unsupported ModLauncher class tracker method");
            }
            matches++;
            LabelNode original = new LabelNode();
            InsnList prefix = new InsnList();
            // Bootstrap-only calls: the service-layer class loader must not have
            // to load a mod helper while it holds a class-loading lock.
            prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
            prefix.add(new LdcInsnNode(PREPARING_THREAD_KEY));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
            prefix.add(new JumpInsnNode(Opcodes.IF_ACMPNE, original));
            prefix.add(new InsnNode(Opcodes.ICONST_0));
            prefix.add(new InsnNode(Opcodes.IRETURN));
            prefix.add(original);
            prefix.add(new FrameNode(Opcodes.F_NEW, 2, new Object[]{TARGET, "java/lang/String"}, 0, new Object[0]));
            method.instructions.insert(prefix);
        }
        if (matches != 1) {
            throw new IllegalStateException("Expected one ModLauncher isClassLoaded method, found " + matches);
        }
        // Keep the original stack map frames. COMPUTE_FRAMES would load classes
        // from inside the transform callback and can invert class-loader locks.
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        byte[] result = writer.toByteArray();
        transformed = true;
        return result;
    }
}
