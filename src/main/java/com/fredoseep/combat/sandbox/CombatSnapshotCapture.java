package com.fredoseep.combat.sandbox;

import com.fredoseep.mixin.CombatMobReadAccess;
import net.minecraft.advancement.PlayerAdvancementTracker;
import net.minecraft.fluid.Fluid;
import net.minecraft.fluid.FluidState;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.server.network.ServerRecipeBook;
import net.minecraft.stat.ServerStatHandler;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.tag.Tag;
import net.minecraft.util.registry.RegistryKey;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.ai.brain.Activity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.world.GameMode;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.Item;
import net.minecraft.network.ClientConnection;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.Util;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Authoritative observations only. All world/AI reads finish on the owning server thread.
 * Reads completed FULL chunks through the non-blocking getWorldChunk(x,z) lookup.
 * Missing terrain fails without requesting tickets, generation or waiting on chunk futures.
 * No entity NBT writer is called: those are not assumed free of lazy state changes. */
public final class CombatSnapshotCapture {
    private CombatSnapshotCapture(){}
    // Native AI probes candidate terrain beyond the visible combat actors.
    private static final int MOB_TRACE_TERRAIN_RADIUS=24;
    public static CompletableFuture<Map<String,Object>> request(MinecraftServer server,UUID playerId){
        CompletableFuture<Map<String,Object>> result=new CompletableFuture<>();
        server.execute(()->{try{result.complete(capture(server,playerId));}catch(Exception error){result.completeExceptionally(error);}});return result;
    }
    /** One paused server boundary only; no source-future observations or fixture staging. */
    public static CompletableFuture<Map<String,Object>> requestRouteAdvisory(MinecraftServer server,UUID playerId){
        return requestRouteAdvisory(server,playerId,null);
    }

    /** Explicit participants for the disposable route test world. */
    public static CompletableFuture<Map<String,Object>> requestRouteAdvisoryFixture(
            MinecraftServer server,UUID playerId,List<UUID> skeletonIds){
        if(skeletonIds.size()!=2 || skeletonIds.get(0).equals(skeletonIds.get(1)))
            throw new IllegalArgumentException("ADVISORY_FIXTURE_REQUIRES_DISTINCT_SKELETON_IDS");
        return requestRouteAdvisory(server,playerId,List.copyOf(skeletonIds));
    }

