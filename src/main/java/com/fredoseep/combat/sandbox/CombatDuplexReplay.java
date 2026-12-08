package com.fredoseep.combat.sandbox;
import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;
import net.minecraft.world.level.ServerWorldProperties;

/** Separate owned physical client role, joined to native battle calls by generated packet ids. */
public final class CombatDuplexReplay implements AutoCloseable {
    private final Map<Integer,List<Integer>> generatedVelocity=new LinkedHashMap<>();
    private final List<Map<String,Object>> velocityWitnesses=new ArrayList<>();private EntityTrackerEntry tracker;private long trackerTick=Long.MIN_VALUE;private int velocitySequence;
    private final Map<String,Object> journal,duplex;private CombatShadowServerWorld owner;private Client client;private final Map<Integer,Map<String,Object>> generated=new HashMap<>();
    public CombatDuplexReplay(Map<String,Object> journal){this.journal=journal;duplex=map(journal.get("duplex"));}
    public long trackingTick(int index){return ((Number)map(((List<?>)duplex.get("events")).get(index)).get("worldTick")).longValue();}
    public void event(int index,ServerPlayerEntity serverPlayer)throws Exception{
        Map<String,Object> event=map(((List<?>)duplex.get("events")).get(index));
        String kind=(String)event.get("kind");
        try{
            if("TRACKING".equals(kind)){track(event,serverPlayer);return;}
            if(client==null){
                Map<String,Object> initial=map(duplex.get("initial")),terrain=map(((List<?>)duplex.get("terrainViews")).get(0)),serverInitial=map(journal.get("initial"));
                owner=new CombatShadowServerWorld(Map.of("dimension",serverInitial.get("dimension"),"worldTick",serverInitial.get("worldTick")),CombatShadowTerrain.restore(terrain));
                client=owner.openDuplexClient(initial,UUID.fromString((String)map(journal.get("initialPlayerState")).get("uuid")));
            }
            if(CombatDuplexReport.scheduledFeedback(journal)){
                if("VELOCITY".equals(kind)){velocityWitnesses.add(event);return;}
                if("TRAVEL".equals(kind))deliverBeforeTravel();
            }else if(CombatDuplexReport.feedbackEnabled(journal) && "VELOCITY".equals(kind)){
                int id=((Number)event.get("serverVelocityId")).intValue();
                List<Integer> packed=generatedVelocity.remove(id);
                checkVelocity(id,packed,event);
                client.applyVelocity(packed);
                client.compareMotion("VELOCITY_APPLICATION",map(event.get("after")));
                return;
            }
            client.event(event,(List<?>)duplex.get("terrainViews"),generated);
        }catch(RuntimeException e){
            throw new IllegalStateException("DUPLEX_EVENT index="+index+" kind="+kind+" clientAge="+event.get("clientAge")+" worldTick="+event.get("worldTick")+" cause="+e.getMessage(),e);
        }
    }

    /** The generated queue drives movement. Receipt observations only attest what the source did. */
    private void deliverBeforeTravel(){
        List<Map<String,Object>> applied=new ArrayList<>();
        for(var entry:generatedVelocity.entrySet()){
            client.applyVelocity(entry.getValue());
            applied.add(Map.of("serverVelocityId",entry.getKey(),"packed",entry.getValue(),"after",CombatPlayerMotionState.motion(client.player())));
        }
        generatedVelocity.clear();
        if(applied.size()!=velocityWitnesses.size())throw new IllegalStateException("DUPLEX_FEEDBACK_BOUNDARY_COUNT generated="+applied.size()+" observed="+velocityWitnesses.size());
        for(int i=0;i<applied.size();i++){
            Map<String,Object> a=applied.get(i),w=velocityWitnesses.get(i);
            Map<String,Object> observed=Map.of("serverVelocityId",w.get("serverVelocityId"),"packed",w.get("packed"),"after",w.get("after"));
            if(!CombatSnapshotIO.hash(a).equals(CombatSnapshotIO.hash(observed)))throw new IllegalStateException("DUPLEX_FEEDBACK_BOUNDARY_MISMATCH diff="+CombatArrowStepReplay.differences(observed,a));
        }
        velocityWitnesses.clear();
    }

