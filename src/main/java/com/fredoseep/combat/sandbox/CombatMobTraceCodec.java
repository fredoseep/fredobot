package com.fredoseep.combat.sandbox;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Lossless detached frames; independent byte, count and expansion limits. No game classes. */
public final class CombatMobTraceCodec {
    private CombatMobTraceCodec(){}
    private static final String ENCODING="GZIP_WIRE_FRAMES/1";
    private static final int FRAME_BYTES=512*1024,TOTAL_BYTES=12*1024*1024,MAX_FRAMES=80;
    public static Map<String,Object> pack(Map<String,Object> journal){
        if(journal.containsKey("encoding"))throw new IllegalArgumentException("MOB_TRACE_ALREADY_PACKED");
        List<?> frames=(List<?>)journal.get("steps");if(frames.size()>MAX_FRAMES)throw new IllegalArgumentException("MOB_TRACE_FRAME_COUNT");
        List<Object> packed=new ArrayList<>();int total=0;
        try{for(Object raw:frames){ByteArrayOutputStream wire=new ByteArrayOutputStream();CombatSandboxWire.write(wire,map(raw));byte[] bytes=wire.toByteArray();total+=bytes.length;if(bytes.length>FRAME_BYTES || total>TOTAL_BYTES)throw new IOException("MOB_TRACE_EXPANSION_LIMIT frameBytes="+bytes.length+" totalBytes="+total);ByteArrayOutputStream compressed=new ByteArrayOutputStream();try(var gzip=new GZIPOutputStream(compressed)){gzip.write(bytes);}packed.add(Base64.getEncoder().encodeToString(compressed.toByteArray()));}}
        catch(IOException error){throw new IllegalStateException("MOB_TRACE_ENCODE_FAILED",error);}
        Map<String,Object> result=new LinkedHashMap<>(journal);result.put("steps",List.copyOf(packed));result.put("encoding",ENCODING);result.put("expandedHash",CombatSnapshotIO.hash(journal));return Map.copyOf(result);
    }
    public static Map<String,Object> expand(Map<String,Object> journal){
        if(!journal.containsKey("encoding"))return journal;
        if(!ENCODING.equals(journal.get("encoding")))throw new IllegalStateException("MOB_TRACE_ENCODING");
        List<?> packed=(List<?>)journal.get("steps");if(packed.size()>MAX_FRAMES)throw new IllegalStateException("MOB_TRACE_FRAME_COUNT");List<Object> frames=new ArrayList<>();int total=0;
        try{for(Object raw:packed){if(!(raw instanceof String text) || text.length()>FRAME_BYTES*2)throw new IOException("MOB_TRACE_COMPRESSED_FRAME_LIMIT");byte[] data=Base64.getDecoder().decode(text);byte[] bytes;try(var gzip=new GZIPInputStream(new ByteArrayInputStream(data))){bytes=gzip.readNBytes(FRAME_BYTES+1);}total+=bytes.length;if(bytes.length>FRAME_BYTES || total>TOTAL_BYTES)throw new IOException("MOB_TRACE_EXPANSION_LIMIT frameBytes="+bytes.length+" totalBytes="+total);try(var input=new ByteArrayInputStream(bytes)){frames.add(CombatSandboxWire.read(input));if(input.read()!=-1)throw new IOException("MOB_TRACE_FRAME_TRAILING_BYTES");}}}
        catch(IOException | IllegalArgumentException error){throw new IllegalStateException("MOB_TRACE_DECODE_FAILED",error);}
        Map<String,Object> result=new LinkedHashMap<>(journal);result.remove("encoding");Object expected=result.remove("expandedHash");result.put("steps",List.copyOf(frames));if(!CombatSnapshotIO.hash(result).equals(expected))throw new IllegalStateException("MOB_TRACE_EXPANDED_HASH_MISMATCH");return Map.copyOf(result);
    }
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object raw){if(!(raw instanceof Map<?,?>))throw new IllegalArgumentException("MOB_TRACE_FRAME_MAP");return (Map<String,Object>)raw;}
}
