package com.fredoseep.combat.sandbox;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Length-prefixed detached primitive trees. No Java object deserialization or class loading. */
public final class CombatSandboxWire {
    public static final int MAX_BYTES=16*1024*1024;
    private static final int MAX_VALUES=262144,MAX_DEPTH=256;
    private CombatSandboxWire(){}
    public static void write(OutputStream stream,Map<String,Object> message)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        // Stop during encoding, not after allocating an arbitrarily large frame.
        OutputStream bounded=new OutputStream(){
            public void write(int b)throws IOException{limit(1);bytes.write(b);}
            public void write(byte[] b,int off,int len)throws IOException{limit(len);bytes.write(b,off,len);}
            private void limit(int count)throws IOException{if(count>MAX_BYTES-bytes.size())throw new IOException("WIRE_FRAME_LIMIT");}
        };
        encode(new DataOutputStream(bounded),message,0,new int[1]);
        DataOutputStream out=new DataOutputStream(stream);out.writeInt(bytes.size());bytes.writeTo(out);out.flush();
    }
    public static Map<String,Object> read(InputStream stream)throws IOException{
        DataInputStream in=new DataInputStream(stream);int length=in.readInt();
        if(length<1 || length>MAX_BYTES)throw new IOException("WIRE_FRAME_LIMIT length="+length+" headerHex="+Integer.toHexString(length)+" max="+MAX_BYTES);
        byte[] bytes=in.readNBytes(length);if(bytes.length!=length)throw new IOException("WIRE_FRAME_TRUNCATED");
        DataInputStream frame=new DataInputStream(new ByteArrayInputStream(bytes));Object value=decode(frame,0,new int[1]);
        if(frame.available()!=0 || !(value instanceof Map<?,?>))throw new IOException("WIRE_INVALID_ROOT_OR_TRAILING_DATA");
        @SuppressWarnings("unchecked") Map<String,Object> result=(Map<String,Object>)value;return result;
    }
    private static void guard(int depth,int[] values)throws IOException{
        if(depth>MAX_DEPTH || ++values[0]>MAX_VALUES)throw new IOException("WIRE_TREE_LIMIT");
    }
    private static void encode(DataOutputStream out,Object value,int depth,int[] values)throws IOException{
        guard(depth,values);
        if(value==null){out.writeByte('n');return;}
        if(value instanceof Boolean b){out.writeByte(b?'t':'f');return;}
        if(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long){out.writeByte('i');out.writeLong(((Number)value).longValue());return;}
        if(value instanceof Float f){if(!Float.isFinite(f))throw new IOException("WIRE_NON_FINITE");out.writeByte('F');out.writeInt(Float.floatToRawIntBits(f));return;}
        if(value instanceof Double d){if(!Double.isFinite(d))throw new IOException("WIRE_NON_FINITE");out.writeByte('d');out.writeLong(Double.doubleToRawLongBits(d));return;}
        if(value instanceof String text){out.writeByte('s');out.writeInt(text.length());for(int i=0;i<text.length();i++)out.writeChar(text.charAt(i));return;}
        if(value instanceof List<?> list){out.writeByte('l');out.writeInt(list.size());for(Object entry:list)encode(out,entry,depth+1,values);return;}
        if(value instanceof Map<?,?> map){
            Map<String,Object> sorted=new TreeMap<>();for(var entry:map.entrySet()){
                if(!(entry.getKey() instanceof String key))throw new IOException("WIRE_NON_STRING_KEY");sorted.put(key,entry.getValue());
            }
            out.writeByte('m');out.writeInt(sorted.size());for(var entry:sorted.entrySet()){encode(out,entry.getKey(),depth+1,values);encode(out,entry.getValue(),depth+1,values);}return;
        }
        throw new IOException("WIRE_UNSUPPORTED_VALUE");
    }
    private static Object decode(DataInputStream in,int depth,int[] values)throws IOException{
        guard(depth,values);int tag=in.readUnsignedByte();
        switch(tag){
            case 'n':return null;
            case 't':return true;
            case 'f':return false;
            case 'i':return in.readLong();
            case 'F':{float value=Float.intBitsToFloat(in.readInt());if(!Float.isFinite(value))throw new IOException("WIRE_NON_FINITE");return value;}
            case 'd':{double value=Double.longBitsToDouble(in.readLong());if(!Double.isFinite(value))throw new IOException("WIRE_NON_FINITE");return value;}
            case 's':{
                int size=in.readInt();if(size<0 || size>in.available()/2)throw new IOException("WIRE_STRING_LIMIT");
                char[] chars=new char[size];for(int i=0;i<size;i++)chars[i]=in.readChar();return new String(chars);
            }
            case 'l':{int size=count(in);List<Object> list=new ArrayList<>();for(int i=0;i<size;i++)list.add(decode(in,depth+1,values));return list;}
            case 'm':{
                int size=count(in);Map<String,Object> map=new TreeMap<>();for(int i=0;i<size;i++){
                    Object key=decode(in,depth+1,values);if(!(key instanceof String text) || map.containsKey(text))throw new IOException("WIRE_INVALID_KEY");map.put(text,decode(in,depth+1,values));
                }return map;
            }
            default:throw new IOException("WIRE_UNKNOWN_TAG");
        }
    }
    private static int count(DataInputStream in)throws IOException{
        int count=in.readInt();if(count<0 || count>MAX_VALUES || count>in.available())throw new IOException("WIRE_CONTAINER_LIMIT");return count;
    }
}
