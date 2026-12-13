package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.CombatObjectiveRoutes;
import com.fredoseep.combat.sandbox.CombatSnapshotCapture;
import com.fredoseep.testing.CreativeTestContext;
import com.fredoseep.testing.CreativeWorldScenario;
import com.fredoseep.testing.TestBatch;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.EntityPositionS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Runs the shared route advisory, then verifies the chosen walk in a disposable world. */
public final class LiveRouteAdvisoryScenario implements CreativeWorldScenario {
    private enum Setup { WAIT_PLAYER, WAIT_TERRAIN, WAIT_SKELETONS, WAIT_SURVIVAL }
    private record Readiness(List<String> missingChunks,List<Integer> missingSkeletons) {}
    private final List<UUID> skeletons=List.of(UUID.randomUUID(),UUID.randomUUID());
    private CompletableFuture<Map<String,Object>> result;
    private CompletableFuture<Readiness> ready;
    private LiveAdvisoryWalk execution;
    private Map<String,Object> prediction,firstPrediction,firstExecution;
    private CompletableFuture<Void> stagedBlocker;
    private boolean replanning;
    private Setup setup=Setup.WAIT_PLAYER;
    private Vec3d origin;
    private Readiness observed;
    private long deadline,nextPoll,nextSummon;
    private int summonAttempts;

    private final boolean transientBlocker;
    private CompletableFuture<Void> clearedBlocker;

    public LiveRouteAdvisoryScenario(){this(false);}

    public LiveRouteAdvisoryScenario(boolean transientBlocker){this.transientBlocker=transientBlocker;}

    @Override public String name(){return transientBlocker?"combat_route_clear":"combat_route_shadow";}
    @Override public boolean tickWhilePaused(){return true;}

    @Override public void start(CreativeTestContext c){
        c.command("/difficulty normal");
        c.command("/gamerule doMobSpawning false");
        c.command("/time set midnight");
        c.command("/gamerule doDaylightCycle false");
        // Use the actual spawn platform of this superflat world, not potentially unloaded (0,0).
        phase(c,Setup.WAIT_PLAYER,"路线旁路：等待玩家在出生点落地",30);
    }

    private void phase(CreativeTestContext c,Setup next,String message,int seconds){
        setup=next;
        c.phase(message);
        deadline=System.nanoTime()+seconds*1_000_000_000L;
        nextPoll=0;
    }

    private void summon(CreativeTestContext c,List<Integer> missing){
        for(int index:missing){
            var delta=index==0?new Vec3d(2.25,0,0):new Vec3d(5,0,10.5);
            var at=origin.add(delta);
            c.command("/summon minecraft:skeleton "+at.x+" "+at.y+" "+at.z+" {UUID:"
                    +PacketCombatScenario.uuidNbt(skeletons.get(index))
                    +",NoAI:1b,PersistenceRequired:1b,HandItems:[{id:\"minecraft:bow\",Count:1b},{}]}");
        }
        summonAttempts++;
        nextSummon=System.nanoTime()+2_000_000_000L;
    }

    private void prepare(CreativeTestContext c){
        var client=c.client;
        var player=client.player;
        if(player==null)return;
        long now=System.nanoTime();
        if(now>deadline){
            var pos=player.getPos();
            c.complete(TestBatch.Outcome.ERROR,"ROUTE_ADVISORY_FIXTURE_SETUP_TIMEOUT",Map.ofEntries(
                    Map.entry("setup",setup.name()),Map.entry("playerPosition",List.of(pos.x,pos.y,pos.z)),
                    Map.entry("origin",origin==null?List.of():List.of(origin.x,origin.y,origin.z)),
                    Map.entry("onGround",player.isOnGround()),Map.entry("creative",player.abilities.creativeMode),
                    Map.entry("sneaking",player.isSneaking()),Map.entry("window",client.currentScreen==null?"none":client.currentScreen.getClass().getSimpleName()),
                    Map.entry("readinessPending",ready!=null&&!ready.isDone()),
                    Map.entry("terrainChecked",observed!=null),Map.entry("summonAttempts",summonAttempts),
                    Map.entry("missingChunks",observed==null?List.of():observed.missingChunks()),
                    Map.entry("missingSkeletons",observed==null?List.of():observed.missingSkeletons())));
            return;
        }
        if(setup==Setup.WAIT_PLAYER){
            if(!player.isOnGround() || client.currentScreen!=null)return;
            origin=player.getPos();
            phase(c,Setup.WAIT_TERRAIN,"路线旁路：等待出生点周围区块就绪",45);
            return;
        }
        if(setup==Setup.WAIT_SURVIVAL){
            if(player.abilities.creativeMode || !player.isOnGround() || client.currentScreen!=null)return;
            if(player.getPos().squaredDistanceTo(origin)>.04){
                var pos=player.getPos();
                c.complete(TestBatch.Outcome.ERROR,"ROUTE_ADVISORY_FIXTURE_PLAYER_MOVED",
                        Map.of("position",List.of(pos.x,pos.y,pos.z),"origin",List.of(origin.x,origin.y,origin.z)));
                return;
            }
            c.phase("路线旁路：暂停并采集快照");
            result=LiveCombatRouteAdvisory.startFixture(client,origin.add(7,0,0),()->captureFixture(c),c::phase);
            return;
        }
        if(ready==null){
            if(now>=nextPoll){ready=fixtureReady(c);nextPoll=now+250_000_000L;}
            return;
        }
        if(!ready.isDone())return;
        observed=ready.join();
        ready=null;
        if(!observed.missingChunks().isEmpty())return;
        if(setup==Setup.WAIT_TERRAIN){
            c.command("/replaceitem entity @s armor.chest minecraft:iron_chestplate{Unbreakable:1b} 1");
            c.command("/effect give @s minecraft:resistance 120 3 true");
            phase(c,Setup.WAIT_SKELETONS,"路线旁路：召唤并确认两只骷髅",15);
            summon(c,List.of(0,1));
        }else if(observed.missingSkeletons().isEmpty()){
            c.command("/gamemode survival");
            phase(c,Setup.WAIT_SURVIVAL,"路线旁路：等待生存模式同步",10);
        }else if(now>=nextSummon && summonAttempts<3){
            summon(c,observed.missingSkeletons());
        }
    }

