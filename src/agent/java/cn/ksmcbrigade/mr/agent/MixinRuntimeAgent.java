package cn.ksmcbrigade.mr.agent;

import java.lang.instrument.Instrumentation;

/** Loaded by the system class loader. Never resolve Forge or Mixin classes here. */
public final class MixinRuntimeAgent {
    private static volatile Instrumentation instrumentation;

    public static void premain(String args, Instrumentation inst) {
        instrumentation = inst;
        System.setProperty("mixinruntime.agent.mode", "premain");
    }

    public static void agentmain(String args, Instrumentation inst) {
        if (instrumentation == null) {
            instrumentation = inst;
            System.setProperty("mixinruntime.agent.mode", "attach");
        }
    }

    public static Instrumentation getInstrumentation() {
        return instrumentation;
    }
}
