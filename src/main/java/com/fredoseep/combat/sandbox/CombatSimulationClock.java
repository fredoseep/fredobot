package com.fredoseep.combat.sandbox;

import net.minecraft.util.Util;
import java.util.Map;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Child-process clock adapter. Only explicit owner-thread scopes see virtual time;
 * chunk/background threads and all code outside a scope retain the original supplier. */
public final class CombatSimulationClock implements AutoCloseable {
    public static final long TICK_NANOS=50_000_000L;
    private static CombatSimulationClock active;
    private final Thread owner=Thread.currentThread();
    private final LongSupplier previous,adapter;
    private final long origin;
    private long ticks,nanos;
    private int depth;
    private boolean closed,restored;
    private List<Long> tape;private int tapeIndex;private LongConsumer recorder;
    public CombatSimulationClock(long origin){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        this.origin=this.nanos=origin;
        synchronized(CombatSimulationClock.class){if(active!=null)throw fail("ALREADY_INSTALLED");previous=Util.nanoTimeSupplier;if(previous==null)throw fail("HOST_SUPPLIER_MISSING");adapter=()->Thread.currentThread()==owner && depth>0?sampleTime():previous.getAsLong();Util.nanoTimeSupplier=adapter;active=this;}
    }
    public static long capturedOrigin(Map<String,Object> snapshot){
        if(!(snapshot.get("captureClock") instanceof Map<?,?> clock) || !"fredobot-capture-clock/1".equals(clock.get("schema")) || !(clock.get("monotonicNanos") instanceof Number n) || !(n instanceof Long || n instanceof Integer))throw fail("SNAPSHOT_CLOCK_MISSING");return n.longValue();
    }
    private long sampleTime(){long value=nanos;if(tape!=null){if(tapeIndex>=tape.size())throw fail("OBSERVED_TIME_TAPE_EXHAUSTED");value=tape.get(tapeIndex++);}if(recorder!=null)recorder.accept(value);return value;}
    public void observedFrame(long tickOffset,long observedNanos){check();if(depth!=0 || tickOffset<ticks || observedNanos<nanos)throw fail("OBSERVED_TIME_ORDER");ticks=tickOffset;nanos=observedNanos;}
    public ObservedScope observedScope(List<?> samples){check();if(depth!=0 || tape!=null || recorder!=null || samples.size()>128)throw fail("OBSERVED_TIME_SCOPE");tape=samples.stream().map(v->((Number)v).longValue()).toList();tapeIndex=0;depth++;return new ObservedScope();}
    /** Native regression uses its owned clock as a read-tape recorder; never source clock replacement. */
    public ObservedScope recordingScope(LongConsumer consumer){check();if(depth!=0 || tape!=null || recorder!=null)throw fail("OBSERVED_TIME_SCOPE");recorder=consumer;depth++;return new ObservedScope();}
    public final class ObservedScope implements AutoCloseable {
        private boolean done;
        @Override public void close(){if(done)return;check();if(depth!=1)throw fail("OBSERVED_TIME_SCOPE_ORDER");boolean mismatch=tape!=null && tapeIndex!=tape.size();int used=tapeIndex,total=tape==null?0:tape.size();tape=null;recorder=null;depth--;done=true;if(mismatch)throw fail("OBSERVED_TIME_TAPE_UNUSED used="+used+" total="+total);}
    }
    public long originNanos(){return origin;}
    public long ticks(){check();return ticks;}
    public long nowNanos(){check();return nanos;}
    public long nowMillis(){return nowNanos()/1_000_000L;}
    public Scope enter(){check();depth++;return new Scope(depth);}
    public void advanceTicks(long count){check();if(count<0)throw fail("NEGATIVE_TICKS");long updatedTicks,updatedNanos;try{updatedTicks=Math.addExact(ticks,count);updatedNanos=Math.addExact(origin,Math.multiplyExact(updatedTicks,TICK_NANOS));}catch(ArithmeticException error){throw fail("TIME_OVERFLOW");}ticks=updatedTicks;nanos=updatedNanos;}
    void resetValidationProbe(){check();if(depth!=0)throw fail("RESET_INSIDE_SCOPE");ticks=0;nanos=origin;}
    public void requireOrigin(long expected){check();if(origin!=expected || ticks!=0 || nanos!=origin)throw fail("ORIGIN_MISMATCH");}
    private void check(){if(Thread.currentThread()!=owner)throw fail("OWNER_THREAD_REQUIRED");if(closed)throw fail("CLOSED");if(Util.nanoTimeSupplier!=adapter)throw fail("SUPPLIER_REPLACED");}
    public final class Scope implements AutoCloseable {
        private final int enteredDepth;private boolean done;
        private Scope(int depth){enteredDepth=depth;}
        @Override public void close(){if(done)return;check();if(depth!=enteredDepth)throw fail("SCOPE_ORDER");depth--;done=true;}
    }
    @Override public void close(){
        if(closed)return;check();if(depth!=0)throw fail("SCOPE_STILL_OPEN");
        synchronized(CombatSimulationClock.class){Util.nanoTimeSupplier=previous;active=null;closed=true;restored=true;}
    }
    public boolean cleanupVerified(){return closed && restored && Util.nanoTimeSupplier==previous;}
    private static IllegalStateException fail(String reason){return new IllegalStateException("SIMULATION_CLOCK_"+reason);}
}
