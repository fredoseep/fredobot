package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.map;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.level.ServerWorldProperties;

/** Bounded prediction from an initial snapshot, with a separate worker-only diagnostic entry point. */
public final class CombatScriptedTrial {
    private CombatScriptedTrial(){}
    public static final int SCRIPT_TICKS=40;
    static double strafeAt(int index){return index>=4 && index<14?.2:0.0;}
    public static List<Double> defaultScript(){
        List<Double> script=new ArrayList<>();
        for(int tick=0;tick<SCRIPT_TICKS;tick++)script.add(strafeAt(tick));
        return List.copyOf(script);
    }
    public static Map<String,Object> verify(Map<String,Object> snapshot)throws Exception{
        Object raw=snapshot.get("observedMobTrace");
        if(!(raw instanceof Map<?,?>))return Map.of();
        Map<String,Object> journal=map(raw);
        if(!CombatDuplexReport.scheduledFeedback(journal) || !journal.containsKey("initialPlayerMetadata"))return Map.of();
        return predict(journal,defaultScript());
    }
    public static Map<String,Object> predict(Map<String,Object> checkpoint,List<Double> inputs)throws Exception{
        return runFromCheckpoint(checkpoint,inputs,null,null,null);
    }
    static Map<String,Object> predictSample(Map<String,Object> checkpoint,List<Double> inputs,long sampleSeed)throws Exception{
        return runFromCheckpoint(checkpoint,inputs,null,sampleSeed,null);
    }

    static Map<String,Object> predictApproachSample(Map<String,Object> checkpoint,long sampleSeed,boolean reactive)throws Exception{
        return runFromCheckpoint(checkpoint,Collections.nCopies(CombatDodgeSweep.HORIZON_TICKS,0.0),null,sampleSeed,new CombatReactiveDodge(reactive));
    }

    static Map<String,Object> predictOrbitSample(Map<String,Object> checkpoint,long sampleSeed)throws Exception{
        return runFromCheckpoint(checkpoint,Collections.nCopies(CombatDodgeSweep.HORIZON_TICKS,0.0),null,sampleSeed,new CombatReactiveDodge(true,true));
    }

    static Map<String,Object> predictOrbitCounterSample(Map<String,Object> checkpoint,long sampleSeed)throws Exception{
        return runFromCheckpoint(checkpoint,Collections.nCopies(CombatDodgeSweep.HORIZON_TICKS,0.0),null,sampleSeed,new CombatReactiveDodge(true,true,true));
    }

    static Map<String,Object> predictBranchSample(Map<String,Object> checkpoint,long sampleSeed,CombatDodgeBranch branch)throws Exception{
        return runFromCheckpoint(checkpoint,Collections.nCopies(CombatDodgeSweep.HORIZON_TICKS,0.0),null,sampleSeed,new CombatReactiveDodge(branch));
    }

    static Map<String,Object> predictObjectiveSample(Map<String,Object> checkpoint,long seed,CombatObjectiveRoutes.Walking walking)throws Exception{
        return runFromCheckpoint(checkpoint,Collections.nCopies(CombatDodgeSweep.HORIZON_TICKS,0.0),null,seed,new CombatReactiveDodge(walking));
    }