    private static void checkVelocity(int id,List<Integer> packed,Map<String,Object> event){
        if(packed==null || !CombatSnapshotIO.hash(Map.of("packed",packed)).equals(CombatSnapshotIO.hash(Map.of("packed",event.get("packed")))))throw new IllegalStateException("DUPLEX_GENERATED_VELOCITY_MISSING_OR_CHANGED "+id);
    }
    private void track(Map<String,Object> event,ServerPlayerEntity player)throws Exception{
        if(!CombatDuplexReport.feedbackEnabled(journal) || player==null)throw new IllegalStateException("DUPLEX_TRACKER_WITHOUT_SERVER");
        long tick=((Number)event.get("worldTick")).longValue();if(tracker!=null && tick!=trackerTick+1)throw new IllegalStateException("DUPLEX_TRACKER_TICK_ORDER");trackerTick=tick;((ServerWorldProperties)player.world.getLevelProperties()).setTime(tick);((ServerWorldProperties)player.world.getLevelProperties()).setTimeOfDay(((Number)event.get("dayTime")).longValue());
        if(tracker==null){tracker=new EntityTrackerEntry((ServerWorld)player.world,player,player.getType().getTrackTickInterval(),player.getType().alwaysUpdateVelocity(),packet->{});CombatPlayerTrackingState.initialize(tracker,map(duplex.get("initialTracker")));}
        CombatPlayerTrackingState.compare("BEFORE_CACHE",map(event.get("before")),CombatPlayerTrackingState.capture(tracker));CombatPlayerTrackingState.compare("BEFORE_PLAYER",map(event.get("playerBefore")),CombatPlayerTrackingState.player(player));
        Map<String,Object> metadataBefore=CombatPlayerTrackingState.metadata(player);
        var rng=CombatRandomState.capture(player.world.random);List<List<Integer>> packets=new ArrayList<>();
        try(var tap=CombatShadowPlayer.observePackets(player,packet->{if(packet instanceof EntityVelocityUpdateS2CPacket v){if(v.getId()!=player.getEntityId())throw new IllegalStateException("DUPLEX_VELOCITY_TARGET");packets.add(CombatPlayerTrackingState.packed(v));}})){tracker.tick();}
        if(!rng.equals(CombatRandomState.capture(player.world.random)))throw new IllegalStateException("DUPLEX_TRACKER_RNG");
        CombatPlayerTrackingState.compare("AFTER_CACHE tick="+tick+" metadataBefore="+metadataBefore,map(event.get("after")),CombatPlayerTrackingState.capture(tracker));CombatPlayerTrackingState.compare("AFTER_PLAYER",map(event.get("playerAfter")),CombatPlayerTrackingState.player(player));
        List<?> expected=(List<?>)event.get("packets");if(packets.size()!=expected.size())throw new IllegalStateException("DUPLEX_GENERATED_VELOCITY_COUNT");for(int i=0;i<packets.size();i++){Map<String,Object> saved=map(expected.get(i));List<Integer> packet=packets.get(i);if(!CombatSnapshotIO.hash(Map.of("packed",packet)).equals(CombatSnapshotIO.hash(Map.of("packed",saved.get("packed")))))throw new IllegalStateException("DUPLEX_GENERATED_VELOCITY_PAYLOAD actual="+packet+" expected="+saved.get("packed"));int id=++velocitySequence;if(id!=((Number)saved.get("id")).intValue())throw new IllegalStateException("DUPLEX_GENERATED_VELOCITY_ID");if(generatedVelocity.putIfAbsent(id,packet)!=null)throw new IllegalStateException("DUPLEX_GENERATED_VELOCITY_REUSE");}
    }
    public PlayerMoveC2SPacket take(int id,Map<String,Object> recorded){Map<String,Object> packet=generated.remove(id);if(packet==null || !packet.equals(CombatDuplexReport.canonical(recorded)))throw new IllegalStateException("DUPLEX_GENERATED_PACKET_MISSING_OR_CHANGED "+id);return movementPacket(packet);}
    static PlayerMoveC2SPacket movementPacket(Map<String,Object> packet){boolean p=packet.containsKey("position"),l=packet.containsKey("rotation"),g=(Boolean)packet.get("onGround");List<?> pos=p?(List<?>)packet.get("position"):List.of(),rot=l?(List<?>)packet.get("rotation"):List.of();double x=p?CombatArrowStepState.f64(pos.get(0)):0,y=p?CombatArrowStepState.f64(pos.get(1)):0,z=p?CombatArrowStepState.f64(pos.get(2)):0;float yaw=l?(Float)CombatArrowStepState.scalar(rot.get(0),float.class):0,pitch=l?(Float)CombatArrowStepState.scalar(rot.get(1),float.class):0;if(p && l)return new PlayerMoveC2SPacket.Both(x,y,z,yaw,pitch,g);if(p)return new PlayerMoveC2SPacket.PositionOnly(x,y,z,g);if(l)return new PlayerMoveC2SPacket.LookOnly(yaw,pitch,g);return new PlayerMoveC2SPacket(g);}
    @Override public void close()throws Exception{try{if(client!=null)client.close();}finally{if(owner!=null)owner.close();}}
    public static final class Client implements AutoCloseable {
        private final CombatShadowServerWorld owner;private final ServerPlayerEntity player;private final CombatShadowPlayer.Registration registration;private boolean first=true;private int view;private Map<String,Object> sender;
        Client(CombatShadowServerWorld owner,ServerWorld world,Map<String,Object> initial,UUID uuid)throws Exception{this.owner=owner;List<?> start=(List<?>)map(initial.get("motion")).get("position");world.setSpawnPos(new BlockPos(CombatArrowStepState.f64(start.get(0)),CombatArrowStepState.f64(start.get(1)),CombatArrowStepState.f64(start.get(2))));player=CombatShadowPlayer.createTravel(world,uuid,GameMode.SURVIVAL);registration=CombatShadowPlayer.register(world,player);try{CombatPlayerMotionState.restore(world,player,initial);}catch(Exception | Error e){registration.close();throw e;}}
        public ServerPlayerEntity player(){return player;}
        void event(Map<String,Object> event,List<?> views,Map<Integer,Map<String,Object>> packets)throws Exception{
            switch((String)event.get("kind")){
                case "TRAVEL"->{int target=((Number)event.get("terrainIndex")).intValue();if(target!=view){owner.installObservedMovementTerrain(map(views.get(target)));view=target;}if(!first){Vec3d v=player.getVelocity();player.setVelocity(CombatMovementChain.deadzone(v.x),CombatMovementChain.deadzone(v.y),CombatMovementChain.deadzone(v.z));}first=false;compareMotion("TRAVEL_BEFORE",map(event.get("before")));player.travel(CombatPlayerMotionState.vector(event.get("input")));compareMotion("TRAVEL_AFTER",map(event.get("after")));}
                case "SEND"->{if(sender==null)sender=map(event.get("before"));else CombatClientPacketPolicy.compare("DUPLEX_SENDER_BEFORE",map(event.get("before")),sender);Map<String,Object> input=map(event.get("input")),result=CombatClientPacketPolicy.step(sender,CombatClientPacketPolicy.input(CombatPlayerMotionState.motion(player),(Boolean)input.get("sprinting"),(Boolean)input.get("sneaking")));CombatClientPacketPolicy.compare("DUPLEX_GENERATED_SEND",Map.of("state",event.get("after"),"packets",event.get("packets")),result);sender=map(result.get("state"));List<?> out=(List<?>)result.get("packets"),ids=(List<?>)event.get("ids");for(int i=0;i<out.size();i++)if(packets.putIfAbsent(((Number)ids.get(i)).intValue(),map(out.get(i)))!=null)throw new IllegalStateException("DUPLEX_PACKET_REUSE");}
                case "VELOCITY"->{List<?> packed=(List<?>)event.get("packed");applyVelocity(packed);compareMotion("VELOCITY_APPLICATION",map(event.get("after")));}
                default->throw new IllegalStateException("DUPLEX_CLIENT_KIND");
            }
        }
        void applyVelocity(List<?> packed){
            player.setVelocity(((Number)packed.get(0)).intValue()/8000.0,((Number)packed.get(1)).intValue()/8000.0,((Number)packed.get(2)).intValue()/8000.0);
        }
        private void compareMotion(String where,Map<String,Object> expected){Map<String,Object> actual=CombatPlayerMotionState.motion(player);if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("DUPLEX_CLIENT_MOTION_MISMATCH "+where+" diff="+CombatArrowStepReplay.differences(expected,actual));}
        @Override public void close(){registration.close();}
    }
}
