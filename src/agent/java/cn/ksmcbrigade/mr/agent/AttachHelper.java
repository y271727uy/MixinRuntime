package cn.ksmcbrigade.mr.agent;

import com.sun.tools.attach.VirtualMachine;

import java.nio.file.Path;

/** The helper can only load its own jar into the JVM that launched it. */
public final class AttachHelper {
    public static void main(String[] args) {
        try {
            attach(args);
        } catch (Exception failure) {
            System.err.println("[MixinRuntime/Helper] Agent unavailable: " + failure);
            System.exit(1);
        }
    }

    private static void attach(String[] args) throws Exception {
        long parent = ProcessHandle.current().parent().orElseThrow().pid();
        if (args.length != 1 || !Long.toString(parent).equals(args[0])) {
            throw new IllegalArgumentException("Expected the launching JVM's PID");
        }
        Path ownJar = Path.of(AttachHelper.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        VirtualMachine vm = VirtualMachine.attach(args[0]);
        try {
            vm.loadAgent(ownJar.toString());
        } finally {
            vm.detach();
        }
    }
}