    static Map<String,Object> replayObservedLaunchInputs(Map<String,Object> checkpoint,CombatObservedLaunchReplay.Plan replay)throws Exception{
        return runFromCheckpoint(checkpoint,defaultScript(),Objects.requireNonNull(replay),null,null);
    }
    private static Map<String,Object> runFromCheckpoint(Map<String,Object> checkpoint,List<Double> inputs,
                                                       CombatObservedLaunchReplay.Plan replay,Long sampleSeed,CombatReactiveDodge controller)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        List<Double> script=List.copyOf(inputs);
        if(script.isEmpty() || script.size()>(sampleSeed==null?SCRIPT_TICKS:CombatDodgeSweep.HORIZON_TICKS) || script.stream().anyMatch(v->!Double.isFinite(v) || Math.abs(v)>.5))throw fail("SCRIPT_LIMIT");
        // These fields are outside the compressed future frames. Do not expand the observation tape.
        Map<String,Object> initial=map(checkpoint.get("initial")),start=new LinkedHashMap<>();
        for(String key:List.of("playerCapture","initialPlayerState","initialPlayerDamage","initialHandlerState","initialPlayerMetadata","mobs"))start.put(key,Objects.requireNonNull(checkpoint.get(key),key));
        if(checkpoint.containsKey("initialMobTickHead"))
            start.put("initialMobTickHead",Objects.requireNonNull(checkpoint.get("initialMobTickHead")));
        CombatShadowTerrain terrain=CombatShadowTerrain.restore(initial);
        if(controller!=null && controller.followsObjective())terrain=controller.objectiveWalking().terrain(terrain);
        try(var server=new CombatShadowServerWorld(initial,terrain)){
            CombatObservedMobReplay.prepare(server,initial);
            var context=server.scriptedClientContext(start);
            UUID id=UUID.fromString((String)map(start.get("initialPlayerState")).get("uuid"));
            try(var clientWorld=new CombatShadowServerWorld(initial,terrain);var client=clientWorld.openDuplexClient(context,id)){
                return server.runScriptedCombat(initial,Map.copyOf(start),script,terrain.bounds(),client.player(),replay,sampleSeed,controller);
            }
        }
    }

    static Map<String,Object> run(ServerWorld world,CombatSimulationClock clock,Map<String,Object> initial,
                                  Map<String,Object> start,List<Double> script,int[] bounds,ServerPlayerEntity client,CombatObservedLaunchReplay.Plan replay,Long sampleSeed,CombatReactiveDodge controller)throws Exception{
        ServerPlayerEntity player=CombatPlayerCombatState.player(world,map(start.get("initialPlayerState")));
        if(client.world==world || !player.isAlive() || player.hasVehicle() || player.isSprinting() || player.isSneaking())throw fail("PLAYER_PROFILE");
        List<SkeletonEntity> mobs=new ArrayList<>();
        Set<UUID> shooters=new HashSet<>();
        for(Object raw:(List<?>)start.get("mobs")){
            UUID id=UUID.fromString((String)raw);Entity entity=world.getEntity(id);
            if(!(entity instanceof SkeletonEntity mob) || !shooters.add(id))throw fail("MOB_BINDING");
            mobs.add(mob);
        }
        if(mobs.size()!=2)throw fail("MOB_PROFILE");
        UUID mobAtCapture=start.containsKey("initialMobTickHead")?UUID.fromString((String)start.get("initialMobTickHead")):null;
        if(mobAtCapture!=null && !shooters.contains(mobAtCapture))throw fail("INITIAL_MOB_BINDING");
        mobs.sort(Comparator.<SkeletonEntity>comparingInt(mob->mob.getUuid().equals(mobAtCapture)?0:1).thenComparing(Entity::getUuid));
        for(Entity entity:world.iterateEntities())if(entity!=player && !shooters.contains(entity.getUuid()))throw fail("EXTRA_INITIAL_ACTOR");
        Set<Long> tickets=new HashSet<>();
        Set<UUID> registeredArrows=new HashSet<>();
        int movementPackets=0,deliveredFeedback=0,arrowCalls=0,discarded=0,hits=0;
        List<VelocityFeedback> pending=new ArrayList<>();
        List<VelocityFeedback> feedback=new ArrayList<>();
        List<Object> trace=new ArrayList<>();
        List<Map<String,Object>> launches=new ArrayList<>(),hitEvents=new ArrayList<>(),arrowFlight=new ArrayList<>(),moveDelivery=new ArrayList<>();
        Map<String,Object> sender=initialSender(client);
        var initialPosition=client.getPos();
        double approachYaw=Math.toRadians(client.yaw);
        List<Map<String,Object>> controls=new ArrayList<>();
        var timeline=sampleSeed==null?null:new CombatDodgeArrowTimeline();
        var objective=controller==null?null:controller.objectiveWalking();
        var branchStarts=new LinkedHashMap<String,Map<String,Object>>();
        var counter=controller!=null && controller.counterEnabled()?new CombatOrbitCounter():null;
        long startTick=((Number)initial.get("worldTick")).longValue(),startDay=((Number)initial.get("worldTimeOfDay")).longValue();
        long seed=Long.parseUnsignedLong(CombatSnapshotIO.hash(initial).substring(0,16),16);
        var properties=(ServerWorldProperties)world.getLevelProperties();
        var playerTracker=new EntityTrackerEntry(world,player,player.getType().getTrackTickInterval(),player.getType().alwaysUpdateVelocity(),packet->{});
        var arrowTracking=new CombatArrowTrackingClock(world,startTick);
        try(var births=new CombatScriptedArrowBirths(world,shooters,seed,sampleSeed);
            var tap=CombatShadowPlayer.observePackets(player,packet->{
                if(packet instanceof EntityVelocityUpdateS2CPacket update && update.getId()==player.getEntityId()){
                    var emitted=new VelocityFeedback(world.getTime(),CombatPlayerTrackingState.packed(update));
                    pending.add(emitted);feedback.add(emitted);
                }
            })){
            for(SkeletonEntity mob:mobs){CombatObservedMobState.restoreInitialScalars(mob,initial);mob.setAiDisabled(false);}
            if(objective!=null)objective.prepareFixture(player,mobs);
            // The first mob's checkDespawn already ran before the source tickEntity HEAD.
            // Resume only the mob phase of that tick; the player and client start advancing next tick.
            if(mobAtCapture!=null){
                try(var scope=clock.enter()){
                    for(SkeletonEntity mob:mobs)tickMob(world,mob,tickets,bounds,!mob.getUuid().equals(mobAtCapture));
                    ready(world,player,tickets);
                    player.networkHandler.tick();
                }
                registerArrows(arrows(world),shooters,registeredArrows,arrowTracking,launches,startTick,births.count(),replay);
            }
            for(int frame=0;frame<script.size() && player.isAlive();frame++){
                long tick=startTick+frame+1;
                clock.advanceTicks(1);properties.setTime(tick);properties.setTimeOfDay(startDay+frame+1);
                for(Entity entity:arrows(world))if(!inside(envelope(entity),bounds)){
                    world.removeEntity(entity);discarded++;
                }
                List<ArrowEntity> before=arrows(world);
                float health=player.getHealth(), absorptionStart=player.getAbsorptionAmount();
                double arrowLoss=0;
                int hitsBefore=hits,birthsBefore=registeredArrows.size();List<Double> preMobServer,preTravelVelocity;
                Map<String,Object> hitNetworkTail=Map.of();
                int incoming=0;
                try(var scope=clock.enter()){
                    arrowTracking.advanceTo(tick);
                    playerTracker.tick();
                    // A self-velocity packet emitted this tick crosses the client task boundary.
                    // Let the current travel finish before delivering it at the next step.
                    int readyPackets=0;
                    for(VelocityFeedback delivery:pending){
                        if(delivery.emittedWorldTick>=tick)break;
                        List<Integer> velocity=delivery.packed;
                        client.setVelocity(velocity.get(0)/8000.0,velocity.get(1)/8000.0,velocity.get(2)/8000.0);
                        delivery.deliveryStep=frame+1;
                        readyPackets++;
                    }
                    deliveredFeedback+=readyPackets;
                    if(!inside(envelope(client),bounds) || !inside(envelope(player),bounds))throw fail("PLAYER_BOUNDARY");
                    Vec3d v=client.getVelocity();client.setVelocity(CombatMovementChain.deadzone(v.x),CombatMovementChain.deadzone(v.y),CombatMovementChain.deadzone(v.z));
                    preTravelVelocity=vec(client.getVelocity());
                    if(readyPackets>0){
                        var latest=pending.get(readyPackets-1);
                        latest.firstTravel=Map.of("step",frame+1,"velocity",preTravelVelocity);
                        pending.subList(0,readyPackets).clear();
                    }
                    var phaseBefore=controller==null?null:controller.phase();
                    var yawBefore=client.yaw;
                    var sprintBefore=client.isSprinting();
                    if(controller==null)client.travel(new Vec3d(script.get(frame),0,0));
                    else{
                        var decision=controller.orbitPreferred()?controller.chooseOrbit(client,player.getBoundingBox(),mobs,before,frame):
                                controller.choose(client,before,script.size()-frame);
                        incoming=decision.arrows();
                        controls.add(Map.of("step",frame+1,"tick",tick,"existingArrows",decision.arrows(),"input",vec(decision.input()),
                                "sprinting",client.isSprinting(),"phase",controller.phase()==null?"LEGACY":controller.phase().name()));
                        if(controller.branched() && controller.phase()!=null && controller.phase()!=phaseBefore){
                            String phase=controller.phase().name();
                            branchStarts.computeIfAbsent(phase,key->Map.of("tick",tick,"prefixHash",
                                    CombatSnapshotIO.hash(Map.of("trace",trace,"priorControls",controls.subList(0,controls.size()-1),
                                            "clientPosition",vec(client.getPos()),"clientVelocity",preTravelVelocity,
                                            "yaw",yawBefore,"sprinting",sprintBefore))));
                        }
                        if(timeline!=null)timeline.observe(tick,decision,client.yaw,client.isSprinting());
                        client.travel(decision.input());
                    }
                    var result=CombatClientPacketPolicy.step(sender,CombatClientPacketPolicy.input(CombatPlayerMotionState.motion(client),false,false));
                    sender=map(result.get("state"));
                    for(Object packet:(List<?>)result.get("packets")){
                        var move=map(packet);
                        player.networkHandler.onPlayerMove(CombatDuplexReplay.movementPacket(move));movementPackets++;
                        if(move.containsKey("position"))moveDelivery.add(Map.of("step",frame+1,"tick",tick,"position",move.get("position")));
                    }
                    if(controller!=null && (controller.orbitPreferred() || controller.followsObjective()))player.setSprinting(client.isSprinting());
                    ready(world,player,tickets);
                    if(objective!=null)objective.tryPush(player,mobs,tick);
                    if(counter!=null){
                        if(controller.branched())counter.prepare(player);
                        if(controller.canCounter())counter.step(player,mobs,controller.orbitTarget(),!registeredArrows.isEmpty(),incoming,tick);
                    }
                    world.tickEntity(player);preMobServer=vec(player.getPos());
                    for(SkeletonEntity mob:mobs)tickMob(world,mob,tickets,bounds,true);
                    if(objective!=null)objective.recordMovementAfterPush(player,tick);
                    for(ArrowEntity arrow:before)if(!arrow.removed){
                        ready(world,arrow,tickets);float hp=player.getHealth(),absorption=player.getAbsorptionAmount();
                        var from=vec(arrow.getPos());var motion=arrow.getVelocity();var velocity=vec(motion);var box=player.getBoundingBox();
                        var damage=CombatArrowDamageProbe.before(arrow,player);
                        world.tickEntity(arrow);arrowCalls++;
                        boolean accepted=player.getHealth()<hp || player.getAbsorptionAmount()<absorption;
                        var sample=new LinkedHashMap<>(CombatArrowClearance.sample(tick,from,velocity,
                                List.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ),accepted));
                        if(accepted || ((Number)sample.get("expandedBoxClearance")).doubleValue()==0)
                            sample.put("damageProbe",damage.report(motion.length(),player.getHealth(),player.getAbsorptionAmount()));
                        arrowFlight.add(Map.of("arrow",arrow.getUuid().toString(),"sample",Map.copyOf(sample),"after",vec(arrow.getPos())));
                        if(timeline!=null)timeline.arrowTick(arrow.getUuid(),tick,
                                (double)hp-player.getHealth(),(double)absorption-player.getAbsorptionAmount());
                        if(accepted){
                            if(objective!=null)arrowLoss+=Math.max(0,(double)hp-player.getHealth())+
                                    Math.max(0,(double)absorption-player.getAbsorptionAmount());
                            if(controller!=null)controller.resolve(arrow);
                            hits++;
                            hitEvents.add(Map.of("tick",tick,"arrow",arrow.getUuid().toString()));
                        }
                        if(arrow.removed)world.removeEntity(arrow);
                    }
                    // MinecraftServer runs the player network tick after the world's entities.
                    // Its nested playerTick runs movement on the post-impact velocity.
                    List<Double> impactVelocity=hits>hitsBefore?vec(player.getVelocity()):List.of();
                    player.networkHandler.tick();
                    if(!impactVelocity.isEmpty())hitNetworkTail=Map.of("beforeVelocity",impactVelocity,
                            "afterVelocity",vec(player.getVelocity()));
                }
                List<ArrowEntity> current=arrows(world);
                registerArrows(current,shooters,registeredArrows,arrowTracking,launches,tick,births.count(),replay);
                var traceRow=Map.<String,Object>ofEntries(Map.entry("tick",tick),Map.entry("client",vec(client.getPos())),Map.entry("server",vec(player.getPos())),Map.entry("health",player.getHealth()),
                        Map.entry("healthDelta",player.getHealth()-health),Map.entry("preMobServer",preMobServer),Map.entry("births",registeredArrows.size()-birthsBefore),
                        Map.entry("hits",hits-hitsBefore),Map.entry("hitNetworkTail",hitNetworkTail),Map.entry("mobs",mobs.stream().map(e->vec(e.getPos())).toList()),Map.entry("preTravelVelocity",preTravelVelocity),
                        Map.entry("arrows",current.stream().map(a->Map.of("id",a.getUuid().toString(),"position",vec(a.getPos()),"velocity",vec(a.getVelocity()))).toList()));
                if(objective!=null){
                    var detail=new LinkedHashMap<>(traceRow);
                    detail.put("objectiveLoss",Math.max(arrowLoss,Math.max(0,(double)health-player.getHealth())
                            + Math.max(0,(double)absorptionStart-player.getAbsorptionAmount())));
                    traceRow=Map.copyOf(detail);
                }
                trace.add(traceRow);
            }
        }finally{
            for(ArrowEntity arrow:arrows(world))world.removeEntity(arrow);
            for(long packed:tickets){ChunkPos chunk=new ChunkPos(packed);world.setChunkForced(chunk.x,chunk.z,false);}
        }
        if(trace.isEmpty())throw fail("EMPTY_TRACE");
        var report=Map.<String,Object>ofEntries(Map.entry("schema","fredobot-scripted-combat/1"),Map.entry("schedule","TRACK_OLDER_FEEDBACK_CLIENT_MOVE_SERVER_WORLD_MOBS_EXISTING_ARROWS_NETWORK"),
                Map.entry("velocityDeliveryPolicy","NEXT_CLIENT_STEP_AFTER_EMISSION"),
                Map.entry("initialMobTail",mobAtCapture==null?Map.of():Map.of("tick",startTick,"mobOrder",mobs.stream().map(m->m.getUuid().toString()).toList(),"networkTickAfterMobs",true)),
                Map.entry("arrowFlight",List.copyOf(arrowFlight)),Map.entry("moveDelivery",List.copyOf(moveDelivery)),
                Map.entry("arrowLaunches",List.copyOf(launches)),Map.entry("arrowHitEvents",List.copyOf(hitEvents)),Map.entry("initialHash",CombatSnapshotIO.hash(initial)),Map.entry("playerStartHash",CombatSnapshotIO.hash(start)),Map.entry("scriptHash",CombatSnapshotIO.hash(Map.of("strafe",script))),
                Map.entry("steps",trace.size()),Map.entry("traceHash",CombatSnapshotIO.hash(Map.of("rows",trace))),
                Map.entry("trace",List.copyOf(trace)),Map.entry("generatedMovePackets",movementPackets),Map.entry("nativeArrowBirths",registeredArrows.size()),
                Map.entry("nativeArrowTickCalls",arrowCalls),Map.entry("acceptedArrowHits",hits),Map.entry("boundaryArrowDiscards",discarded),
                Map.entry("generatedVelocityPackets",feedback.size()),Map.entry("deliveredVelocityPackets",deliveredFeedback),Map.entry("pendingVelocityPackets",pending.size()),
                Map.entry("velocityFeedback",feedback.stream().map(VelocityFeedback::report).toList()),
                Map.entry("projectileRandomPolicy",sampleSeed==null?"INITIAL_HASH_ORDINAL":"SAMPLE_SHOOTER_ORDINAL"),Map.entry("futureObservationInputs",replay==null?0:replay.appliedCount()),Map.entry("interTickStateRestores",0),
                Map.entry("actualFutureCompared",false),Map.entry("fullWorldTick",false),Map.entry("finalHealth",player.getHealth()));
        if(sampleSeed==null)return report;
        var sampled=new LinkedHashMap<>(report);
        var displacement=client.getPos().subtract(initialPosition);
        sampled.put("forwardProgress",-displacement.x*Math.sin(approachYaw)+displacement.z*Math.cos(approachYaw));
        sampled.put("arrowTimeline",timeline.report(launches));
        if(controller!=null)sampled.put("chosenControls",List.copyOf(controls));
        sampled.put("phaseStarts",Map.copyOf(branchStarts));
        if(objective!=null){
            sampled.put("objectivePushAttempts",objective.attempts());
            sampled.put("objectivePassageTrace",objective.passageTrace());
            sampled.put("objectiveCorridorTrace",objective.corridorTrace());
        }
        if(counter!=null && (!controller.branched() || controller.counterPlan()))sampled.put("meleeCounter",counter.report());
        return Map.copyOf(sampled);
    }

    private static final class VelocityFeedback{
        final long emittedWorldTick;
        final List<Integer> packed;
        int deliveryStep;
        Map<String,Object> firstTravel=Map.of();
        VelocityFeedback(long tick,List<Integer> packed){this.emittedWorldTick=tick;this.packed=packed;}
        Map<String,Object> report(){
            return Map.of("emittedWorldTick",emittedWorldTick,"packed",packed,"deliveryStep",deliveryStep,"firstTravel",firstTravel,
                    "status",deliveryStep==0?"PENDING":firstTravel.isEmpty()?"SUPERSEDED_BEFORE_TRAVEL":"TRAVEL_OBSERVED");
        }
    }

    private static void tickMob(ServerWorld world,SkeletonEntity mob,Set<Long> tickets,int[] bounds,boolean checkDespawn){
        if(!inside(envelope(mob),bounds))throw fail("MOB_BOUNDARY");
        ready(world,mob,tickets);
        if(checkDespawn)mob.checkDespawn();
        if(!mob.removed)world.tickEntity(mob);
    }
    private static void registerArrows(List<ArrowEntity> arrows,Set<UUID> shooters,Set<UUID> registered,
                                       CombatArrowTrackingClock tracker,List<Map<String,Object>> launches,long tick,int seeded,CombatObservedLaunchReplay.Plan replay){
        for(ArrowEntity arrow:arrows){
            Entity owner=arrow.getOwner();
            if(owner==null || !shooters.contains(owner.getUuid()))throw fail("ARROW_OWNER");
            if(registered.add(arrow.getUuid())){
                if(replay!=null)replay.atLaunch(arrow,owner.getUuid(),tick);
                tracker.add(arrow);
                launches.add(Map.of("arrow",arrow.getUuid().toString(),"owner",owner.getUuid().toString(),"tick",tick,
                        "position",vec(arrow.getPos()),"velocity",vec(arrow.getVelocity()),"baseDamage",arrow.getDamage()));
            }
        }
        if(registered.size()!=seeded)throw fail("ARROW_BIRTH_HOOK_MISMATCH seeded="+seeded+" seen="+registered.size());
    }

    private static Map<String,Object> initialSender(ServerPlayerEntity client){
        var input=CombatClientPacketPolicy.input(CombatPlayerMotionState.motion(client),false,false);
        var p=(List<?>)input.get("position");var r=(List<?>)input.get("rotation");
        return Map.of("lastX",p.get(0),"lastBaseY",p.get(1),"lastZ",p.get(2),"lastYaw",r.get(0),"lastPitch",r.get(1),
                "lastOnGround",input.get("onGround"),"lastSprinting",false,"lastIsHoldingSneakKey",false,"ticksSinceLastPositionPacketSent",0);
    }
    private static void ready(ServerWorld world,Entity entity,Set<Long> tickets){
        CombatLinkedProjectiles.prepareTickingChunk(world,entity,tickets);
        world.checkChunk(entity);
    }
    private static Box envelope(Entity entity){return entity.getBoundingBox().stretch(entity.getVelocity()).expand(1.25);}
    private static boolean inside(Box b,int[] a){
        return b.minX>=a[0] && b.minY>=a[1] && b.minZ>=a[2] && b.maxX<a[3]+1 && b.maxY<a[4]+1 && b.maxZ<a[5]+1;
    }
    private static List<ArrowEntity> arrows(ServerWorld w){
        List<ArrowEntity> result=new ArrayList<>();
        for(Entity e:w.iterateEntities())if(e instanceof ArrowEntity a && !a.removed)result.add(a);
        result.sort(Comparator.comparing(Entity::getUuid));return result;
    }
    private static List<Double> vec(Vec3d v){return List.of(v.x,v.y,v.z);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("SCRIPTED_COMBAT_"+reason);}
}
