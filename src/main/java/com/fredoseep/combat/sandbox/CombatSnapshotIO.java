package com.fredoseep.combat.sandbox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/** JDK-only deterministic JSON transport, ready for a separate JVM to consume.
 * Never executes/deserializes the opaque Random state stored in the diagnostic graph. */
public final class CombatSnapshotIO {
    private CombatSnapshotIO(){}
    /** The sampling timestamp changes while paused; gameplay state must still be identical. */
    public static String stabilityHash(Map<String,Object> snapshot){Map<String,Object> state=new LinkedHashMap<>(snapshot);state.remove("captureClock");return hash(state);}
    public static byte[] bytes(Map<String,Object> snapshot){StringBuilder out=new StringBuilder();json(snapshot,out,0);return out.toString().getBytes(StandardCharsets.UTF_8);}
    public static String hash(Map<String,Object> snapshot){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(snapshot)));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static void json(Object value,StringBuilder out,int depth){
        if(depth>256)throw new IllegalArgumentException("TRANSPORT_DEPTH_LIMIT");
        if(value==null){out.append("null");return;}
        if(value instanceof String s){quote(s,out);return;}
        if(value instanceof Boolean || value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long){out.append(value);return;}
        if(value instanceof Double d){if(!Double.isFinite(d))throw new IllegalArgumentException("NON_FINITE_DOUBLE");out.append(d);return;}
        if(value instanceof Float f){if(!Float.isFinite(f))throw new IllegalArgumentException("NON_FINITE_FLOAT");out.append(f);return;}
        if(value instanceof Map<?,?> map){
            List<String> keys=new ArrayList<>();for(Object k:map.keySet()){if(!(k instanceof String s))throw new IllegalArgumentException("NON_STRING_JSON_KEY");keys.add(s);}keys.sort(Comparator.naturalOrder());
            out.append('{');boolean comma=false;for(String k:keys){if(comma)out.append(',');comma=true;quote(k,out);out.append(':');json(map.get(k),out,depth+1);}out.append('}');return;
        }
        if(value instanceof List<?> values){out.append('[');boolean comma=false;for(Object e:values){if(comma)out.append(',');comma=true;json(e,out,depth+1);}out.append(']');return;}
        throw new IllegalArgumentException("UNSUPPORTED_JSON_VALUE "+value.getClass().getName());
    }
    private static void quote(String text,StringBuilder out){
        out.append('"');for(int i=0;i<text.length();i++){
            char c=text.charAt(i);if(c=='"' || c=='\\')out.append('\\').append(c);
            else if(c<32 || Character.isSurrogate(c)){String hex=Integer.toHexString(c);out.append("\\u").append("0".repeat(4-hex.length())).append(hex);}
            else out.append(c);
        }out.append('"');
    }
    public static Path saveLatest(Path runDirectory,Map<String,Object> snapshot) throws IOException {
        Path directory=runDirectory.resolve("logs/fredobot-sandbox");Files.createDirectories(directory);
        Path file=directory.resolve("snapshot-latest.json.gz"),temporary=directory.resolve("snapshot-latest.tmp");
        try{
            try(GZIPOutputStream out=new GZIPOutputStream(Files.newOutputStream(temporary))){out.write(bytes(snapshot));}
            try{Files.move(temporary,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException unavailable){Files.move(temporary,file,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temporary);}
        return file;
    }
}
