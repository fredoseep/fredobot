package com.fredoseep.combat.sandbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.Packet;
import net.minecraft.util.math.Vec3d;
import net.minecraft.entity.LivingEntity;
import java.util.function.Supplier;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Util;

/** Read-only ServerWorld.tickEntity journal. No AI/world/entity/RNG writes. */
public final class CombatObservedMobCapture {
    private CombatObservedMobCapture(){}
    public static final int TICKS=40;
    private static volatile Session active;
    private static final class Session {
        final MinecraftServer server;final UUID player;final List<UUID> mobs;final Supplier<Map<String,Object>> initialCapture;final List<Object> feedback=new ArrayList<>();
        Map<String,Object> initial,pending,pendingArrow,pendingPlayer,pendingExhaustion,initialPlayer,initialPlayerDamage,initialHandler,initialPlayerMetadata;UUID pendingMob,pendingArrowId,initialMobTickHead;final Set<UUID> arrows=new HashSet<>();final List<Object> arrowCalls=new ArrayList<>(),playerCalls=new ArrayList<>(),exhaustionCalls=new ArrayList<>(),timeline=new ArrayList<>();int playerTicks,exhaustionTicks,exhaustionDepth;int arrowTicks;final List<Object> deferredClient=new ArrayList<>(),steps=new ArrayList<>(),issues=new ArrayList<>();CombatDuplexCapture.Journal duplex;boolean scheduleFeedback, scriptedInput;int scriptStartAge=Integer.MIN_VALUE;
        Session(MinecraftServer server,UUID player,List<UUID> mobs,Supplier<Map<String,Object>> capture){this.server=server;this.player=player;this.mobs=List.copyOf(mobs);initialCapture=capture;}
    }
    public static synchronized void arm(MinecraftServer server,UUID player,List<UUID> mobs,Supplier<Map<String,Object>> capture){if(mobs.isEmpty() || mobs.size()>2 || mobs.stream().distinct().count()!=mobs.size())throw new IllegalArgumentException("OBSERVED_MOB_SELECTION");active=new Session(server,player,mobs,capture);}
    public static synchronized void armDuplex(MinecraftServer server,UUID player,List<UUID> mobs,Supplier<Map<String,Object>> capture){arm(server,player,mobs,capture);Session s=active;s.duplex=new CombatDuplexCapture.Journal(ref->{if(s.pending!=null || s.pendingArrow!=null || s.pendingPlayer!=null || s.pendingExhaustion!=null)s.deferredClient.add(ref);else s.timeline.add(ref);});}
    public static synchronized void armDuplexFeedback(MinecraftServer server,UUID player,List<UUID> mobs,Supplier<Map<String,Object>> capture){armDuplex(server,player,mobs,capture);Session s=active;s.duplex=new CombatDuplexCapture.Journal(ref->{if(s.pending!=null || s.pendingArrow!=null || s.pendingPlayer!=null || s.pendingExhaustion!=null || (s.duplex.tracking() && "CLIENT".equals(ref.get("kind"))))s.deferredClient.add(ref);else s.timeline.add(ref);},true);}
    public static synchronized void armScheduledDuplexFeedback(MinecraftServer server,UUID player,List<UUID> mobs,Supplier<Map<String,Object>> capture){
        armDuplexFeedback(server,player,mobs,capture);active.scheduleFeedback=true;
    }
    public static synchronized void armScriptedDuplexFeedback(MinecraftServer server,UUID player,List<UUID> mobs,Supplier<Map<String,Object>> capture){
        armScheduledDuplexFeedback(server,player,mobs,capture);active.scriptedInput=true;
    }
    /** Only invoked for the current local player, at the actual client travel call. */
    public static synchronized Vec3d scriptedTravel(PlayerEntity player,Vec3d vanilla){
        Session s=clientSession(player);
        if(s==null || !s.scriptedInput)return vanilla;
        if(s.scriptStartAge==Integer.MIN_VALUE)s.scriptStartAge=player.age;
        int index=player.age-s.scriptStartAge;
        if(index<0 || index>=CombatScriptedTrial.SCRIPT_TICKS)return vanilla;
        return new Vec3d(CombatScriptedTrial.strafeAt(index),0,0);
    }
    public static synchronized void beforeTracking(EntityTrackerEntry tracker,ServerPlayerEntity player){Session s=trackingSession(player);if(s==null || s.steps.size()>=TICKS*s.mobs.size())return;try{if(s.pending!=null || s.pendingArrow!=null || s.pendingPlayer!=null || s.pendingExhaustion!=null)throw new IllegalStateException("DUPLEX_TRACKING_INSIDE_SERVER_CALL");s.duplex.beforeTracking(tracker,player);}catch(RuntimeException e){issue(s,"TRACKING_HEAD",e);}}
    public static synchronized void afterTracking(EntityTrackerEntry tracker,ServerPlayerEntity player){Session s=trackingSession(player);if(s!=null)try{s.duplex.afterTracking(tracker,player);flushClient(s);}catch(RuntimeException e){issue(s,"TRACKING_RETURN",e);}}
    public static synchronized void serverVelocity(ServerPlayerEntity player,EntityVelocityUpdateS2CPacket packet){Session s=trackingSession(player);if(s==null || s.steps.size()>=TICKS*s.mobs.size())return;try{s.duplex.serverVelocity(player,packet);}catch(RuntimeException e){issue(s,"SERVER_VELOCITY",e);}}
    private static Session trackingSession(ServerPlayerEntity p){Session s=active;return s!=null && s.duplex!=null && s.duplex.serverFeedback() && !Boolean.getBoolean("fredobot.shadow.native") && s.server.isOnThread() && p.world.getServer()==s.server && s.player.equals(p.getUuid()) && s.initial!=null && s.issues.isEmpty()?s:null;}
    private static void flushClient(Session s){s.timeline.addAll(s.deferredClient);s.deferredClient.clear();}
    private static Session clientSession(PlayerEntity p){Session s=active;return s!=null && s.duplex!=null && !Boolean.getBoolean("fredobot.shadow.native") && p.world.isClient && s.player.equals(p.getUuid()) && s.initial!=null && s.issues.isEmpty()?s:null;}
    public static synchronized void clientBeforeTravel(PlayerEntity p,Vec3d input){Session s=clientSession(p);if(s==null || s.steps.size()>=TICKS*s.mobs.size())return;try{s.duplex.beforeTravel(p,input);}catch(RuntimeException e){issue(s,"DUPLEX_TRAVEL_HEAD",e);}}
    public static synchronized void clientAfterTravel(PlayerEntity p){Session s=clientSession(p);if(s!=null)try{s.duplex.afterTravel(p);}catch(RuntimeException e){issue(s,"DUPLEX_TRAVEL_RETURN",e);}}
    public static synchronized void clientBeforeSend(PlayerEntity p){Session s=clientSession(p);if(s==null || s.steps.size()>=TICKS*s.mobs.size())return;try{s.duplex.beginSend(CombatClientSenderState.capture(p),CombatClientSenderState.input(p),p.age);}catch(RuntimeException e){issue(s,"DUPLEX_SEND_HEAD",e);}}
    public static synchronized void clientOutgoing(PlayerEntity p,Packet<?> packet){Session s=clientSession(p);if(s!=null && s.duplex.sending())try{s.duplex.outgoing(CombatClientSenderState.packet(packet));}catch(RuntimeException e){issue(s,"DUPLEX_OUTGOING",e);}}
    public static synchronized void clientAfterSend(PlayerEntity p){Session s=clientSession(p);if(s!=null)try{s.duplex.endSend(CombatClientSenderState.capture(p));}catch(RuntimeException e){issue(s,"DUPLEX_SEND_RETURN",e);}}
    public static synchronized void clientVelocity(PlayerEntity p,int id,int x,int y,int z){Session s=clientSession(p);if(s==null || s.steps.size()>=TICKS*s.mobs.size())return;try{s.duplex.velocity(p,id,x,y,z);}catch(RuntimeException e){issue(s,"DUPLEX_VELOCITY",e);}}
    public static boolean observing(){return active!=null && !Boolean.getBoolean("fredobot.shadow.native");}
    public static synchronized void before(ServerWorld world,Entity entity){if(entity instanceof ArrowEntity arrow){beforeArrow(world,arrow);return;}if(entity instanceof ServerPlayerEntity p){beforePlayer(p,"WORLD_TICK");return;}Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || world.getServer()!=s.server || !s.issues.isEmpty() || s.steps.size()>=TICKS*s.mobs.size() || !(entity instanceof SkeletonEntity mob) || !s.mobs.contains(mob.getUuid()))return;
        try{
            for(UUID id:s.mobs)if(!(world.getEntity(id) instanceof MobEntity m) || m.isAiDisabled())return;
            if(s.pending!=null)throw new IllegalStateException("NESTED_MOB_TICK");
            if(s.initial==null){
                s.initial=s.initialCapture.get();
                if(s.scriptedInput)s.initialMobTickHead=mob.getUuid();
            }
            ServerPlayerEntity player=s.server.getPlayerManager().getPlayer(s.player);if(player==null || player.world!=world)throw new IllegalStateException("PLAYER_LEFT");
            if(s.initialPlayer==null){s.initialPlayer=CombatImpactActorState.capture(player);s.initialPlayerDamage=CombatDamageState.capture(player);s.initialHandler=CombatPlayerPacketState.handler(player);if(s.scheduleFeedback)s.initialPlayerMetadata=CombatPlayerTrackingState.metadata(player);}
            long count=s.steps.stream().filter(v->mob.getUuid().toString().equals(((Map<?,?>)v).get("mob"))).count();if(count>=TICKS)throw new IllegalStateException("MOB_TICK_ORDER_UNBALANCED");
            Map<String,Object> frame=new LinkedHashMap<>();frame.put("exhaustionCalls",List.copyOf(s.exhaustionCalls));s.exhaustionCalls.clear();frame.put("playerCalls",List.copyOf(s.playerCalls));s.playerCalls.clear();frame.put("timeline",List.copyOf(s.timeline));s.timeline.clear();frame.put("playerPacket",CombatPlayerPacketState.capture(player));frame.put("playerCombat",CombatPlayerCombatState.capture(player));frame.put("projectileCalls",List.copyOf(s.arrowCalls));s.arrowCalls.clear();frame.put("projectileBirths",new ArrayList<Object>());frame.put("externalAttacks",List.copyOf(s.feedback));s.feedback.clear();frame.put("mob",mob.getUuid().toString());frame.put("sequence",s.steps.size()+1);frame.put("worldTick",world.getTime());frame.put("dayTime",world.getTimeOfDay());frame.put("player",CombatObservedMobState.player(player));frame.put("before",CombatObservedMobState.capture(mob));frame.put("beforeWorldRng",CombatRandomState.capture(world.random).projection());frame.put("observedNanos",Util.getMeasuringTimeNano());frame.put("clockReads",new ArrayList<Long>());frame.put("emissions",new ArrayList<Object>());s.pending=frame;s.pendingMob=mob.getUuid();
        }catch(RuntimeException error){issue(s,"HEAD",error);}
    }
    public static synchronized void after(ServerWorld world,Entity entity){if(entity instanceof ArrowEntity arrow){afterArrow(world,arrow);return;}if(entity instanceof ServerPlayerEntity p){afterPlayer(p,"WORLD_TICK");return;}Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || world.getServer()!=s.server || s.pending==null || !entity.getUuid().equals(s.pendingMob))return;
        try{Map<String,Object> frame=s.pending;s.pending=null;s.pendingMob=null;frame.put("projectileBirths",List.copyOf((List<?>)frame.get("projectileBirths")));frame.put("emissions",List.copyOf((List<?>)frame.get("emissions")));frame.put("clockReads",List.copyOf((List<?>)frame.get("clockReads")));frame.put("playerPacketAfterHash",CombatSnapshotIO.hash(CombatPlayerPacketState.capture(s.server.getPlayerManager().getPlayer(s.player))));frame.put("after",CombatObservedMobState.capture((MobEntity)entity));frame.put("afterWorldRng",CombatRandomState.capture(world.random).projection());s.steps.add(Map.copyOf(frame));flushClient(s);if(s.steps.size()%20==0)System.err.println("[FredoObservedMob] captured calls="+s.steps.size()+"/"+(TICKS*s.mobs.size()));}catch(RuntimeException error){issue(s,"RETURN",error);}finally{s.pending=null;s.pendingMob=null;}
    }
    /** Records an outside-tick owner notification; never invokes the source callback itself. */
    public static synchronized void attackFeedback(LivingEntity owner,Entity target){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || owner.world.getServer()!=s.server || s.initial==null || s.steps.size()>=TICKS*s.mobs.size() || !s.mobs.contains(owner.getUuid()) || !s.issues.isEmpty())return;
        if(s.pending!=null){if(owner.getUuid().equals(s.pendingMob))return;issue(s,"EXTERNAL_ATTACK",new IllegalStateException("CROSS_MOB_CALLBACK_INSIDE_SELECTED_TICK"));return;}
        List<Object> events=s.feedback;if(events.size()>=8){issue(s,"EXTERNAL_ATTACK",new IllegalStateException("EXTERNAL_ATTACK_LIMIT"));return;}
        Map<String,Object> event=Map.of("owner",owner.getUuid().toString(),"target",target==null?"":target.getUuid().toString(),"age",owner.age,"worldTick",owner.world.getTime());events.add(event);if(s.pendingArrow!=null)((List<Object>)s.pendingArrow.get("callbacks")).add(event);
    }
    /** Read-only successful spawn result; entity may still be in ServerWorld.entitiesToLoad. */
    @SuppressWarnings("unchecked")public static synchronized void spawned(ServerWorld world,Entity entity,boolean accepted){
        Session s=active;if(!accepted || s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || world.getServer()!=s.server || s.pending==null)return;
        try{List<Object> emissions=(List<Object>)s.pending.get("emissions");if(emissions.size()>=8)throw new IllegalStateException("OBSERVED_MOB_SPAWN_LIMIT");emissions.add(CombatObservedMobState.emission(entity,s.pendingMob));if(s.arrows.size()>=8 || !s.arrows.add(entity.getUuid()))throw new IllegalStateException("LINKED_ARROW_BIRTH_LIMIT_OR_DUPLICATE");((List<Object>)s.pending.get("projectileBirths")).add(Map.of("uuid",entity.getUuid().toString(),"owner",s.pendingMob.toString(),"state",CombatArrowStepState.capture((ArrowEntity)entity)));}catch(RuntimeException error){issue(s,"SPAWN_RETURN",error);}
    }
    @SuppressWarnings("unchecked")public static synchronized void time(long nanos){Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || s.pending==null && s.pendingArrow==null && s.pendingPlayer==null && s.pendingExhaustion==null)return;List<Long> samples=(List<Long>)(s.pending!=null?s.pending:s.pendingArrow!=null?s.pendingArrow:s.pendingPlayer!=null?s.pendingPlayer:s.pendingExhaustion).get("clockReads");if(samples.size()>=128){issue(s,"CLOCK",new IllegalStateException("CLOCK_READ_LIMIT"));return;}samples.add(nanos);}
    private static void beforeArrow(ServerWorld world,ArrowEntity arrow){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || world.getServer()!=s.server || !s.issues.isEmpty() || s.initial==null || s.steps.size()>=TICKS*s.mobs.size() || !s.arrows.contains(arrow.getUuid()))return;
        try{if(s.pending!=null || s.pendingArrow!=null)throw new IllegalStateException("LINKED_ARROW_NESTED_TICK");if(s.arrowCalls.size()>=8 || s.arrowTicks>=128)throw new IllegalStateException("LINKED_ARROW_CALL_LIMIT");ServerPlayerEntity player=s.server.getPlayerManager().getPlayer(s.player);if(player==null || player.world!=world)throw new IllegalStateException("PLAYER_LEFT");Map<String,Object> frame=new LinkedHashMap<>();frame.put("uuid",arrow.getUuid().toString());frame.put("worldTick",world.getTime());frame.put("dayTime",world.getTimeOfDay());frame.put("observedNanos",Util.getMeasuringTimeNano());frame.put("clockReads",new ArrayList<Long>());frame.put("callbacks",new ArrayList<Object>());frame.put("before",CombatArrowStepState.capture(arrow));frame.put("packetBefore",CombatPlayerPacketState.capture(player));frame.put("positionInput",CombatPlayerPacketState.positionInput(player));frame.put("playerCombatBefore",CombatPlayerCombatState.capture(player));frame.put("playerBefore",Map.of("uuid",player.getUuid().toString(),"health",CombatRuntimeGraph.encode(player.getHealth()),"absorption",CombatRuntimeGraph.encode(player.getAbsorptionAmount())));frame.put("beforeWorldRng",CombatRandomState.capture(world.random).projection());s.pendingArrow=frame;s.pendingArrowId=arrow.getUuid();}catch(RuntimeException error){issue(s,"ARROW_HEAD",error);}
    }
    private static void afterArrow(ServerWorld world,ArrowEntity arrow){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || world.getServer()!=s.server || s.pendingArrow==null || !arrow.getUuid().equals(s.pendingArrowId))return;
        try{Map<String,Object> frame=s.pendingArrow;frame.put("after",CombatArrowStepState.capture(arrow));frame.put("packetAfterHash",CombatSnapshotIO.hash(CombatPlayerPacketState.capture(s.server.getPlayerManager().getPlayer(s.player))));frame.put("playerCombatAfterHash",CombatSnapshotIO.hash(CombatPlayerCombatState.capture(s.server.getPlayerManager().getPlayer(s.player))));Map<String,Object> playerAfter=CombatImpactActorState.capture(s.server.getPlayerManager().getPlayer(s.player));frame.put("playerAfter",Map.of("stateHash",CombatSnapshotIO.hash(playerAfter),"health",playerAfter.get("health"),"absorption",playerAfter.get("absorption")));frame.put("afterWorldRng",CombatRandomState.capture(world.random).projection());List<Object> mobStates=new ArrayList<>();for(UUID id:s.mobs)mobStates.add(Map.of("uuid",id.toString(),"stateHash",CombatSnapshotIO.hash(CombatObservedMobState.capture((MobEntity)world.getEntity(id)))));frame.put("mobsAfter",mobStates);frame.put("clockReads",List.copyOf((List<?>)frame.get("clockReads")));frame.put("callbacks",List.copyOf((List<?>)frame.get("callbacks")));s.timeline.add(Map.of("kind","ARROW","index",s.arrowCalls.size()));s.arrowCalls.add(Map.copyOf(frame));s.arrowTicks++;flushClient(s);}catch(RuntimeException error){issue(s,"ARROW_RETURN",error);}finally{s.pendingArrow=null;s.pendingArrowId=null;}
    }
    public static synchronized void beforePlayer(ServerPlayerEntity player,String kind){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || player.world.getServer()!=s.server || !s.player.equals(player.getUuid()) || s.initial==null || s.steps.size()>=TICKS*s.mobs.size() || !s.issues.isEmpty())return;
        if("LIVING_TICK".equals(kind) && s.pendingPlayer!=null && "NETWORK_TICK".equals(s.pendingPlayer.get("kind")))return;
        try{if(s.pending!=null || s.pendingArrow!=null || s.pendingPlayer!=null)throw new IllegalStateException("PLAYER_CHAIN_NESTED_CALL");if(s.playerTicks>=256 || s.playerCalls.size()>=16)throw new IllegalStateException("PLAYER_CHAIN_CALL_LIMIT");Map<String,Object> frame=new LinkedHashMap<>();frame.put("kind",kind);frame.put("worldTick",player.world.getTime());frame.put("dayTime",player.world.getTimeOfDay());frame.put("observedNanos",Util.getMeasuringTimeNano());frame.put("clockReads",new ArrayList<Long>());frame.put("packetBefore",CombatPlayerPacketState.capture(player));frame.put("positionInput",CombatPlayerPacketState.positionInput(player));frame.put("before",CombatPlayerCombatState.capture(player));frame.put("beforeWorldRng",CombatRandomState.capture(player.world.random).projection());s.pendingPlayer=frame;}catch(RuntimeException error){issue(s,"PLAYER_HEAD",error);}
    }
    public static synchronized void afterPlayer(ServerPlayerEntity player,String kind){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || !s.player.equals(player.getUuid()) || s.pendingPlayer==null)return;
        if("LIVING_TICK".equals(kind) && "NETWORK_TICK".equals(s.pendingPlayer.get("kind")))return;
        try{Map<String,Object> frame=s.pendingPlayer;if(!kind.equals(frame.get("kind")))throw new IllegalStateException("PLAYER_CHAIN_RETURN_KIND");Map<String,Object> after=CombatPlayerCombatState.capture(player);frame.put("packetAfterHash",CombatSnapshotIO.hash(CombatPlayerPacketState.capture(player)));frame.put("afterHash",CombatSnapshotIO.hash(after));frame.put("afterHealth",after.get("health"));frame.put("afterAbsorption",after.get("absorption"));frame.put("afterWorldRng",CombatRandomState.capture(player.world.random).projection());frame.put("clockReads",List.copyOf((List<?>)frame.get("clockReads")));s.timeline.add(Map.of("kind","PLAYER","index",s.playerCalls.size()));s.playerCalls.add(Map.copyOf(frame));s.playerTicks++;flushClient(s);}catch(RuntimeException error){issue(s,"PLAYER_RETURN",error);}finally{s.pendingPlayer=null;}
    }
    public static synchronized void beforePacket(ServerPlayerEntity player,PlayerMoveC2SPacket packet){
        if(Boolean.getBoolean("fredobot.shadow.native"))return;beforePlayer(player,"MOVE_PACKET");Session s=active;if(s==null || s.pendingPlayer==null || !"MOVE_PACKET".equals(s.pendingPlayer.get("kind")) || !s.player.equals(player.getUuid()) || !s.server.isOnThread())return;
        try{Map<String,Object> command=CombatPlayerPacketState.command(player,packet);s.pendingPlayer.put("packet",command);if(s.duplex!=null)s.pendingPlayer.put("duplexPacketId",s.duplex.bind(command));}catch(RuntimeException error){issue(s,"PACKET_HEAD",error);}
    }
    /** Only external/root exhaustion commands are recorded. Calls inside native player,
     * mob or arrow scopes are reproduced by those original methods, avoiding double application. */
    public static synchronized void beforeExhaustion(ServerPlayerEntity player,float amount){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || player.world.getServer()!=s.server || !s.player.equals(player.getUuid()) || s.initialPlayer==null || s.steps.size()>=TICKS*s.mobs.size() || !s.issues.isEmpty())return;
        if(s.pending!=null || s.pendingPlayer!=null || s.pendingArrow!=null)return;
        if(s.pendingExhaustion!=null){s.exhaustionDepth++;return;}
        try{if(!Float.isFinite(amount) || amount<0 || s.exhaustionCalls.size()>=16 || s.exhaustionTicks>=256)throw new IllegalStateException("HUNGER_COMMAND_LIMIT_OR_AMOUNT");Map<String,Object> frame=new LinkedHashMap<>();frame.put("amount",CombatRuntimeGraph.encode(amount));frame.put("worldTick",player.world.getTime());frame.put("dayTime",player.world.getTimeOfDay());frame.put("observedNanos",Util.getMeasuringTimeNano());frame.put("clockReads",new ArrayList<Long>());frame.put("packetBefore",CombatPlayerPacketState.capture(player));frame.put("positionInput",CombatPlayerPacketState.positionInput(player));frame.put("before",CombatPlayerCombatState.capture(player));frame.put("beforeWorldRng",CombatRandomState.capture(player.world.random).projection());s.pendingExhaustion=frame;s.exhaustionDepth=1;}catch(RuntimeException error){issue(s,"EXHAUSTION_HEAD",error);}
    }
    public static synchronized void afterExhaustion(ServerPlayerEntity player){
        Session s=active;if(s==null || Boolean.getBoolean("fredobot.shadow.native") || !s.server.isOnThread() || !s.player.equals(player.getUuid()) || s.pendingExhaustion==null)return;if(--s.exhaustionDepth>0)return;
        try{Map<String,Object> frame=s.pendingExhaustion;frame.put("packetAfterHash",CombatSnapshotIO.hash(CombatPlayerPacketState.capture(player)));frame.put("afterHash",CombatSnapshotIO.hash(CombatPlayerCombatState.capture(player)));frame.put("afterWorldRng",CombatRandomState.capture(player.world.random).projection());frame.put("clockReads",List.copyOf((List<?>)frame.get("clockReads")));s.timeline.add(Map.of("kind","EXHAUSTION","index",s.exhaustionCalls.size()));s.exhaustionCalls.add(Map.copyOf(frame));s.exhaustionTicks++;flushClient(s);}catch(RuntimeException error){issue(s,"EXHAUSTION_RETURN",error);}finally{s.pendingExhaustion=null;s.exhaustionDepth=0;}
    }
    private static void issue(Session s,String phase,RuntimeException e){if(s.issues.size()<4)s.issues.add(Map.of("phase",phase,"error",e.toString()));s.pending=null;s.pendingMob=null;s.pendingArrow=null;s.pendingArrowId=null;s.pendingPlayer=null;s.pendingExhaustion=null;s.exhaustionDepth=0;System.err.println("[FredoObservedMob] "+phase+" "+e);}
    public static synchronized boolean ready(MinecraftServer server){return active!=null && active.server==server && active.issues.isEmpty() && active.pending==null && active.pendingArrow==null && active.pendingPlayer==null && active.pendingExhaustion==null && active.steps.size()==TICKS*active.mobs.size() && (active.duplex==null || !active.duplex.pending());}
    public static synchronized Map<String,Object> diagnostics(MinecraftServer server){return active==null || active.server!=server?Map.of("status","INACTIVE"):Map.of("steps",active.steps.size(),"issues",List.copyOf(active.issues),"duplex",active.duplex==null?Map.of():active.duplex.diagnostics());}
    public static synchronized Map<String,Object> snapshot(ServerWorld world){Session s=active;if(s==null || s.server!=world.getServer())return CombatObservedMobReport.empty();return CombatMobTraceCodec.pack(snapshotFields(s));}
    private static Map<String,Object> snapshotFields(Session s){Map<String,Object> out=new LinkedHashMap<>(Map.of("emissionCapture","ACCEPTED_SPAWN_RETURN","ticksPerMob",TICKS,"schema","fredobot-observed-mob-trace/1","status","ARMED","mobs",s.mobs.stream().map(UUID::toString).toList(),"initial",s.initial==null?Map.of():s.initial,"steps",List.copyOf(s.steps),"issues",List.copyOf(s.issues),"sourceObserverWrites",0,"sourceObserverRngDraws",0));out.put("playerCapture",s.duplex==null?"NATIVE_PLAYER_PACKET_CHAIN/1":s.duplex.serverFeedback()?(s.scheduleFeedback?"NATIVE_PLAYER_DUPLEX_CHAIN/3":"NATIVE_PLAYER_DUPLEX_CHAIN/2"):"NATIVE_PLAYER_DUPLEX_CHAIN/1");if(s.duplex!=null)out.put("duplex",s.duplex.export(s.steps));if(s.initialPlayerMetadata!=null)out.put("initialPlayerMetadata",s.initialPlayerMetadata);if(s.scriptedInput)out.put("scriptStartClientAge",s.scriptStartAge);if(s.initialMobTickHead!=null)out.put("initialMobTickHead",s.initialMobTickHead.toString());out.put("initialHandlerState",s.initialHandler==null?Map.of():s.initialHandler);out.put("initialPlayerState",s.initialPlayer==null?Map.of():s.initialPlayer);out.put("initialPlayerDamage",s.initialPlayerDamage==null?Map.of():s.initialPlayerDamage);out.put("projectileCapture","SPAWN_STATE_AND_CONTINUOUS_TICK/1");return out;}
    public static synchronized void stop(MinecraftServer server){if(active!=null && active.server==server)active=null;}
}
