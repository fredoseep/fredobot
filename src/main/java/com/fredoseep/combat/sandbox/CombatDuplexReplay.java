package com.fredoseep.combat.sandbox;
import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;

/** Separate owned physical client role, joined to native battle calls by generated packet ids. */
public final class CombatDuplexReplay implements AutoCloseable {
    private final Map<String,Object> journal,duplex;private CombatShadowServerWorld owner;private Client client;private final Map<Integer,Map<String,Object>> generated=new HashMap<>();
    public CombatDuplexReplay(Map<String,Object> journal){this.journal=journal;duplex=map(journal.get("duplex"));}
    public void event(int index)throws Exception{Map<String,Object> event=map(((List<?>)duplex.get("events")).get(index));if(client==null){Map<String,Object> initial=map(duplex.get("initial")),terrain=map(((List<?>)duplex.get("terrainViews")).get(0));owner=new CombatShadowServerWorld(Map.of("dimension",map(journal.get("initial")).get("dimension"),"worldTick",map(journal.get("initial")).get("worldTick")),CombatShadowTerrain.restore(terrain));client=owner.openDuplexClient(initial,UUID.fromString((String)map(journal.get("initialPlayerState")).get("uuid")));}try{client.event(event,(List<?>)duplex.get("terrainViews"),generated);}catch(RuntimeException e){throw new IllegalStateException("DUPLEX_EVENT index="+index+" kind="+event.get("kind")+" clientAge="+event.get("clientAge"),e);}}
    public PlayerMoveC2SPacket take(int id,Map<String,Object> recorded){Map<String,Object> packet=generated.remove(id);if(packet==null || !packet.equals(CombatDuplexReport.canonical(recorded)))throw new IllegalStateException("DUPLEX_GENERATED_PACKET_MISSING_OR_CHANGED "+id);boolean p=packet.containsKey("position"),l=packet.containsKey("rotation"),g=(Boolean)packet.get("onGround");List<?> pos=p?(List<?>)packet.get("position"):List.of(),rot=l?(List<?>)packet.get("rotation"):List.of();double x=p?CombatArrowStepState.f64(pos.get(0)):0,y=p?CombatArrowStepState.f64(pos.get(1)):0,z=p?CombatArrowStepState.f64(pos.get(2)):0;float yaw=l?(Float)CombatArrowStepState.scalar(rot.get(0),float.class):0,pitch=l?(Float)CombatArrowStepState.scalar(rot.get(1),float.class):0;if(p && l)return new PlayerMoveC2SPacket.Both(x,y,z,yaw,pitch,g);if(p)return new PlayerMoveC2SPacket.PositionOnly(x,y,z,g);if(l)return new PlayerMoveC2SPacket.LookOnly(yaw,pitch,g);return new PlayerMoveC2SPacket(g);}
    @Override public void close()throws Exception{try{if(client!=null)client.close();}finally{if(owner!=null)owner.close();}}
    public static final class Client implements AutoCloseable {
        private final CombatShadowServerWorld owner;private final ServerPlayerEntity player;private final CombatShadowPlayer.Registration registration;private boolean first=true;private int view;private Map<String,Object> sender;
        Client(CombatShadowServerWorld owner,ServerWorld world,Map<String,Object> initial,UUID uuid)throws Exception{this.owner=owner;List<?> start=(List<?>)map(initial.get("motion")).get("position");world.setSpawnPos(new BlockPos(CombatArrowStepState.f64(start.get(0)),CombatArrowStepState.f64(start.get(1)),CombatArrowStepState.f64(start.get(2))));player=CombatShadowPlayer.createTravel(world,uuid,GameMode.SURVIVAL);registration=CombatShadowPlayer.register(world,player);try{CombatPlayerMotionState.restore(world,player,initial);}catch(Exception | Error e){registration.close();throw e;}}
        public ServerPlayerEntity player(){return player;}
        void event(Map<String,Object> event,List<?> views,Map<Integer,Map<String,Object>> packets)throws Exception{
            switch((String)event.get("kind")){
                case "TRAVEL"->{int target=((Number)event.get("terrainIndex")).intValue();if(target!=view){owner.installObservedMovementTerrain(map(views.get(target)));view=target;}if(!first){Vec3d v=player.getVelocity();player.setVelocity(CombatMovementChain.deadzone(v.x),CombatMovementChain.deadzone(v.y),CombatMovementChain.deadzone(v.z));}first=false;compareMotion("TRAVEL_BEFORE",map(event.get("before")));player.travel(CombatPlayerMotionState.vector(event.get("input")));compareMotion("TRAVEL_AFTER",map(event.get("after")));}
                case "SEND"->{if(sender==null)sender=map(event.get("before"));else CombatClientPacketPolicy.compare("DUPLEX_SENDER_BEFORE",map(event.get("before")),sender);Map<String,Object> input=map(event.get("input")),result=CombatClientPacketPolicy.step(sender,CombatClientPacketPolicy.input(CombatPlayerMotionState.motion(player),(Boolean)input.get("sprinting"),(Boolean)input.get("sneaking")));CombatClientPacketPolicy.compare("DUPLEX_GENERATED_SEND",Map.of("state",event.get("after"),"packets",event.get("packets")),result);sender=map(result.get("state"));List<?> out=(List<?>)result.get("packets"),ids=(List<?>)event.get("ids");for(int i=0;i<out.size();i++)if(packets.putIfAbsent(((Number)ids.get(i)).intValue(),map(out.get(i)))!=null)throw new IllegalStateException("DUPLEX_PACKET_REUSE");}
                case "VELOCITY"->{List<?> packed=(List<?>)event.get("packed");player.setVelocity(((Number)packed.get(0)).intValue()/8000.0,((Number)packed.get(1)).intValue()/8000.0,((Number)packed.get(2)).intValue()/8000.0);compareMotion("VELOCITY_APPLICATION",map(event.get("after")));}
                default->throw new IllegalStateException("DUPLEX_CLIENT_KIND");
            }
        }
        private void compareMotion(String where,Map<String,Object> expected){Map<String,Object> actual=CombatPlayerMotionState.motion(player);if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("DUPLEX_CLIENT_MOTION_MISMATCH "+where+" diff="+CombatArrowStepReplay.differences(expected,actual));}
        @Override public void close(){registration.close();}
    }
}