    @Override public void tick(CreativeTestContext c){
        if(c.done())return;
        if(execution!=null){
            if(stagedBlocker!=null && stagedBlocker.isCompletedExceptionally()){
                try{stagedBlocker.join();}
                catch(CompletionException failure){
                    execution.close();
                    c.complete(TestBatch.Outcome.ERROR,"ROUTE_BLOCKER_SETUP_FAILED",
                            Map.of("error",failure.getCause().toString(),"prediction",prediction));
                    return;
                }
            }
            if(clearedBlocker!=null && clearedBlocker.isCompletedExceptionally()){
                try{clearedBlocker.join();}
                catch(CompletionException failure){
                    execution.close();
                    c.complete(TestBatch.Outcome.ERROR,"ROUTE_BLOCKER_CLEAR_FAILED",
                            details(Map.of("error",failure.getCause().toString(),"prediction",prediction)));
                    return;
                }
            }
            if(transientBlocker && clearedBlocker==null && stagedBlocker!=null && stagedBlocker.isDone()
                    && execution.confirmedBlocker(skeletons.get(1))){
                clearedBlocker=placeBlocker(c,origin.add(5,0,10.5),true);
                c.phase("路线实走：确认堵路后，测试骷髅让开");
            }
            var actual=execution.tick(c.client);
            if(actual!=null){
                finishLeg(c,actual);
            }else if(!replanning && stagedBlocker==null){
                var at=execution.takeBlockerPlacement();
                if(at!=null){
                    stagedBlocker=placeBlocker(c,at,false);
                    c.phase("路线实走：测试骷髅进入前方路段");
                }
            }
            return;
        }
        if(result==null){prepare(c);return;}
        if(!result.isDone())return;
        if(result.isCancelled()){
            c.complete(TestBatch.Outcome.CANCELLED,"ROUTE_ADVISORY_CANCELLED",details(Map.of()));
            return;
        }
        try{
            var output=result.join();
            var report=(Map<?,?>)output.get("report");
            var rows=(List<?>)report.get("candidates");
            var routeIds=rows.stream().map(row->((Map<?,?>)row).get("route")).distinct().toList();
            boolean compared="ROUTE_SELECTED".equals(report.get("status")) && (replanning
                    ? routeIds.stream().anyMatch(LiveRouteAdvisoryScenario::detour)
                    : rows.size()==5 && routeIds.equals(List.of("DIRECT",
                    CombatObjectiveRoutes.FUSION_LEFT,CombatObjectiveRoutes.FUSION_RIGHT)));
            if(!compared){
                c.complete(replanning?TestBatch.Outcome.MISMATCH:TestBatch.Outcome.ERROR,
                        replanning?"LIVE_REPLAN_NO_DETOUR":"LIVE_ADVISORY_FIXTURE_INCOMPLETE",details(output));
                return;
            }
            if(!"NONE".equals(report.get("selectedPush")) || !detour(report.get("selectedRoute"))){
                c.complete(replanning?TestBatch.Outcome.MISMATCH:TestBatch.Outcome.SKIP,
                        "LIVE_REPLAN_FIXTURE_REQUIRES_NO_ATTACK_DETOUR",details(output));
                return;
            }
            if(replanning){
                var snapshotContext=(Map<?,?>)output.get("snapshotContext");
                var stopped=position(firstExecution.get("stopPosition"));
                if(stopped.squaredDistanceTo(position(snapshotContext.get("position")))>.0144){
                    c.complete(TestBatch.Outcome.MISMATCH,"LIVE_REPLAN_START_DRIFTED",details(output));
                    return;
                }
            }
            prediction=output;
            execution=new LiveAdvisoryWalk(c.client,output,skeletons);
            c.phase(replanning?"路线重算：实走新绕行":"路线实走：执行首条绕行");
        }catch(CompletionException failure){
            c.complete(TestBatch.Outcome.ERROR,"LIVE_ADVISORY_FIXTURE_FAILED",details(Map.of("error",failure.getCause().toString())));
        }
    }

