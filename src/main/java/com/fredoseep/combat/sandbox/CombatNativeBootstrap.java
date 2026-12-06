package com.fredoseep.combat.sandbox;

import java.io.EOFException;
import java.io.IOException;
import java.io.PrintStream;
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
        for(int n=0;n<10000;n++){
            Map<String,Object> request;try{request=CombatSandboxWire.read(System.in);}catch(EOFException end){return;}
            Map<String,Object> response;
            try{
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
                @SuppressWarnings("unchecked") Map<String,Object> result=(Map<String,Object>)probe.invoke(null,request);response=result;
            }catch(Throwable error){
                Throwable cause=error instanceof InvocationTargetException wrapped?wrapped.getTargetException():error;
                cause.printStackTrace(System.err);response=Map.of("protocol",1,"id",String.valueOf(request.get("id")),"status","ERROR","error",cause.toString());
                CombatSandboxWire.write(protocol,response);return;
            }
            CombatSandboxWire.write(protocol,response);
        }
    }
}
