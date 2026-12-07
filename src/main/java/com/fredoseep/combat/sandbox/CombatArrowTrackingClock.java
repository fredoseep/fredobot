package com.fredoseep.combat.sandbox;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.server.world.ServerWorld;

/** Worker-owned counterpart of the vanilla pre-entity network tracking phase.
 * Native tracking acknowledges dirty flags; no scalar patch or source write is used.
 * Packets are discarded, and neither entity physics nor a complete world tick is run. */
public final class CombatArrowTrackingClock {
    private final ServerWorld world;
    private final Map<UUID,Entry> entries=new LinkedHashMap<>();
    private long tick,calls;
    private record Entry(ArrowEntity arrow,EntityTrackerEntry tracker){}
    public CombatArrowTrackingClock(ServerWorld world,long initialTick){requireWorker();this.world=world;tick=initialTick;}
    public void add(ArrowEntity arrow){
        requireWorker();if(arrow.world!=world || arrow.removed || entries.containsKey(arrow.getUuid()) || entries.size()>=8)throw fail("BINDING");
        EntityTrackerEntry tracker=new EntityTrackerEntry(world,arrow,arrow.getType().getTrackTickInterval(),arrow.getType().alwaysUpdateVelocity(),packet->{});entries.put(arrow.getUuid(),new Entry(arrow,tracker));
    }
    public void advanceTo(long next){
        requireWorker();if(next<tick || next-tick>40)throw fail("ORDER");
        while(tick<next){tick++;for(Entry entry:entries.values())if(!entry.arrow.removed && world.getEntity(entry.arrow.getUuid())==entry.arrow){var worldRng=CombatRandomState.capture(world.random);var arrowRng=CombatArrowLaunchCapture.random(entry.arrow);entry.tracker.tick();calls++;if(!worldRng.equals(CombatRandomState.capture(world.random)) || !arrowRng.equals(CombatArrowLaunchCapture.random(entry.arrow)))throw fail("RNG_CONSUMED");}}
    }
    public long calls(){return calls;}
    private static void requireWorker(){if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ARROW_TRACKING_"+reason);}
}
