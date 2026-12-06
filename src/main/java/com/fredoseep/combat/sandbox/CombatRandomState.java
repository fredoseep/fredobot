package com.fredoseep.combat.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/** Fixed-layout java.util.Random reader; never uses ObjectInputStream or executes a
 * snapshot-provided class. Source serialization only observes the exact JDK Random class.
 * Private-field writes require the explicitly opened, independent native worker JVM. */
public final class CombatRandomState {
    private static final long MASK=(1L<<48)-1,MULTIPLIER=0x5DEECE66DL;
    private static final byte[] PREFIX=HexFormat.of().parseHex("aced0005737200106a6176612e7574696c2e52616e646f6d363296344bf00a530300035a0014686176654e6578744e657874476175737369616e4400106e6578744e657874476175737369616e4a0004736565647870");
    public record State(long seed48,boolean gaussianCached,long gaussianBits){
        public State{if(seed48<0 || seed48>MASK || !Double.isFinite(Double.longBitsToDouble(gaussianBits)))throw fail("STATE_RANGE");}
        public Map<String,Object> projection(){return Map.of("schema","fredobot-java-random/1","seed48",seed48,"gaussianCached",gaussianCached,"gaussianBits",Long.toHexString(gaussianBits));}
    }
    private CombatRandomState(){}
    public static State decode(String encoded){
        if(encoded==null || encoded.length()!=140)throw fail("SERIAL_LENGTH");byte[] bytes;
        try{bytes=Base64.getDecoder().decode(encoded);}catch(IllegalArgumentException error){throw fail("SERIAL_BASE64");}
        if(bytes.length!=104 || PREFIX.length!=86 || !Arrays.equals(PREFIX,Arrays.copyOf(bytes,PREFIX.length)) || bytes[103]!=(byte)0x78)throw fail("SERIAL_DESCRIPTOR");
        ByteBuffer fields=ByteBuffer.wrap(bytes,86,17);byte cached=fields.get();if(cached!=0 && cached!=1)throw fail("SERIAL_BOOLEAN");long gaussian=fields.getLong(),seed=fields.getLong();return new State(seed,cached==1,gaussian);
    }
    public static State capture(Random random){
        if(random==null || random.getClass()!=Random.class)throw fail("CUSTOM_RANDOM_UNSUPPORTED");
        try{ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(ObjectOutputStream out=new ObjectOutputStream(bytes)){out.writeObject(random);}return decode(Base64.getEncoder().encodeToString(bytes.toByteArray()));}
        catch(IOException error){throw new IllegalStateException("RANDOM_STATE_CAPTURE",error);}
    }
    public static void restore(Random random,State state){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        if(random==null || random.getClass()!=Random.class)throw fail("CUSTOM_RANDOM_UNSUPPORTED");
        try{
            Field seed=field("seed",AtomicLong.class),gaussian=field("nextNextGaussian",double.class),cached=field("haveNextNextGaussian",boolean.class);
            ((AtomicLong)seed.get(random)).set(state.seed48);gaussian.setDouble(random,Double.longBitsToDouble(state.gaussianBits));cached.setBoolean(random,state.gaussianCached);
        }catch(IllegalAccessException error){throw new IllegalStateException("RANDOM_STATE_ACCESS",error);}
        if(!state.equals(capture(random)))throw fail("ROUNDTRIP_MISMATCH");
    }
    private static Field field(String name,Class<?> type){try{Field field=Random.class.getDeclaredField(name);if(field.getType()!=type || !field.trySetAccessible())throw fail("WORKER_MODULE_NOT_OPEN java.base/java.util");return field;}catch(NoSuchFieldException error){throw fail("JDK_FIELD_LAYOUT");}}

    /** Advance a disposable copy, never the restored actor/world generator. Compare against
     * an independent 48-bit reference implementation, including Gaussian cache consumption. */
    public static String probe(State state){
        Random copy=new Random(0);restore(copy,state);Reference expected=new Reference(state);List<Object> values=new ArrayList<>();
        for(int i=0;i<128;i++){
            Object actual,value;switch(i%8){
                case 0->{actual=copy.nextInt();value=expected.next(32);}
                case 1->{int bound=new int[]{1,2,3,7,16,31,1000,1073741825}[(i/8)%8];actual=copy.nextInt(bound);value=expected.bounded(bound);}
                case 2->{actual=copy.nextLong();value=((long)expected.next(32)<<32)+expected.next(32);}
                case 3->{actual=Float.floatToRawIntBits(copy.nextFloat());value=Float.floatToRawIntBits(expected.next(24)/((float)(1<<24)));}
                case 4->{actual=Double.doubleToRawLongBits(copy.nextDouble());value=Double.doubleToRawLongBits(expected.doubled());}
                case 5->{actual=copy.nextBoolean();value=expected.next(1)!=0;}
                case 6->{byte[] bytes=new byte[7],reference=new byte[7];copy.nextBytes(bytes);expected.bytes(reference);actual=HexFormat.of().formatHex(bytes);value=HexFormat.of().formatHex(reference);}
                default->{actual=Double.doubleToRawLongBits(copy.nextGaussian());value=Double.doubleToRawLongBits(expected.gaussian());}
            }
            if(!actual.equals(value))throw fail("SEQUENCE_MISMATCH draw="+i);values.add(actual);
        }
        if(!expected.state().equals(capture(copy)))throw fail("PROBE_FINAL_STATE_MISMATCH");return CombatSnapshotIO.hash(Map.of("draws",values));
    }
    private static final class Reference {
        long seed;boolean cached;double gaussian;
        Reference(State state){seed=state.seed48;cached=state.gaussianCached;gaussian=Double.longBitsToDouble(state.gaussianBits);}
        int next(int bits){seed=(seed*MULTIPLIER+11)&MASK;return (int)(seed>>>(48-bits));}
        int bounded(int bound){int r=next(31),m=bound-1;if((bound&m)==0)return (int)((bound*(long)r)>>31);for(int u=r;u-(r=u%bound)+m<0;u=next(31)){}return r;}
        double doubled(){return (((long)next(26)<<27)+next(27))*0x1.0p-53;}
        void bytes(byte[] bytes){for(int i=0;i<bytes.length;){int random=next(32),n=Math.min(bytes.length-i,4);for(int j=0;j<n;j++){bytes[i++]=(byte)random;random>>=8;}}}
        double gaussian(){if(cached){cached=false;return gaussian;}double x,y,s;do{x=2*doubled()-1;y=2*doubled()-1;s=x*x+y*y;}while(s>=1 || s==0);double m=StrictMath.sqrt(-2*StrictMath.log(s)/s);gaussian=y*m;cached=true;return x*m;}
        State state(){return new State(seed,cached,Double.doubleToRawLongBits(gaussian));}
    }
    private static IllegalStateException fail(String reason){return new IllegalStateException("RANDOM_STATE_"+reason);}
}
