package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Source gameplay is read only, on the respective client/server owning threads.
 * Cross-thread synchronization protects observer metadata, never live game objects. */
public final class CombatMovementCapture {
    private CombatMovementCapture(){}
    private static final class Session {
        final MinecraftServer server;final UUID uuid;boolean triggered,clientActive,frozen;int sequence;
        final List<Object> sends=new ArrayList<>(),client=new ArrayList<>(),moves=new ArrayList<>(),packets=new ArrayList<>(),velocities=new ArrayList<>(),issues=new ArrayList<>();
        final IdentityHashMap<PlayerEntity,Map<String,Object>> sendPending=new IdentityHashMap<>(),clientPending=new IdentityHashMap<>(),movePending=new IdentityHashMap<>(),packetPending=new IdentityHashMap<>();
        Session(MinecraftServer server,UUID uuid){this.server=server;this.uuid=uuid;}
    }
    private static volatile Session active;
    public static boolean observing(){return active!=null && !Boolean.getBoolean("fredobot.shadow.native");}
    public static synchronized void arm(MinecraftServer server,UUID uuid){active=new Session(server,uuid);}
    public static synchronized void stop(MinecraftServer server){if(active!=null && active.server==server)active=null;}
    public static synchronized void impact(ServerPlayerEntity player){Session s=active;if(server(s,player) && !s.triggered)s.triggered=true;}
    public static synchronized boolean ready(MinecraftServer server){Session s=active;if(s==null || s.server!=server)return false;if(s.client.size()==24 && s.sends.size()==24 && s.sendPending.isEmpty() && s.moves.size()>=8 && !s.velocities.isEmpty() && s.clientPending.isEmpty() && s.movePending.isEmpty() && s.packetPending.isEmpty())s.frozen=true;return s.frozen && s.issues.isEmpty();}
    public static synchronized Map<String,Object> diagnostics(MinecraftServer server){Session s=active;return s==null || s.server!=server?Map.of("status","INACTIVE"):Map.of("triggered",s.triggered,"clientSends",s.sends.size(),"clientFrames",s.client.size(),"serverMoves",s.moves.size(),"packets",s.packets.size(),"velocities",s.velocities.size(),"issues",List.copyOf(s.issues));}
    public static synchronized Map<String,Object> snapshot(ServerWorld world){Session s=active;if(s!=null && s.server!=world.getServer())s=null;Map<String,Object> result=new LinkedHashMap<>(Map.of("schema","fredobot-movement-capture/1","status",s==null?"INACTIVE":"ARMED","clientTravel",s==null?List.of():List.copyOf(s.client),"serverMoves",s==null?List.of():List.copyOf(s.moves),"packets",s==null?List.of():List.copyOf(s.packets),"velocityPackets",s==null?List.of():List.copyOf(s.velocities),"issues",s==null?List.of():List.copyOf(s.issues),"sourceObserverWrites",0,"sourceObserverRngDraws",0));if(s!=null){result.put("clientSenderCapture","CLIENT_SEND_POLICY/1");result.put("clientSends",List.copyOf(s.sends));}return Map.copyOf(result);}
    private static boolean server(Session s,ServerPlayerEntity p){return s!=null && !Boolean.getBoolean("fredobot.shadow.native") && s.server.isOnThread() && p.getServer()==s.server && s.uuid.equals(p.getUuid());}
    private static boolean client(Session s,PlayerEntity p){return s!=null && !Boolean.getBoolean("fredobot.shadow.native") && s.uuid.equals(p.getUuid()) && p.world.isClient;}
    public static synchronized void velocity(PlayerEntity player,int id,int x,int y,int z){Session s=active;if(!client(s,player) || !s.triggered || s.frozen || id!=player.getEntityId() || !s.velocities.isEmpty() || (x==0 && y==0 && z==0))return;try{Vec3d expected=new Vec3d(x/8000.0,y/8000.0,z/8000.0);if(!expected.equals(player.getVelocity()))throw new IllegalStateException("VELOCITY_PACKET_APPLICATION_MISMATCH");s.velocities.add(Map.of("clientAge",player.age,"entityId",id,"packed",List.of(x,y,z),"applied",encode(player.getVelocity())));s.clientActive=true;}catch(RuntimeException error){issue(s,"CLIENT_VELOCITY",error);}}
    public static synchronized void beforeClient(PlayerEntity p,Vec3d input){Session s=active;if(!client(s,p) || !s.clientActive || s.frozen || s.client.size()>=24)return;try{Map<String,Object> frame=frame(s,p,"CLIENT_TRAVEL",input);frame.put("clientAge",p.age);s.clientPending.put(p,frame);}catch(RuntimeException error){issue(s,"CLIENT_HEAD",error);}}
    public static synchronized void afterClient(PlayerEntity p){Session s=active;if(!client(s,p))return;Map<String,Object> frame=s.clientPending.remove(p);if(frame==null)return;try{frame.put("after",CombatPlayerMotionState.motion(p));s.client.add(Map.copyOf(frame));}catch(RuntimeException error){issue(s,"CLIENT_RETURN",error);}}
    public static synchronized void beforeSend(PlayerEntity player){Session s=active;if(!client(s,player) || !s.clientActive || s.frozen || s.sends.size()>=24)return;try{if(s.sendPending.containsKey(player))throw new IllegalStateException("CLIENT_SENDER_NESTED");if(s.client.isEmpty() || !Integer.valueOf(player.age).equals(((Map<?,?>)s.client.get(s.client.size()-1)).get("clientAge")))throw new IllegalStateException("CLIENT_SENDER_WITHOUT_TRAVEL");Map<String,Object> frame=new LinkedHashMap<>();frame.put("clientAge",player.age);frame.put("before",CombatClientSenderState.capture(player));frame.put("input",CombatClientSenderState.input(player));frame.put("packets",new ArrayList<Object>());s.sendPending.put(player,frame);}catch(RuntimeException e){issue(s,"CLIENT_SEND_HEAD",e);}}
    @SuppressWarnings("unchecked")public static synchronized void outgoing(PlayerEntity player,Packet<?> packet){Session s=active;if(!client(s,player))return;Map<String,Object> frame=s.sendPending.get(player);if(frame==null)return;try{List<Object> packets=(List<Object>)frame.get("packets");if(packets.size()>=3)throw new IllegalStateException("CLIENT_SEND_PACKET_LIMIT");packets.add(CombatClientSenderState.packet(packet));}catch(RuntimeException e){issue(s,"CLIENT_SEND_PACKET",e);}}
    public static synchronized void afterSend(PlayerEntity player){Session s=active;if(!client(s,player))return;Map<String,Object> frame=s.sendPending.remove(player);if(frame==null)return;try{frame.put("after",CombatClientSenderState.capture(player));frame.put("packets",List.copyOf((List<?>)frame.get("packets")));s.sends.add(Map.copyOf(frame));}catch(RuntimeException e){issue(s,"CLIENT_SEND_RETURN",e);}}
    public static synchronized void beforePacket(ServerPlayerEntity p,PlayerMoveC2SPacket packet){Session s=active;if(!server(s,p) || !s.triggered || s.frozen || s.packets.size()>=64)return;try{if(s.packetPending.containsKey(p))throw new IllegalStateException("UNCLOSED_MOVEMENT_PACKET");Map<String,Object> frame=new LinkedHashMap<>();frame.put("sequence",++s.sequence);frame.put("worldTick",p.world.getTime());frame.put("positionChanged",Double.isFinite(packet.getX(Double.NaN)));frame.put("lookChanged",Float.isFinite(packet.getYaw(Float.NaN)));frame.put("position",List.of(encode(packet.getX(p.getX())),encode(packet.getY(p.getY())),encode(packet.getZ(p.getZ()))));frame.put("yaw",encode(packet.getYaw(p.yaw)));frame.put("pitch",encode(packet.getPitch(p.pitch)));frame.put("onGround",packet.isOnGround());s.packetPending.put(p,frame);}catch(RuntimeException error){issue(s,"PACKET_HEAD",error);}}
    public static synchronized void afterPacket(ServerPlayerEntity p){Session s=active;if(!server(s,p))return;Map<String,Object> frame=s.packetPending.remove(p);if(frame==null)return;try{frame.put("afterPosition",List.of(encode(p.getX()),encode(p.getY()),encode(p.getZ())));frame.put("afterOnGround",p.isOnGround());s.packets.add(Map.copyOf(frame));}catch(RuntimeException error){issue(s,"PACKET_RETURN",error);}}
    public static synchronized void beforeMove(Entity entity,MovementType type,Vec3d delta){Session s=active;if(!(entity instanceof ServerPlayerEntity p) || !server(s,p) || s.frozen || s.moves.size()>=32 || !s.packetPending.containsKey(p) || type!=MovementType.PLAYER || delta.lengthSquared()<1.0e-12)return;try{Map<String,Object> frame=frame(s,p,"SERVER_COLLISION_MOVE",delta);frame.put("packetSequence",s.packetPending.get(p).get("sequence"));s.movePending.put(p,frame);}catch(RuntimeException error){issue(s,"SERVER_MOVE_HEAD",error);}}
    public static synchronized void afterMove(Entity entity){Session s=active;if(!(entity instanceof ServerPlayerEntity p) || !server(s,p))return;Map<String,Object> frame=s.movePending.remove(p);if(frame==null)return;try{frame.put("after",CombatPlayerMotionState.motion(p));s.moves.add(Map.copyOf(frame));}catch(RuntimeException error){issue(s,"SERVER_MOVE_RETURN",error);}}
    private static Map<String,Object> frame(Session s,PlayerEntity p,String kind,Vec3d input){Box envelope=p.getBoundingBox().stretch(input).stretch(p.getVelocity()).expand(2);if(!p.world.getEntities(Entity.class,envelope,e->e!=p && !(e instanceof ProjectileEntity) && !(e instanceof ItemEntity)).isEmpty())throw new UnsupportedOperationException("MOVEMENT_NEAR_OTHER_ACTOR");Map<String,Object> frame=new LinkedHashMap<>();frame.put("kind",kind);frame.put("uuid",p.getUuid().toString());frame.put("worldTick",p.world.getTime());frame.put("worldTimeOfDay",p.world.getTimeOfDay());frame.put("dimension",p.world.getRegistryKey().getValue().toString());frame.put("input",encode(input));frame.put("terrain",CombatArrowStepCapture.terrain(p.world,envelope));frame.put("before",CombatPlayerMotionState.capture(p));return frame;}
    private static void issue(Session s,String phase,RuntimeException error){if(s.issues.size()<8){s.issues.add(Map.of("phase",phase,"error",error.toString()));System.err.println("[FredoMovementObserver] "+phase+" "+error);}}
}
