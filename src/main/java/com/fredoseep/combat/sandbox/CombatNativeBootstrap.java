package com.fredoseep.combat.sandbox;

import java.io.EOFException;
import java.io.IOException;
import java.io.PrintStream;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Map;

/** JDK-only entrypoint. Initialize Knot without invoking GameProvider.launch(), so no window,
 * Minecraft main method, real save or listening server is started by this entrypoint. */
public final class CombatNativeBootstrap {
    private CombatNativeBootstrap(){}
    public static void main(String[] args)throws Exception{
        PrintStream protocol=System.out;System.setOut(System.err);Method probe=null;
        if(Boolean.getBoolean("fredobot.shadow.native")){
            HotSpotDiagnosticMXBean diagnostics=ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            String enabled=diagnostics.getVMOption("UseJVMCICompiler").getValue();
            System.err.println("[FredoShadowVM] compilerPolicy=NO_JVMCI UseJVMCICompiler="+enabled+" runtime="+System.getProperty("java.runtime.version")+" vm="+System.getProperty("java.vm.version"));
            if(!"false".equals(enabled))throw new IOException("SHADOW_JVMCI_COMPILER_NOT_DISABLED");
        }
        for(int n=0;n<10000;n++){
            Map<String,Object> request;try{request=CombatSandboxWire.read(System.in);}catch(EOFException end){return;}
            Map<String,Object> response;
            try{
                long bootstrapStarted=System.nanoTime();String requestId=String.valueOf(request.get("id"));System.err.println("[FredoShadowPhase] START id="+requestId+" stage=BOOTSTRAP");
                if(probe==null){
                    if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IOException("NATIVE_BOOTSTRAP_REQUIRES_WORKER");
                    if(!(request.get("nativeLaunch") instanceof Map<?,?> launch) || !(launch.get("expected") instanceof Map<?,?> expected))throw new IOException("NATIVE_EXPECTATIONS_MISSING");
                    String side=String.valueOf(expected.get("environment"));if(!side.equals("CLIENT") && !side.equals("SERVER"))throw new IOException("NATIVE_ENVIRONMENT_INVALID");
                    System.err.println("[FredoShadow] native launch environment="+side+" namespace="+expected.get("namespace"));
                    if(launch.get("runtimeMods") instanceof Map<?,?> sources)for(String id:new String[]{"fredobot","speedrunapi","speedrunigt"})if(sources.containsKey(id))System.err.println("[FredoShadow] runtime source "+id+"="+sources.get(id));
                    Class<?> env=Class.forName("net.fabricmc.api.EnvType");Object environment=env.getField(side).get(null);
                    Class<?> knot=Class.forName("net.fabricmc.loader.impl.launch.knot.Knot");Object launcher=knot.getConstructor(env).newInstance(environment);
                    String directory=Path.of("").toAbsolutePath().toString();
                    ClassLoader target=(ClassLoader)knot.getMethod("init",String[].class).invoke(launcher,(Object)new String[]{"--gameDir",directory});
                    Class<?> bridge=Class.forName("com.fredoseep.combat.sandbox.CombatNativeProbe",true,target);if(bridge.getClassLoader()!=target)throw new IOException("NATIVE_PROBE_OUTSIDE_TARGET_LOADER");probe=bridge.getMethod("analyze",Map.class);
                }
                System.err.println("[FredoShadowPhase] END id="+requestId+" stage=BOOTSTRAP elapsedMs="+(System.nanoTime()-bootstrapStarted)/1_000_000L);
                @SuppressWarnings("unchecked") Map<String,Object> result=(Map<String,Object>)probe.invoke(null,request);response=result;
            }catch(Throwable error){
                Throwable cause=error instanceof InvocationTargetException wrapped?wrapped.getTargetException():error;
                cause.printStackTrace(System.err);response=Map.of("protocol",1,"id",String.valueOf(request.get("id")),"status","ERROR","error",cause.toString());
                send(protocol,response);return;
            }
            send(protocol,response);
        }
    }
    /** Dedicated atomic file replies cannot be polluted by direct VM writes to stdout. */
    private static void send(PrintStream legacy,Map<String,Object> response)throws IOException{
        String configured=System.getProperty("fredobot.shadow.replyFile");
        if(configured==null){CombatSandboxWire.write(legacy,response);return;}
        Path reply=Path.of(configured),temporary=reply.resolveSibling(reply.getFileName()+".writing");
        try{
            try(var output=Files.newOutputStream(temporary)){CombatSandboxWire.write(output,response);}
            Files.move(temporary,reply,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temporary);}
    }

}