    private static Vec3d position(Object encoded){
        var pos=(List<?>)encoded;
        return new Vec3d(((Number)pos.get(0)).doubleValue(),((Number)pos.get(1)).doubleValue(),
                ((Number)pos.get(2)).doubleValue());
    }

    private static boolean detour(Object id){
        return CombatObjectiveRoutes.FUSION_LEFT.equals(id) || CombatObjectiveRoutes.FUSION_RIGHT.equals(id);
    }

    private Map<String,Object> details(Map<String,Object> last){
        var out=new LinkedHashMap<>(last);
        out.put("mode",transientBlocker?"FIXTURE_BLOCKER_CLEAR":"FIXTURE_BLOCKER_REPLAN");
        if(firstPrediction!=null)out.put("firstPrediction",firstPrediction);
        if(firstExecution!=null)out.put("firstExecution",firstExecution);
        return out;
    }

    private void finishLeg(CreativeTestContext c,Map<String,Object> actual){
        String status=(String)actual.get("status");
        if(transientBlocker){
            var out=details(prediction);
            out.put("execution",actual);
            boolean clearApplied=clearedBlocker!=null && clearedBlocker.isDone() && !clearedBlocker.isCompletedExceptionally();
            out.put("fixtureClearApplied",clearApplied);
            boolean passed=clearApplied && "ARRIVED".equals(status) && Boolean.TRUE.equals(actual.get("matched"))
                    && ((Number)actual.get("blockerClearEvents")).intValue()>0;
            var outcome=switch(status){
                case "CONTROL_INTERRUPTED", "WORLD_CHANGED" -> TestBatch.Outcome.CANCELLED;
                case "TELEMETRY_TIMEOUT", "TELEMETRY_OVERFLOW", "STALE_START" -> TestBatch.Outcome.ERROR;
                default -> passed?TestBatch.Outcome.PASS:TestBatch.Outcome.MISMATCH;
            };
            c.complete(outcome,passed?"LIVE_ROUTE_RESUMED_WITHOUT_REPLAN":
                    "LIVE_ROUTE_CLEAR_"+status,out);
            return;
        }
        if(!replanning && status.equals("BLOCKER_STOPPED")){
            firstPrediction=prediction;
            firstExecution=actual;
            String observed=(String)actual.get("observedBlockerId");
            if(stagedBlocker==null || !skeletons.get(1).toString().equals(observed)){
                c.complete(TestBatch.Outcome.MISMATCH,"LIVE_ROUTE_UNEXPECTED_BLOCKER",details(prediction));
                return;
            }
            UUID blocker=UUID.fromString(observed);
            execution=null;
            replanning=true;
            var server=c.client.getServer();
            var id=c.client.player.getUuid();
            c.phase("路线重算：已停稳，重新采集当前快照");
            result=LiveCombatRouteAdvisory.startFixture(c.client,origin.add(7,0,0),
                    ()->CombatSnapshotCapture.requestRouteAdvisoryFixture(server,id,skeletons),c::phase,blocker);
            return;
        }
        var out=details(prediction);
        out.put("execution",actual);
        boolean matched=replanning && Boolean.TRUE.equals(actual.get("matched"))
                && ((Number)prediction.get("snapshotTick")).longValue()>((Number)firstPrediction.get("snapshotTick")).longValue();
        var outcome=switch(status){
            case "CONTROL_INTERRUPTED", "WORLD_CHANGED" -> TestBatch.Outcome.CANCELLED;
            case "TELEMETRY_TIMEOUT", "TELEMETRY_OVERFLOW", "STALE_START" -> TestBatch.Outcome.ERROR;
            default -> matched?TestBatch.Outcome.PASS:TestBatch.Outcome.MISMATCH;
        };
        c.complete(outcome,matched?"LIVE_ROUTE_REPLANNED_AND_EXECUTED":
                !replanning && status.equals("ARRIVED")?"LIVE_ROUTE_BLOCKER_NOT_CONFIRMED":
                replanning && status.equals("BLOCKER_STOPPED")?"LIVE_REPLAN_BLOCKED_AGAIN":"LIVE_ROUTE_"+status,out);
    }