    private static CompletableFuture<Map<String,Object>> requestRouteAdvisory(
            MinecraftServer server,UUID playerId,List<UUID> fixtureIds){
        CompletableFuture<Map<String,Object>> result=new CompletableFuture<>();
        server.execute(()->{
            try{
                if(result.isCancelled())return;
                var player=server.getPlayerManager().getPlayer(playerId);
                if(player==null || player.interactionManager.getGameMode()!=GameMode.SURVIVAL || !player.isAlive()
                        || !player.isOnGround() || player.getPose()!=EntityPose.STANDING || player.isSprinting() || player.isSneaking() || player.hasVehicle()
                        || player.isTouchingWater() || player.isUsingItem() || player.abilities.flying
                        || Math.hypot(player.getVelocity().x,player.getVelocity().z)>.05)
                    throw new IllegalStateException("ADVISORY_REQUIRES_SETTLED_SURVIVAL_PLAYER");
                var world=(ServerWorld)player.world;
                if(!world.getRegistryKey().equals(World.OVERWORLD))
                    throw new IllegalStateException("ADVISORY_OVERWORLD_ONLY");
                BlockPos center=player.getBlockPos();
                var bounds=new Box(center.getX()-12,Math.max(0,center.getY()-4),center.getZ()-12,
                        center.getX()+13,Math.min(256,center.getY()+9),center.getZ()+13);
                var others=world.getEntities(Entity.class,bounds,e->e!=player && (e instanceof LivingEntity || e instanceof ProjectileEntity));
                List<Entity> participants=others;
                if(fixtureIds!=null){
                    participants=new ArrayList<>(2);
                    for(UUID id:fixtureIds){
                        Entity actor=world.getEntity(id);
                        if(!activeSkeleton(actor) || !bounds.intersects(actor.getBoundingBox()))
                            throw new IllegalStateException("ADVISORY_FIXTURE_SKELETON_UNAVAILABLE id="+id
                                    +" actor="+(actor==null?"missing":describeActor(actor))
                                    +" nearby="+others.stream().map(CombatSnapshotCapture::describeActor).toList());
                        participants.add(actor);
                    }
                }else if(others.size()!=2 || others.stream().anyMatch(actor->!activeSkeleton(actor))){
                    throw new IllegalStateException("ADVISORY_REQUIRES_TWO_ACTIVE_SKELETONS_AND_NO_OTHER_ACTORS nearby="
                            +others.stream().map(CombatSnapshotCapture::describeActor).toList());
                }
                var initial=capture(server,playerId,false,participants);
                var ids=participants.stream().map(e->e.getUuid().toString()).sorted().toList();
                var checkpoint=Map.of("initial",initial,"mobs",ids,
                        "playerCapture","NATIVE_PLAYER_DUPLEX_CHAIN/3",
                        "initialPlayerState",CombatImpactActorState.capture(player),
                        "initialPlayerDamage",CombatDamageState.capture(player),
                        "initialHandlerState",CombatPlayerPacketState.handler(player),
                        "initialPlayerMetadata",CombatPlayerTrackingState.metadata(player));
                var out=new LinkedHashMap<>(initial);
                out.put("observedMobTrace",checkpoint);
                var context=new LinkedHashMap<String,Object>();
                context.put("source","PAUSED_SERVER_BOUNDARY");
                context.put("position",List.of(player.getX(),player.getY(),player.getZ()));
                if(fixtureIds!=null){
                    context.put("fixtureActors",participants.stream().map(CombatSnapshotCapture::describeActor).toList());
                    var included=participants;
                    context.put("otherNearbyActors",others.stream().filter(actor->!included.contains(actor))
                            .map(CombatSnapshotCapture::describeActor).toList());
                }
                out.put("routeAdvisory",Map.copyOf(context));
                result.complete(Map.copyOf(out));
            }catch(Exception error){result.completeExceptionally(error);}
        });
        return result;
    }
    private static boolean activeSkeleton(Entity entity){
        return entity instanceof SkeletonEntity skeleton && skeleton.isAlive()
                && !skeleton.isAiDisabled() && !skeleton.hasVehicle();
    }

    private static Map<String,Object> describeActor(Entity entity){
        return Map.of("id",entity.getUuid().toString(),"type",Registry.ENTITY_TYPE.getId(entity.getType()).toString(),
                "position",List.of(entity.getX(),entity.getY(),entity.getZ()),"alive",entity.isAlive(),
                "aiDisabled",entity instanceof MobEntity mob && mob.isAiDisabled(),"vehicle",entity.hasVehicle());
    }

