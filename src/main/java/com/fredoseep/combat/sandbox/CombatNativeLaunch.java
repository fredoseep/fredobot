package com.fredoseep.combat.sandbox;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.minecraft.server.MinecraftServer;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Read-only launch discovery. Never copies the real world's directory or credentials. */
public final class CombatNativeLaunch {
    private CombatNativeLaunch(){}
    public static Map<String,Object> capture()throws Exception{
        List<String> paths=new ArrayList<>();
        for(String part:System.getProperty("java.class.path").split(File.pathSeparator))if(!part.isBlank())add(paths,Path.of(part));
        for(Path path:FabricLauncherBase.getLauncher().getClassPath())add(paths,path);
        for(Class<?> type:List.of(MinecraftServer.class,CombatNativeProbe.class,FabricLoader.class,CombatNativeBootstrap.class)){
            var source=type.getProtectionDomain().getCodeSource();if(source==null)throw new IOException("NATIVE_SOURCE_MISSING "+type.getName());add(paths,Path.of(source.getLocation().toURI()));
        }
        List<String> mods=new ArrayList<>(),origins=new ArrayList<>();Map<String,Object> runtimeMods=new TreeMap<>();
        for(var mod:FabricLoader.getInstance().getAllMods()){
            String id=mod.getMetadata().getId();if(List.of("minecraft","java","fabricloader").contains(id))continue;
            // getOrigin() describes installation provenance, possibly an intermediary JAR.
            // getCodeSourcePaths() is the actual post-remap code loaded by this Loader instance.
            if(!(mod instanceof ModContainerImpl runtime))throw new IOException("NATIVE_RUNTIME_MOD_SOURCE_UNAVAILABLE "+id);
            List<String> sources=new ArrayList<>();for(Path path:runtime.getCodeSourcePaths()){add(paths,path);add(mods,path);add(sources,path);}
            if(sources.isEmpty())throw new IOException("NATIVE_RUNTIME_MOD_SOURCE_EMPTY "+id);runtimeMods.put(id,List.copyOf(sources));
            var origin=mod.getOrigin();if(origin.getKind()==ModOrigin.Kind.PATH)for(Path path:origin.getPaths())if(path.getFileSystem().provider().getScheme().equals("file"))origins.add(path.toAbsolutePath().normalize().toString());
        }
        // Do not let a raw installation JAR shadow an already-remapped runtime source.
        paths.removeIf(path->origins.contains(path) && !mods.contains(path));
        Map<String,String> properties=new TreeMap<>();
        for(String key:List.of("fabric.development","fabric.remapClasspathFile","fabric.classPathGroups","fabric.gameJarPath","fabric.gameJarPath.client","fabric.gameJarPath.server")){
            String value=System.getProperty(key);if(value!=null)properties.put(key,value);
        }
        // Runtime sources are classpath candidates (requiresRemap=false in Loader 0.18.4).
        // fabric.addMods would mark them for another intermediary->named remap in development.

        return Map.of("classpath",List.copyOf(paths),"properties",Map.copyOf(properties),"expected",CombatNativeProbe.fingerprint(),"runtimeMods",Map.copyOf(runtimeMods));
    }
    private static void add(List<String> entries,Path path)throws IOException{
        if(!path.getFileSystem().provider().getScheme().equals("file"))throw new IOException("NATIVE_NON_FILE_CLASSPATH "+path);
        String entry=path.toAbsolutePath().normalize().toString();if(!Files.exists(Path.of(entry)))throw new IOException("NATIVE_CLASSPATH_MISSING "+entry);if(!entries.contains(entry))entries.add(entry);
    }
}