    private CompletableFuture<Void> placeBlocker(CreativeTestContext c,Vec3d at,boolean syncClear){
        var server=c.client.getServer();
        var done=new CompletableFuture<Void>();
        var playerId=c.client.player.getUuid();
        server.execute(()->{
            try{
                if(done.isCancelled())return;
                var world=server.getWorld(World.OVERWORLD);
                if(world==null || !(world.getEntity(skeletons.get(1)) instanceof SkeletonEntity blocker) || !blocker.isAlive())
                    throw new IllegalStateException("ROUTE_BLOCKER_NOT_FOUND");
                // Only move an entity created by this disposable fixture.
                blocker.refreshPositionAndAngles(at.x,at.y,at.z,blocker.yaw,blocker.pitch);
                blocker.setVelocity(Vec3d.ZERO);
                if(syncClear){
                    // Apply the real server position without waiting for the periodic tracker update.
                    var player=server.getPlayerManager().getPlayer(playerId);
                    if(player==null)throw new IllegalStateException("ROUTE_BLOCKER_PLAYER_NOT_FOUND");
                    player.networkHandler.sendPacket(new EntityPositionS2CPacket(blocker));
                }
                done.complete(null);
            }catch(Exception failure){done.completeExceptionally(failure);}
        });
        return done;
    }

    private CompletableFuture<Readiness> fixtureReady(CreativeTestContext c){
        var server=c.client.getServer();
        var center=new BlockPos(origin);
        var pending=new CompletableFuture<Readiness>();
        server.execute(()->{
            try{
                var world=server.getWorld(World.OVERWORLD);
                if(world==null)throw new IllegalStateException("ROUTE_ADVISORY_TEST_WORLD_MISSING");
                List<String> chunks=new ArrayList<>();
                List<Integer> mobs=new ArrayList<>();
                // Match the actual snapshot's 24-block horizontal halo.
                for(int x=(center.getX()-24)>>4;x<=(center.getX()+24)>>4;x++)
                    for(int z=(center.getZ()-24)>>4;z<=(center.getZ()+24)>>4;z++)
                        if(world.getChunkManager().getWorldChunk(x,z)==null)chunks.add(x+","+z);
                for(int i=0;i<skeletons.size();i++)
                    if(!(world.getEntity(skeletons.get(i)) instanceof SkeletonEntity))mobs.add(i);
                pending.complete(new Readiness(List.copyOf(chunks),List.copyOf(mobs)));
            }catch(Exception failure){pending.completeExceptionally(failure);}
        });
        return pending;
    }

    private CompletableFuture<Map<String,Object>> captureFixture(CreativeTestContext c){
        var server=c.client.getServer();
        UUID player=c.client.player.getUuid();
        var staged=new CompletableFuture<Void>();
        server.execute(()->{
            try{
                var world=server.getWorld(World.OVERWORLD);
                var first=world.getEntity(skeletons.get(0));
                var second=world.getEntity(skeletons.get(1));
                if(!(first instanceof SkeletonEntity a) || !(second instanceof SkeletonEntity b))
                    throw new IllegalStateException("ROUTE_ADVISORY_TEST_SKELETONS_MISSING");
                // Only entities created in the disposable test world are armed here; no source tick
                // runs before the paused advisory checkpoint is captured.
                for(var actor:List.of(a,b)){
                    actor.equipStack(EquipmentSlot.MAINHAND,ItemStack.EMPTY);
                    actor.equipStack(EquipmentSlot.OFFHAND,ItemStack.EMPTY);
                    actor.setAiDisabled(false);
                    // Isolate occupancy from shooting and wander. These actors exist only in this test world.
                    Objects.requireNonNull(actor.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED)).setBaseValue(0);
                    Objects.requireNonNull(actor.getAttributeInstance(EntityAttributes.GENERIC_FOLLOW_RANGE)).setBaseValue(.1);
                }
                staged.complete(null);
            }catch(Exception failure){staged.completeExceptionally(failure);}
        });
        return staged.thenCompose(ignored->CombatSnapshotCapture.requestRouteAdvisoryFixture(server,player,skeletons));
    }

    @Override public void close(CreativeTestContext c){
        if(stagedBlocker!=null)stagedBlocker.cancel(false);
        if(clearedBlocker!=null)clearedBlocker.cancel(false);
        if(execution!=null)execution.close();
        if(result!=null && !result.isDone())LiveCombatRouteAdvisory.stop(c.client);
    }
}
