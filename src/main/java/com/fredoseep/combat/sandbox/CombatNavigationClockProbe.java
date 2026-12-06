package com.fredoseep.combat.sandbox;

import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.ai.pathing.MobNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Util;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vec3i;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Exercises only an unregistered NoAI fixture's timeout/recalculation guards. Never
 * ticks navigation, searches a path, moves an actor, or operates on a snapshot entity. */
public final class CombatNavigationClockProbe {
    private CombatNavigationClockProbe(){}
    public static Map<String,Object> validate(ServerWorld world,CombatSimulationClock clock){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");clock.requireOrigin(clock.originNanos());
        long worldTime=world.getTime(),dayTime=world.getTimeOfDay();SkeletonEntity fixture=new SkeletonEntity(EntityType.SKELETON,world);fixture.setAiDisabled(true);Probe navigation=new Probe(fixture,world);long origin=clock.nowMillis();
        try{
            try(var scope=clock.enter()){
                if(Util.getMeasuringTimeNano()!=clock.originNanos() || Util.getMeasuringTimeMs()!=origin)throw fail("UTIL_CLOCK_NOT_BOUND");
                navigation.configure(origin-37,19,1000);navigation.sample();if(navigation.elapsed()!=56 || navigation.last()!=origin)throw fail("SOURCE_OFFSET_LOST");
                navigation.sample();if(navigation.elapsed()!=56)throw fail("FROZEN_TIME_ADVANCED");
                clock.advanceTicks(1);navigation.sample();if(navigation.elapsed()!=56+clock.nowMillis()-origin || navigation.last()!=clock.nowMillis())throw fail("TICK_NOT_50MS");
                navigation.configure(clock.nowMillis(),299,100);navigation.sample();if(navigation.isIdle())throw fail("PREMATURE_TIMEOUT");clock.advanceTicks(1);navigation.sample();if(!navigation.isIdle())throw fail("TIMEOUT_NOT_TRIGGERED");
                navigation.configure(clock.nowMillis(),0,1000);navigation.tickDeadline();if(!navigation.isIdle())throw fail("NAVIGATION_TICK_DEADLINE_CHANGED");
                navigation.recalcGuard(worldTime-19);if(!navigation.shouldRecalculatePath())throw fail("WORLD_TICK_GUARD_LOST");navigation.recalcGuard(worldTime-21);if(navigation.shouldRecalculatePath())throw fail("WORLD_TICK_GUARD_CHANGED");
                if(world.getTime()!=worldTime || world.getTimeOfDay()!=dayTime || !fixture.isAiDisabled() || fixture.age!=0)throw fail("FIXTURE_STATE_ADVANCED");
            }
        }finally{clock.resetValidationProbe();}
        clock.requireOrigin(clock.originNanos());
        return Map.ofEntries(Map.entry("nativeTimeoutGuardVerified",true),Map.entry("nativeTickGuardVerified",true),Map.entry("nativeWorldTickGuardVerified",true),Map.entry("fixtureNavigationCalls",8),Map.entry("fixtureEntityTicks",0),Map.entry("snapshotEntityTicks",0),Map.entry("snapshotNavigationCalls",0),Map.entry("probeClockResetVerified",true));
    }
    private static final class Probe extends MobNavigation {
        Probe(MobEntity entity,ServerWorld world){super(entity,world);}
        void configure(long last,long elapsed,double timeout){currentPath=new Path(new ArrayList<>(List.of(new PathNode(1,4,1))),new BlockPos(1,4,1),true);lastNodePosition=new Vec3i(1,4,1);lastActiveTickMs=last;currentNodeMs=elapsed;currentNodeTimeout=timeout;tickCount=0;pathStartTime=0;pathStartPos=new Vec3d(1.5,4,1.5);}
        void sample(){checkTimeouts(new Vec3d(1.5,4,1.5));}
        long elapsed(){return currentNodeMs;}long last(){return lastActiveTickMs;}
        void tickDeadline(){tickCount=101;sample();}
        void recalcGuard(long previous){lastRecalculateTime=previous;shouldRecalculate=false;recalculatePath();}
    }
    private static IllegalStateException fail(String reason){return new IllegalStateException("NAVIGATION_CLOCK_PROBE_"+reason);}
}
