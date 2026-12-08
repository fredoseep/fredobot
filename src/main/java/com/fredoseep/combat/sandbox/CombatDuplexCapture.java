package com.fredoseep.combat.sandbox;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.util.math.Vec3d;

/** Metadata only. All source access is on the caller's owning thread, guarded by the shared observer lock. */
public final class CombatDuplexCapture {
    private CombatDuplexCapture(){}
    public static final class Journal {
        private final Consumer<Map<String,Object>> append;
        private final List<Object> events=new ArrayList<>(),views=new ArrayList<>();private final Map<String,Integer> viewIndex=new LinkedHashMap<>();private final List<Map<String,Object>> outbound=new ArrayList<>();
        private Map<String,Object> initial,travel,send,tracking,initialTracker;private int nextId,nextVelocityId;private boolean bound;private final boolean serverFeedback;private final List<Map<String,Object>> velocities=new ArrayList<>();
        public Journal(Consumer<Map<String,Object>> append){this(append,false);}
        public Journal(Consumer<Map<String,Object>> append,boolean serverFeedback){this.append=append;this.serverFeedback=serverFeedback;}
        public boolean serverFeedback(){return serverFeedback;}
        public boolean tracking(){return tracking!=null;}
        private Map<String,Object> begin(String kind){if(events.size()>=(serverFeedback?224:160))throw new IllegalStateException("DUPLEX_EVENT_LIMIT");Map<String,Object> event=new LinkedHashMap<>();event.put("kind",kind);int index=events.size();events.add(event);append.accept(Map.of("kind",kind.equals("TRACKING")?"SERVER_TRACK":"CLIENT","index",index));return event;}
        public void beforeTravel(PlayerEntity player,Vec3d input){
            if(travel!=null || send!=null)throw new IllegalStateException("DUPLEX_CLIENT_NESTED");var envelope=player.getBoundingBox().stretch(input).stretch(player.getVelocity()).expand(2);if(!player.world.getEntities(Entity.class,envelope,e->e!=player && !(e instanceof ProjectileEntity) && !(e instanceof ItemEntity)).isEmpty())throw new UnsupportedOperationException("DUPLEX_CLIENT_NEAR_ACTOR");
            Map<String,Object> context=CombatPlayerMotionState.capture(player),terrain=CombatArrowStepCapture.terrain(player.world,envelope);String hash=CombatSnapshotIO.hash(terrain);Integer index=viewIndex.get(hash);if(index==null){if(views.size()>=48)throw new IllegalStateException("DUPLEX_TERRAIN_LIMIT");index=views.size();views.add(terrain);viewIndex.put(hash,index);}if(initial==null)initial=context;
            travel=begin("TRAVEL");travel.put("before",context.get("motion"));travel.put("input",CombatRuntimeGraph.encode(input));travel.put("terrainIndex",index);travel.put("clientAge",player.age);
        }
        public void afterTravel(PlayerEntity player){if(travel==null)return;travel.put("after",CombatPlayerMotionState.motion(player));travel=null;}
        public void beginSend(Map<String,Object> before,Map<String,Object> input,int age){if(initial==null)return;if(travel!=null || send!=null)throw new IllegalStateException("DUPLEX_SEND_NESTED");send=begin("SEND");send.put("before",before);send.put("input",input);send.put("clientAge",age);send.put("packets",new ArrayList<Object>());send.put("ids",new ArrayList<Integer>());}
        @SuppressWarnings("unchecked")public void outgoing(Map<String,Object> packet){if(send==null)return;if("COMMAND".equals(packet.get("kind")))throw new UnsupportedOperationException("DUPLEX_CLIENT_COMMAND_PROFILE");if(++nextId>128 || ((List<?>)send.get("packets")).size()>=1)throw new IllegalStateException("DUPLEX_SEND_LIMIT");((List<Object>)send.get("packets")).add(packet);((List<Integer>)send.get("ids")).add(nextId);outbound.add(Map.of("id",nextId,"packet",packet));}
        public void endSend(Map<String,Object> after){if(send==null)return;send.put("after",after);send.put("packets",List.copyOf((List<?>)send.get("packets")));send.put("ids",List.copyOf((List<?>)send.get("ids")));send=null;}
        public void velocity(PlayerEntity player,int id,int x,int y,int z){if(initial==null || player.getEntityId()!=id)return;if(travel!=null || send!=null)throw new IllegalStateException("DUPLEX_VELOCITY_INSIDE_CLIENT_CALL");if(!new Vec3d(x/8000.0,y/8000.0,z/8000.0).equals(player.getVelocity()))throw new IllegalStateException("DUPLEX_VELOCITY_APPLICATION");Map<String,Object> event=begin("VELOCITY");event.put("packed",List.of(x,y,z));event.put("clientAge",player.age);if(serverFeedback){if(velocities.isEmpty() || !velocities.get(0).get("packed").equals(List.of(x,y,z)))throw new IllegalStateException("DUPLEX_SERVER_VELOCITY_BINDING");event.put("serverVelocityId",velocities.remove(0).get("id"));}event.put("after",CombatPlayerMotionState.motion(player));}
        public void beforeTracking(EntityTrackerEntry tracker,ServerPlayerEntity player){
            if(!serverFeedback)return;if(tracking!=null)throw new IllegalStateException("DUPLEX_TRACKING_NESTED");
            Map<String,Object> state=CombatPlayerTrackingState.capture(tracker);if(initialTracker==null)initialTracker=state;
            tracking=begin("TRACKING");tracking.put("worldTick",player.world.getTime());tracking.put("dayTime",player.world.getTimeOfDay());tracking.put("before",state);tracking.put("playerBefore",CombatPlayerTrackingState.player(player));tracking.put("packets",new ArrayList<Object>());
        }
        @SuppressWarnings("unchecked")public void serverVelocity(ServerPlayerEntity player,EntityVelocityUpdateS2CPacket packet){
            if(!serverFeedback || packet.getId()!=player.getEntityId())return;
            if(tracking==null)throw new UnsupportedOperationException("DUPLEX_VELOCITY_OUTSIDE_TRACKER");
            if(++nextVelocityId>16)throw new IllegalStateException("DUPLEX_FEEDBACK_LIMIT");
            Map<String,Object> out=Map.of("id",nextVelocityId,"packed",CombatPlayerTrackingState.packed(packet));
            ((List<Object>)tracking.get("packets")).add(out);velocities.add(out);
        }
        public void afterTracking(EntityTrackerEntry tracker,ServerPlayerEntity player){if(tracking==null)return;tracking.put("after",CombatPlayerTrackingState.capture(tracker));tracking.put("playerAfter",CombatPlayerTrackingState.player(player));tracking.put("packets",List.copyOf((List<?>)tracking.get("packets")));tracking=null;}
        @SuppressWarnings("unchecked")public int bind(Map<String,Object> command){Map<String,Object> packet=CombatDuplexReport.canonical(command);if(!bound){if(initial==null || !packet.containsKey("position") || CombatSnapshotIO.hash(Map.of("position",packet.get("position"))).equals(CombatSnapshotIO.hash(Map.of("position",((Map<?,?>)initial.get("motion")).get("position")))))return 0;int match=-1;for(int i=0;i<outbound.size();i++)if(packet.equals(outbound.get(i).get("packet"))){match=i;break;}if(match<0)return 0;outbound.subList(0,match).clear();bound=true;}if(outbound.isEmpty() || !packet.equals(outbound.get(0).get("packet")))throw new IllegalStateException("DUPLEX_OUTBOUND_SERVER_ORDER expected="+(outbound.isEmpty()?"none":outbound.get(0))+" actual="+packet+" remaining="+outbound.size());return ((Number)outbound.remove(0).get("id")).intValue();}
        public Map<String,Object> diagnostics(){return Map.of("clientEvents",events.size(),"terrainViews",views.size(),"outboundWaiting",outbound.size(),"lastPacketId",nextId,"bindingStarted",bound,"travelOpen",travel!=null,"sendOpen",send!=null);}
        public boolean sending(){return send!=null;}
        public boolean pending(){return travel!=null || send!=null || tracking!=null;}
        public Map<String,Object> export(List<Object> frames){int max=-1;for(Object raw:frames)for(Object ref:(List<?>)((Map<?,?>)raw).get("timeline"))if("CLIENT".equals(((Map<?,?>)ref).get("kind")) || "SERVER_TRACK".equals(((Map<?,?>)ref).get("kind")))max=Math.max(max,((Number)((Map<?,?>)ref).get("index")).intValue());if(initial==null || max<0)throw new IllegalStateException("DUPLEX_NO_CLIENT_WINDOW");Map<String,Object> result=new LinkedHashMap<>(Map.of("initial",initial,"events",List.copyOf(events.subList(0,max+1)),"terrainViews",List.copyOf(views)));if(serverFeedback){if(initialTracker==null)throw new IllegalStateException("DUPLEX_NO_TRACKER_WINDOW");result.put("initialTracker",initialTracker);}return Map.copyOf(result);}
    }
}
