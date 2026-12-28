package cn.ksmcbrigade.mr.utils.mixin;

import cn.ksmcbrigade.mr.utils.UnsafeUtils;
import cpw.mods.modlauncher.Launcher;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.modlauncher.Blackboard;
import org.spongepowered.asm.service.modlauncher.MixinServiceModLauncher;
import org.spongepowered.tools.agent.MixinAgent;

import javax.annotation.Nullable;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public class MixinAgentUtils {

    public static List<MixinAgent> getAgents(){
        Object agents = UnsafeUtils.getFieldValue(MixinAgent.class,"agents",Object.class);
        if(agents instanceof List){
            return (List<MixinAgent>) agents;
        }
        else{
            return new ArrayList<>();
        }
    }

    public static MixinAgent getFirstAgent(){
        List<MixinAgent> agents = getAgents();
        if (agents.isEmpty()) throw new IllegalStateException("MixinRuntime agent is not active");
        return agents.get(0);
    }

    public static void setAgents(List<MixinAgent> agents) throws IllegalAccessException {
        if(agents!=null){
            for (Field declaredField : MixinAgent.class.getDeclaredFields()) {
                if(declaredField.getType().equals(List.class)){
                    declaredField.setAccessible(true);
                    declaredField.set(null,agents);
                    break;
                }
            }
        }
    }

    public static void setInst(Instrumentation inst) throws IllegalAccessException {
        for (Field declaredField : MixinAgent.class.getDeclaredFields()) {
            if(declaredField.getType().equals(Instrumentation.class)){
                declaredField.setAccessible(true);
                declaredField.set(null,inst);
                break;
            }
        }
    }

    @Nullable
    public static Instrumentation getInst(){
        return UnsafeUtils.getFieldValue(MixinAgent.class,"instrumentation",Instrumentation.class);
    }

    @Nullable
    public static IMixinTransformer getTransformer(MixinAgent agent){
        return UnsafeUtils.getFieldValue(agent,"classTransformer", IMixinTransformer.class);
    }

    public static void initAgent(MixinAgent agent) throws Throwable {
        Method method = MixinAgent.class.getDeclaredMethod("initTransformer");
        method.setAccessible(true);
        method.invoke(agent);
    }

    public static MixinAgent create() throws Throwable{
        Object mixinTransformer;
        if(MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof IMixinTransformer iMixinTransformer){
            mixinTransformer = iMixinTransformer;
        }
        else{
            Class<?> mixinTransformerClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinTransformer");
            Constructor<?> constructor = mixinTransformerClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            mixinTransformer = constructor.newInstance();
        }

        Constructor<?> mixinAgentConstructor = MixinAgent.class.getDeclaredConstructor(IMixinTransformer.class);
        mixinAgentConstructor.setAccessible(true);
        return (MixinAgent) mixinAgentConstructor.newInstance(mixinTransformer);
    }

    public static void setSystemConfigs(){
        if (!Boolean.getBoolean("mixinruntime.debug")) return;
        // Hot swap installs an additional transformer for every redefine. Only
        // enable it when the launcher explicitly requested mixin.hotSwap.
        System.setProperty("mixin.debug.export", "true");
        System.setProperty("mixin.dumpTargetOnFailure", "true");
        System.setProperty("mixin.debug","true");
        System.setProperty("mixin.debug.export.decompile","true");
        System.setProperty("mixin.debug.export.path","./mixin_debug");
        System.setProperty("mixin.logging.level","DEBUG");
        System.setProperty("mixin.debug.verbose","true");
    }

    /** The system loader owns the agent, even when Forge loads the mod in a different layer. */
    @Nullable
    public static Instrumentation findInstrumentation() {
        if (System.getProperty("mixinruntime.agent.mode") == null) return null;
        try {
            Class<?> agent = Class.forName("cn.ksmcbrigade.mr.agent.MixinRuntimeAgent",
                    false, ClassLoader.getSystemClassLoader());
            return (Instrumentation) agent.getMethod("getInstrumentation").invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot access the MixinRuntime agent", e);
        }
    }

    public static void initAndEnableMixinAgent() {
        Instrumentation inst = findInstrumentation();
        if (inst == null) throw new IllegalStateException("MixinRuntime agent is not active");
        initAndEnableMixinAgent(inst);
    }

    public static void initAndEnableMixinAgent(Instrumentation inst) {

        setSystemConfigs();

        try {
            MixinService service = MixinServiceUtils.getMixinService();
            if(MixinServiceUtils.getServiceDirect(service)==null){
                MixinServiceUtils.setService(service,new MixinServiceModLauncher());
            }
            if(MixinServiceUtils.getGlobalServiceDirect(service)==null){
                if (Launcher.INSTANCE == null) {
                    throw new IllegalStateException("ModLauncher has not started");
                }
                MixinServiceUtils.setGlobalService(service,new Blackboard());
            }

            // Unsafe reads of static fields do not trigger class initialisation.
            Class.forName(MixinAgent.class.getName(), true, MixinAgent.class.getClassLoader());
            if (getAgents().isEmpty()) {
                // The constructor registers itself. Assign instrumentation afterwards so that
                // ordinary byte capture and redefine do not call Mixin from inside JVMTI.
                create();
            }
            if (getInst() == null) {
                if (Boolean.getBoolean("mixin.hotSwap")) {
                    MixinAgent.init(inst);
                } else {
                    setInst(inst);
                }
            }
        } catch (Throwable e) {
            throw new RuntimeException("Failed to init and apply the MixinAgent.", e);
        }
    }
}
