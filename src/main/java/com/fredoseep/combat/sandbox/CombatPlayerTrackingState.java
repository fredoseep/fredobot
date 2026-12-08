package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.TreeMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;

/** Source reads only. Initial cache restoration is restricted to the owned worker tracker. */
public final class CombatPlayerTrackingState {
    private static final List<String> FIELDS=List.of("lastX","lastY","lastZ","lastYaw","lastPitch","lastHeadPitch","velocity","trackingTick","updatesWithoutVehicle","hadVehicle","lastOnGround");
    private CombatPlayerTrackingState(){}
    public static Map<String,Object> capture(EntityTrackerEntry tracker){
        Map<String,Object> out=new LinkedHashMap<>();
        try{Field passengers=field("lastPassengers");if(!((List<?>)passengers.get(tracker)).isEmpty())throw new UnsupportedOperationException("PLAYER_TRACKING_PASSENGERS");for(String name:FIELDS)out.put(name,encode(field(name).get(tracker)));return Map.copyOf(out);}catch(ReflectiveOperationException e){throw new IllegalStateException("PLAYER_TRACKING_LAYOUT",e);}
    }
    public static Map<String,Object> player(ServerPlayerEntity player){return Map.of("velocity",encode(player.getVelocity()),"velocityDirty",player.velocityDirty,"velocityModified",player.velocityModified);}
    public static List<Integer> packed(EntityVelocityUpdateS2CPacket packet){return List.of(packet.getVelocityX(),packet.getVelocityY(),packet.getVelocityZ());}
    public static Map<String,Object> metadata(ServerPlayerEntity player){
        DataTracker tracker=player.getDataTracker();
        List<Integer> dirty=new ArrayList<>();
        for(var entry:metadataEntries(tracker).entrySet())if(entry.getValue().isDirty())dirty.add(entry.getKey());
        return Map.of("dirty",tracker.isDirty(),"dirtyIds",List.copyOf(dirty));
    }
    private static Map<Integer,DataTracker.Entry<?>> metadataEntries(DataTracker tracker){
        try{
            var result=new TreeMap<Integer,DataTracker.Entry<?>>();
            Map<?,?> entries=(Map<?,?>)metadataField("entries").get(tracker);
            for(var raw:entries.entrySet()){
                if(!(raw.getKey() instanceof Integer id) || id<0 || id>254 || !(raw.getValue() instanceof DataTracker.Entry<?> entry))throw new IllegalStateException("PLAYER_METADATA_ENTRY_LAYOUT");
                result.put(id,entry);
            }
            return result;
        }catch(ReflectiveOperationException e){throw new IllegalStateException("PLAYER_METADATA_LAYOUT",e);}
    }
    private static Field metadataField(String name)throws NoSuchFieldException{
        Field f=DataTracker.class.getDeclaredField(name);f.setAccessible(true);return f;
    }
    public static void initialize(EntityTrackerEntry tracker,Map<String,Object> state)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || !state.keySet().equals(new HashSet<>(FIELDS)))throw new IllegalStateException("PLAYER_TRACKING_INITIAL_PROFILE");
        for(String name:FIELDS){Field f=field(name);f.set(tracker,name.equals("velocity")?CombatPlayerMotionState.vector(state.get(name)):CombatArrowStepState.scalar(state.get(name),f.getType()));}
        compare("INITIAL",state,capture(tracker));
    }
    static void initializeMetadata(ServerPlayerEntity player,Map<String,Object> state)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || !CombatShadowPlayer.channelAbsent(player))throw new IllegalStateException("PLAYER_METADATA_WORKER_REQUIRED");
        if(!(state.get("dirty") instanceof Boolean global) || !(state.get("dirtyIds") instanceof List<?> ids) || state.size()!=2)throw new IllegalStateException("PLAYER_METADATA_INITIAL_LAYOUT");
        DataTracker tracker=player.getDataTracker();
        var entries=metadataEntries(tracker);
        var dirty=new HashSet<Integer>();
        for(Object raw:ids){
            if(!(raw instanceof Number n) || n.doubleValue()!=n.intValue() || !entries.containsKey(n.intValue()) || !dirty.add(n.intValue()))throw new IllegalStateException("PLAYER_METADATA_INITIAL_IDS");
        }
        for(var entry:entries.entrySet())entry.getValue().setDirty(dirty.contains(entry.getKey()));
        metadataField("dirty").setBoolean(tracker,global);
        compare("INITIAL_METADATA",state,metadata(player));
    }
    public static void compare(String boundary,Map<String,Object> expected,Map<String,Object> actual){if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("PLAYER_TRACKING_MISMATCH "+boundary+" diff="+CombatArrowStepReplay.differences(expected,actual));}
    private static Field field(String name)throws NoSuchFieldException{Field f=EntityTrackerEntry.class.getDeclaredField(name);f.setAccessible(true);return f;}
}
