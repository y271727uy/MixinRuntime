package cn.ksmcbrigade.mr.transformers;

import cn.ksmcbrigade.mr.utils.InstUtils;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Keep an existing/late-attached stock Mixin agent out of raw bytecode captures. */
public final class MixinAgentTransformerGuard implements ClassFileTransformer {
    public static final String TARGET = "org/spongepowered/tools/agent/MixinAgent$Transformer";
    private volatile boolean transformed;

    public boolean wasTransformed() { return transformed; }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain domain, byte[] bytes) {
        if (!TARGET.equals(className) || bytes == null) return null;
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        int matches = 0;
        for (MethodNode method : node.methods) {
            if (!method.name.equals("transform") || !method.desc.equals(
                    "(Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;Ljava/security/ProtectionDomain;[B)[B")) continue;
            matches++;
            LabelNode original = new LabelNode();
            InsnList prefix = new InsnList();
            prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
            prefix.add(new LdcInsnNode(InstUtils.BYTECODE_READERS_KEY));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
            prefix.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/Set"));
            prefix.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", false));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/Set", "contains", "(Ljava/lang/Object;)Z", true));
            prefix.add(new JumpInsnNode(Opcodes.IFEQ, original));
            prefix.add(new InsnNode(Opcodes.ACONST_NULL));
            prefix.add(new InsnNode(Opcodes.ARETURN));
            prefix.add(original);
            prefix.add(new FrameNode(Opcodes.F_NEW, 6, new Object[]{TARGET, "java/lang/ClassLoader", "java/lang/String",
                    "java/lang/Class", "java/security/ProtectionDomain", "[B"}, 0, new Object[0]));
            // Instrumentation supplies internal names, but Mixin's target map
            // and transformClassBytes expect dotted names (also on ModLauncher).
            LabelNode normalized = new LabelNode();
            prefix.add(new VarInsnNode(Opcodes.ALOAD, 2));
            prefix.add(new JumpInsnNode(Opcodes.IFNULL, normalized));
            prefix.add(new VarInsnNode(Opcodes.ALOAD, 2));
            prefix.add(new IntInsnNode(Opcodes.BIPUSH, '/'));
            prefix.add(new IntInsnNode(Opcodes.BIPUSH, '.'));
            prefix.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String", "replace", "(CC)Ljava/lang/String;", false));
            prefix.add(new VarInsnNode(Opcodes.ASTORE, 2));
            prefix.add(normalized);
            prefix.add(new FrameNode(Opcodes.F_NEW, 6, new Object[]{TARGET, "java/lang/ClassLoader", "java/lang/String",
                    "java/lang/Class", "java/security/ProtectionDomain", "[B"}, 0, new Object[0]));
            method.instructions.insert(prefix);
        }
        if (matches != 1) throw new IllegalStateException("Unsupported stock Mixin agent transformer: " + matches + " matching methods");
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        byte[] result = writer.toByteArray();
        transformed = true;
        return result;
    }
}