    public static Map<String,Object> captureInitialMobTrace(MinecraftServer server,UUID playerId){return capture(server,playerId,false);}
    private static Map<String,Object> capture(MinecraftServer server,UUID playerId){return capture(server,playerId,true);}
    private static Map<String,Object> capture(MinecraftServer server,UUID playerId,boolean includeJournals){
        return capture(server,playerId,includeJournals,null);
    }
    private static Map<String,Object> capture(MinecraftServer server,UUID playerId,boolean includeJournals,
                                              List<Entity> participants){
        if(!server.isOnThread())throw new IllegalStateException("SERVER_THREAD_REQUIRED");
        ServerPlayerEntity player=server.getPlayerManager().getPlayer(playerId);if(player==null)throw new IllegalStateException("PLAYER_LEFT");
        ServerWorld world=(ServerWorld)player.world;BlockPos center=player.getBlockPos();
        int radius=includeJournals?12:MOB_TRACE_TERRAIN_RADIUS,below=includeJournals?4:8,above=includeJournals?8:12;
        int minX=center.getX()-radius,maxX=center.getX()+radius,minZ=center.getZ()-radius,maxZ=center.getZ()+radius;
        int minY=Math.max(0,center.getY()-below),maxY=Math.min(255,center.getY()+above);
        Map<Long,Chunk> chunks=new LinkedHashMap<>();
        for(int x=minX>>4;x<=maxX>>4;x++)for(int z=minZ>>4;z<=maxZ>>4;z++){
            Chunk chunk=world.getChunkManager().getWorldChunk(x,z);
            if(chunk==null)throw new IllegalStateException("SNAPSHOT_CHUNK_NOT_LOADED "+x+","+z);
            chunks.put(chunkKey(x,z),chunk);
        }
        Map<String,Integer> paletteIds=new LinkedHashMap<>();List<Integer> cells=new ArrayList<>();List<Object> terrainPalette=new ArrayList<>();List<BlockState> terrainStates=new ArrayList<>();
        for(int y=minY;y<=maxY;y++)for(int z=minZ;z<=maxZ;z++)for(int x=minX;x<=maxX;x++){
            BlockPos p=new BlockPos(x,y,z);BlockState blockState=chunks.get(chunkKey(x>>4,z>>4)).getBlockState(p);terrainStates.add(blockState);String state=blockState.toString();
            Integer id=paletteIds.get(state);if(id==null){id=paletteIds.size();paletteIds.put(state,id);terrainPalette.add(CombatShadowTerrain.describe(blockState));}cells.add(id);
        }
        // Widen terrain only: do not enroll unrelated actors from the halo.
        Box bounds=new Box(center.getX()-12,Math.max(0,center.getY()-4),center.getZ()-12,center.getX()+13,Math.min(256,center.getY()+9),center.getZ()+13);
        List<Entity> entities=new ArrayList<>(participants==null
                ?world.getEntities(Entity.class,bounds,e->e instanceof LivingEntity || e instanceof ProjectileEntity):participants);
        if(entities.stream().noneMatch(e->e==player))entities.add(player);
        entities.sort((a,b)->a.getUuid().compareTo(b.getUuid()));Map<String,Object> roots=new TreeMap<>();List<Object> actors=new ArrayList<>();List<String> mobIds=new ArrayList<>();int mobs=0;
        for(Entity entity:entities){
            Map<String,Object> runtime=new TreeMap<>(ReadOnlyStateGraph.fields(entity));
            if(entity instanceof ServerPlayerEntity){
                // Fabric's screen event context is not combat state. Never call ThreadLocal.get():
                // that may initialize thread-local data on the real server thread.
                String screenContext=ServerPlayerEntity.class.getName()+"#fabric_openedScreenHandler";
                if(runtime.get(screenContext) instanceof ThreadLocal<?>)runtime.put(screenContext,new ExternalScreenContext());
            }
            if(entity instanceof MobEntity){
                if(!(entity instanceof CombatMobReadAccess access))throw new IllegalStateException("READ_ONLY_MOB_MIXIN_MISSING");
                runtime.put("@goalSelector",access.fredobot$readGoals());runtime.put("@targetSelector",access.fredobot$readTargetGoals());mobIds.add(entity.getUuid().toString());mobs++;
            }
            roots.put(entity.getUuid().toString(),runtime);Vec3d v=entity.getVelocity();
            actors.add(Map.of("uuid",entity.getUuid().toString(),"type",Registry.ENTITY_TYPE.getId(entity.getType()).toString(),"position",List.of(entity.getX(),entity.getY(),entity.getZ()),"velocity",List.of(v.x,v.y,v.z),"base",CombatActorBase.capture(entity),"action",CombatActionState.capture(entity),"damage",CombatDamageState.capture(entity)));
        }
        List<String> actorIds=List.copyOf(roots.keySet());roots.put("@worldRandom",world.random);
        var graph=new ReadOnlyStateGraph(CombatSnapshotCapture::leaf,4096,32).capture(roots);
        Map<String,Object> out=new LinkedHashMap<>();out.put("schema","fredobot-combat-snapshot/1");out.put("minecraft","1.16.1");out.put("stage","SNAPSHOT_ONLY");out.put("nativeReplayReady",false);
        out.put("captureClock",Map.of("schema","fredobot-capture-clock/1","monotonicNanos",Util.getMeasuringTimeNano()));out.put("worldTimeOfDay",world.getTimeOfDay());
        if(includeJournals){out.put("observedMobTrace",CombatObservedMobCapture.snapshot(world));out.put("movement",CombatMovementCapture.snapshot(world));out.put("arrowImpacts",CombatArrowImpactCapture.snapshot(world));out.put("arrowSteps",CombatArrowStepCapture.snapshot(world,mobIds));out.put("arrowLaunches",CombatArrowLaunchCapture.snapshot(world,mobIds));}
        out.put("dimension",world.getRegistryKey().getValue().toString());out.put("worldTick",world.getTime());out.put("difficulty",world.getDifficulty().name());out.put("player",playerId.toString());
        out.put("terrainPalette",List.copyOf(terrainPalette));out.put("terrainFingerprint",new CombatShadowTerrain(new int[]{minX,minY,minZ,maxX,maxY,maxZ},terrainStates.toArray(BlockState[]::new)).fingerprint());
        out.put("terrainCapture",Map.of("horizontalRadius",radius,"below",below,"above",above,"cells",cells.size(),"actorHorizontalRadius",12));out.put("bounds",List.of(minX,minY,minZ,maxX,maxY,maxZ));out.put("cellOrder","Y_Z_X");out.put("palette",List.copyOf(paletteIds.keySet()));out.put("cells",List.copyOf(cells));out.put("actors",List.copyOf(actors));out.put("mobCount",mobs);out.put("runtime",graph);out.put("coreCoverage",coverage(graph,actorIds,mobIds));
        out.put("bindingAudit",CombatSnapshotBindings.inspect(graph,actorIds));
        out.put("runtimeScope","COMBAT_RUNTIME_WITH_EXPLICIT_EXTERNAL_SYSTEMS");out.put("excludedSystems",List.of("ADVANCEMENT_TRACKER","RECIPE_BOOK","STAT_HANDLER","SCREEN_HANDLER","FABRIC_SCREEN_CONTEXT"));return Map.copyOf(out);
    }
    /** Checks top-level actor and AI-selector roots separately from optional/unsupported details. */
    private static Map<String,Object> coverage(Map<String,Object> graph,List<String> actors,List<String> mobs){
        List<?> nodes=(List<?>)graph.get("nodes");Map<String,Object> roots=entries(graph.get("root"),nodes);int actorCount=0,selectorCount=0;
        for(String actor:actors){Object ref=roots.get(actor);if(!hasNode(ref,nodes))continue;actorCount++;
            if(mobs.contains(actor)){Map<String,Object> fields=entries(ref,nodes);if(hasNode(fields.get("@goalSelector"),nodes))selectorCount++;if(hasNode(fields.get("@targetSelector"),nodes))selectorCount++;}
        }
        boolean worldRandom=hasNode(roots.get("@worldRandom"),nodes);boolean all=actorCount==actors.size() && selectorCount==mobs.size()*2 && worldRandom;
        return Map.of("expectedActors",actors.size(),"capturedActors",actorCount,"expectedSelectors",mobs.size()*2,"capturedSelectors",selectorCount,"allRootsPresent",all,"worldRandomRootPresent",worldRandom,"limited",graph.get("limited"));
    }
    private static boolean hasNode(Object ref,List<?> nodes){return ref instanceof Map<?,?> m && m.get("ref") instanceof Number id && id.intValue()>=0 && id.intValue()<nodes.size();}
    private static Map<String,Object> entries(Object ref,List<?> nodes){
        Map<String,Object> out=new LinkedHashMap<>();if(!hasNode(ref,nodes))return out;
        Map<?,?> node=(Map<?,?>)nodes.get(((Number)((Map<?,?>)ref).get("ref")).intValue());
        if(node.get("entries") instanceof List<?> values)for(Object v:values)if(v instanceof List<?> pair && pair.size()==2 && pair.get(0) instanceof String key)out.put(key,pair.get(1));return out;
    }
    private static long chunkKey(int x,int z){return ((long)x<<32)|(z&0xffffffffL);}
    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String propertyValue(Property<T> property,Object value){return property.name((T)value);}
    private record ExternalScreenContext(){}
    private static <T> Object registered(Registry<T> registry,T value,String kind){
        Identifier id=registry.getId(value);
        if(id==null)throw new IllegalStateException("UNREGISTERED_SNAPSHOT_VALUE "+kind);
        return Map.of("registry",kind,"id",id.toString());
    }
    private static Object leaf(Object value){
        if(value instanceof ExternalScreenContext)return Map.of("external","FABRIC_SCREEN_CONTEXT");
        if(value instanceof EntityAttribute attribute)return registered(Registry.ATTRIBUTE,attribute,"minecraft:attribute");
        if(value instanceof StatusEffect effect)return registered(Registry.STATUS_EFFECT,effect,"minecraft:mob_effect");
        if(value instanceof Activity activity)return registered(Registry.ACTIVITY,activity,"minecraft:activity");
        if(value instanceof Class<?> type)return Map.of("classRef",type.getName());
        if(value instanceof PlayerAdvancementTracker)return Map.of("external","ADVANCEMENT_TRACKER");
        if(value instanceof ServerRecipeBook)return Map.of("external","RECIPE_BOOK");
        if(value instanceof ServerStatHandler)return Map.of("external","STAT_HANDLER");
        if(value instanceof ScreenHandler)return Map.of("external","SCREEN_HANDLER");
        if(value instanceof Identifier id)return Map.of("identifier",id.toString());
        if(value instanceof RegistryKey<?> key)return Map.of("registryKey",key.getValue().toString());
        if(value instanceof Tag<?>){
            // CachedTag.getValues() can refresh its cache. Read identifier fields directly instead.
            List<Identifier> ids=ReadOnlyStateGraph.fields(value).values().stream().filter(v->v instanceof Identifier).map(v->(Identifier)v).toList();
            if(ids.size()==1)return Map.of("tagReference",ids.get(0).toString(),"requiresRegistryBinding",true);
        }
        if(value instanceof Property<?> property)return Map.of("property",property.getName(),"propertyType",property.getClass().getName());
        if(value instanceof FluidState state){
            Map<String,String> properties=new TreeMap<>();for(var entry:state.getEntries().entrySet())properties.put(entry.getKey().getName(),propertyValue(entry.getKey(),entry.getValue()));
            return Map.of("fluidState",Registry.FLUID.getId(state.getFluid()).toString(),"properties",Map.copyOf(properties));
        }
        if(value instanceof Fluid fluid)return Map.of("fluid",Registry.FLUID.getId(fluid).toString());
        if(value instanceof Entity e)return Map.of("entityRef",e.getUuid().toString());
        if(value instanceof World)return Map.of("external","WORLD");
        if(value instanceof MinecraftServer)return Map.of("external","SERVER");
        if(value instanceof EntityType<?> e)return Map.of("entityType",Registry.ENTITY_TYPE.getId(e).toString());
        if(value instanceof BlockState state)return Map.of("blockState",state.toString());
        if(value instanceof Block block)return Map.of("block",Registry.BLOCK.getId(block).toString());
        if(value instanceof Item item)return Map.of("item",Registry.ITEM.getId(item).toString());
        if(value instanceof BlockPos p)return Map.of("blockPos",List.of(p.getX(),p.getY(),p.getZ()));
        if(value instanceof Vec3d v)return Map.of("vec3",List.of(v.x,v.y,v.z));
        if(value instanceof Box b)return Map.of("box",List.of(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ));
        String name=value.getClass().getName();
        if(value instanceof Thread || value instanceof ClassLoader || value instanceof ClientConnection || value instanceof ServerPlayNetworkHandler || name.startsWith("java.util.concurrent.locks."))return Map.of("external",name);
        return null;
    }
}
