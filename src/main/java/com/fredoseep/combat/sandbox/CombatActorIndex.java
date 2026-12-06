package com.fredoseep.combat.sandbox;

import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.server.PlayerManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Native world/chunk indices plus isolated PlayerManager indices, without login or ticking. */
public final class CombatActorIndex implements AutoCloseable {
    private final ServerWorld world;
    private final List<Entity> added=new ArrayList<>();
    private final List<ServerPlayerEntity> players=new ArrayList<>();
    private final Map<UUID,ServerPlayerEntity> playerIndex;
    private Map<String,Object> report;
    private boolean closed;
    public CombatActorIndex(ServerWorld world,CombatActorBase.Restored restored,List<?> actors)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("ACTOR_INDEX_REQUIRES_WORKER");
        this.world=world;playerIndex=playerIndex(world.getServer().getPlayerManager());
        try{
            // Player tracking must exist before adding the other actors. All identities/targets
            // were already rebound in memory, and no actor/world tick runs in this phase.
            for(Entity entity:restored.entities())if(entity instanceof ServerPlayerEntity player){
                world.getBlockState(player.getBlockPos());PlayerManager manager=world.getServer().getPlayerManager();
                if(manager.getPlayer(player.getUuid())!=null || world.getEntity(player.getUuid())!=null || world.getEntityById(player.getEntityId())!=null)throw new IllegalStateException("ACTOR_INDEX_COLLISION");
                players.add(player);manager.getPlayerList().add(player);playerIndex.put(player.getUuid(),player);added.add(player);world.onPlayerConnected(player);
            }
            for(Entity entity:restored.entities())if(!(entity instanceof ServerPlayerEntity)){
                world.getBlockState(entity.getBlockPos());if(world.getEntity(entity.getUuid())!=null || world.getEntityById(entity.getEntityId())!=null)throw new IllegalStateException("ACTOR_INDEX_COLLISION");
                if(!world.spawnEntity(entity))throw new IllegalStateException("ACTOR_INDEX_SPAWN_FAILED "+entity.getUuid());added.add(entity);
            }
            List<Object> observed=new ArrayList<>();
            for(int i=0;i<restored.entities().size();i++){
                Entity entity=restored.entities().get(i);
                if(world.getEntity(entity.getUuid())!=entity || world.getEntityById(entity.getEntityId())!=entity || !world.getEntities(Entity.class,entity.getBoundingBox().expand(.1),e->e==entity).contains(entity))throw new IllegalStateException("ACTOR_WORLD_INDEX_MISMATCH");
                Map<String,Object> base=new LinkedHashMap<>(CombatActorBase.capture(entity));
                if(entity instanceof MobEntity){Map<?,?> source=(Map<?,?>)((Map<?,?>)actors.get(i)).get("base");base.put("sourceAiDisabled",source.get("sourceAiDisabled"));}
                if(entity instanceof MobEntity mob && mob.getTarget()!=null && world.getEntity(mob.getTarget().getUuid())!=mob.getTarget())throw new IllegalStateException("ACTOR_INDEX_TARGET_REFERENCE_MISMATCH");
                if(entity instanceof ProjectileEntity projectile){Entity owner=projectile.getOwner();String expectedOwner=(String)base.get("owner");if(expectedOwner.isEmpty()?owner!=null:owner==null || world.getEntity(UUID.fromString(expectedOwner))!=owner)throw new IllegalStateException("ACTOR_INDEX_OWNER_REFERENCE_MISMATCH");}
                observed.add(base);
            }
            for(ServerPlayerEntity player:players){if(!world.getPlayers().contains(player) || !world.getServer().getPlayerManager().getPlayerList().contains(player) || world.getServer().getPlayerManager().getPlayer(player.getUuid())!=player || !CombatShadowPlayer.channelAbsent(player))throw new IllegalStateException("ACTOR_PLAYER_INDEX_MISMATCH");}
            String projection=CombatSnapshotIO.hash(Map.of("actors",observed));if(!projection.equals(restored.report().get("projectionHash")))throw new IllegalStateException("ACTOR_REGISTRATION_CHANGED_PROJECTION");
            report=Map.ofEntries(Map.entry("schema","fredobot-actor-index/1"),Map.entry("registeredInWorld",true),Map.entry("actorCount",added.size()),Map.entry("serverPlayerCount",players.size()),Map.entry("entityRefQueriesVerified",true),Map.entry("uuidQueriesVerified",true),Map.entry("entityIdQueriesVerified",true),Map.entry("spatialQueriesVerified",true),Map.entry("playerManagerQueriesVerified",true),Map.entry("projectionHash",projection),Map.entry("networkChannelPresent",false),Map.entry("outboundPacketSink",true),Map.entry("restoredActorTicks",0),Map.entry("cleanupVerified",false));
        }catch(Exception | Error failure){try{close();}catch(Exception cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    public Map<String,Object> report(){return report;}
    @Override public void close()throws Exception{
        if(closed)return;closed=true;Exception failure=null;
        for(int i=added.size()-1;i>=0;i--){Entity entity=added.get(i);try{if(entity instanceof ServerPlayerEntity player)world.removePlayer(player);else world.removeEntity(entity);}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}}
        for(ServerPlayerEntity player:players){world.getServer().getPlayerManager().getPlayerList().remove(player);playerIndex.remove(player.getUuid(),player);}
        for(Entity entity:added)if(world.getEntity(entity.getUuid())!=null || world.getEntityById(entity.getEntityId())!=null)throw new IllegalStateException("ACTOR_INDEX_CLEANUP_FAILED");
        for(ServerPlayerEntity player:players)if(world.getPlayers().contains(player) || world.getServer().getPlayerManager().getPlayer(player.getUuid())!=null || world.getServer().getPlayerManager().getPlayerList().contains(player))throw new IllegalStateException("ACTOR_PLAYER_CLEANUP_FAILED");
        if(failure!=null)throw failure;
        if(report!=null){Map<String,Object> complete=new LinkedHashMap<>(report);complete.put("cleanupVerified",true);report=Map.copyOf(complete);}
    }
    @SuppressWarnings("unchecked")private static Map<UUID,ServerPlayerEntity> playerIndex(PlayerManager manager)throws Exception{
        List<Field> fields=List.of(PlayerManager.class.getDeclaredFields()).stream().filter(f->!Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType()) && f.getGenericType() instanceof ParameterizedType t && t.getActualTypeArguments().length==2 && t.getActualTypeArguments()[0]==UUID.class && t.getActualTypeArguments()[1]==ServerPlayerEntity.class).toList();
        if(fields.size()!=1 || !fields.get(0).trySetAccessible())throw new IllegalStateException("SHADOW_PLAYER_INDEX_LAYOUT_UNSUPPORTED");return (Map<UUID,ServerPlayerEntity>)fields.get(0).get(manager);
    }
}
