package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.potion.Potion;
import net.minecraft.potion.Potions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.World;

/** One completed tick per observed arrow, maximum four samples. Source hooks only read.
 * Dry plain arrows with no nearby entity except their unmounted owner are accepted.
 * Unsupported contexts are explicit skips, never relabelled as empty space. */
public final class CombatArrowStepCapture {
    private CombatArrowStepCapture(){}
    private static Session active;
    private static final int LIMIT=4;
    private static final Set<String> BLOCKS=Set.of("minecraft:air","minecraft:stone","minecraft:dirt","minecraft:grass_block","minecraft:bedrock","minecraft:oak_slab","minecraft:oak_stairs","minecraft:oak_fence");
    private static final class Session {
        final MinecraftServer server;final Set<UUID> owners;final List<Object> samples=new ArrayList<>(),skips=new ArrayList<>(),issues=new ArrayList<>();final Set<UUID> seen=new HashSet<>();final IdentityHashMap<ArrowEntity,Map<String,Object>> pending=new IdentityHashMap<>();
        Session(MinecraftServer server,List<UUID> owners){this.server=server;this.owners=Set.copyOf(owners);}
    }
    public static synchronized void arm(MinecraftServer server,List<UUID> owners){if(server==null || owners.isEmpty() || owners.size()>LIMIT)throw new IllegalArgumentException("ARROW_STEP_SESSION");active=new Session(server,owners);}
    public static synchronized void stop(MinecraftServer server){if(active!=null && active.server==server)active=null;}
    public static synchronized int ownerCount(MinecraftServer server,List<UUID> owners){if(active==null || active.server!=server || !active.owners.equals(Set.copyOf(owners)))return 0;return (int)active.samples.stream().map(v->map(v).get("owner")).distinct().count();}
    public static synchronized Map<String,Object> diagnostics(MinecraftServer server){Session session=active;if(session==null || session.server!=server)return Map.of("status","INACTIVE");return Map.of("sampleCount",session.samples.size(),"skips",List.copyOf(session.skips),"issues",List.copyOf(session.issues));}
    public static synchronized Map<String,Object> snapshot(ServerWorld world,List<String> owners){Session session=active;boolean match=session!=null && session.server==world.getServer() && session.owners.stream().map(UUID::toString).sorted().toList().equals(owners.stream().sorted().toList());return Map.of("schema","fredobot-arrow-step-capture/1","status",match?"ARMED":"INACTIVE","samples",match?List.copyOf(session.samples):List.of(),"skips",match?List.copyOf(session.skips):List.of(),"issues",match?List.copyOf(session.issues):List.of(),"sourceRngDrawsByObserver",0,"sourceEntityWritesByObserver",0);}
    public static synchronized void before(ArrowEntity arrow){
        Session session=active;if(session==null || arrow.getClass()!=ArrowEntity.class || Boolean.getBoolean("fredobot.shadow.native") || !(arrow.world instanceof ServerWorld world) || world.getServer()!=session.server || !session.server.isOnThread() || session.seen.contains(arrow.getUuid()) || session.samples.size()+session.pending.size()>=LIMIT)return;
        try{UUID id=(UUID)read(unique(ProjectileEntity.class,UUID.class),arrow);if(!session.owners.contains(id))return;long count=session.samples.stream().filter(v->id.toString().equals(map(v).get("owner"))).count();if(count>=LIMIT/session.owners.size())return;
            Entity owner=world.getEntity(id);if(!(owner instanceof SkeletonEntity skeleton) || !owner.isAlive() || owner.hasVehicle() || !owner.getPassengerList().isEmpty())throw new UnsupportedOperationException("OWNER_CONTEXT");
            Map<String,Object> state=CombatArrowStepState.capture(arrow);if(arrow.hasVehicle() || !arrow.getPassengerList().isEmpty() || CombatArrowStepState.inGround(state) || arrow.isNoClip() || arrow.getPierceLevel()!=0 || read(unique(ArrowEntity.class,Potion.class),arrow)!=Potions.EMPTY || !((Set<?>)read(unique(ArrowEntity.class,Set.class),arrow)).isEmpty())throw new UnsupportedOperationException("ARROW_PROFILE");
            if(world.isRaining() || world.isThundering() || !"minecraft:overworld".equals(world.getRegistryKey().getValue().toString()))throw new UnsupportedOperationException("WORLD_ENVIRONMENT");
            Box query=arrow.getBoundingBox().stretch(arrow.getVelocity()).expand(1);if(Boolean.TRUE.equals(read(unique(ProjectileEntity.class,boolean.class),arrow)) && query.intersects(owner.getBoundingBox()))throw new UnsupportedOperationException("OWNER_POTENTIAL_ENTITY_HIT");if(!world.getEntities(Entity.class,query,entity->entity!=arrow && entity!=owner).isEmpty())throw new UnsupportedOperationException("OTHER_ENTITY_IN_COLLISION_ENVELOPE");
            Map<String,Object> context=terrain(world,arrow.getBoundingBox().stretch(arrow.getVelocity()).expand(2).union(owner.getBoundingBox().expand(1)));Box box=owner.getBoundingBox();Map<String,Object> ownerState=Map.of("uuid",id.toString(),"position",List.of(owner.getX(),owner.getY(),owner.getZ()),"box",List.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ),"pose",owner.getPose().name(),"health",skeleton.getHealth());
            Map<String,Object> frame=new LinkedHashMap<>();frame.put("schema","fredobot-arrow-step-sample/1");frame.put("owner",id.toString());frame.put("projectile",arrow.getUuid().toString());frame.put("worldTick",world.getTime());frame.put("worldTimeOfDay",world.getTimeOfDay());frame.put("dimension",world.getRegistryKey().getValue().toString());frame.put("before",state);frame.put("ownerState",ownerState);frame.put("terrain",context);session.pending.put(arrow,frame);
        }catch(UnsupportedOperationException skip){if(session.skips.size()<16)session.skips.add(Map.of("arrow",arrow.getUuid().toString(),"reason",skip.getMessage()));}catch(RuntimeException failure){issue(session,"HEAD",failure);}
    }
    public static synchronized void after(ArrowEntity arrow){Session session=active;if(session==null || Boolean.getBoolean("fredobot.shadow.native") || !session.server.isOnThread())return;Map<String,Object> frame=session.pending.remove(arrow);if(frame==null)return;try{frame.put("after",CombatArrowStepState.capture(arrow));session.samples.add(Map.copyOf(frame));session.seen.add(arrow.getUuid());}catch(RuntimeException failure){issue(session,"RETURN",failure);}}
    static Map<String,Object> terrain(World world,Box box){
        int minX=(int)Math.floor(box.minX),maxX=(int)Math.floor(box.maxX),minY=Math.max(0,(int)Math.floor(box.minY)),maxY=Math.min(255,(int)Math.floor(box.maxY)),minZ=(int)Math.floor(box.minZ),maxZ=(int)Math.floor(box.maxZ);long volume=(long)(maxX-minX+1)*(maxY-minY+1)*(maxZ-minZ+1);if(volume<=0 || volume>4096)throw new UnsupportedOperationException("TERRAIN_VOLUME");
        Map<Long,Chunk> chunks=new LinkedHashMap<>();for(int x=minX>>4;x<=maxX>>4;x++)for(int z=minZ>>4;z<=maxZ>>4;z++){Chunk chunk=world.getChunkManager().getWorldChunk(x,z);if(chunk==null)throw new UnsupportedOperationException("TERRAIN_NOT_LOADED");chunks.put(((long)x<<32)^(z&0xffffffffL),chunk);}
        Map<BlockState,Integer> ids=new LinkedHashMap<>();List<Object> palette=new ArrayList<>(),cells=new ArrayList<>();for(int y=minY;y<=maxY;y++)for(int z=minZ;z<=maxZ;z++)for(int x=minX;x<=maxX;x++){BlockState block=chunks.get(((long)(x>>4)<<32)^((z>>4)&0xffffffffL)).getBlockState(new BlockPos(x,y,z));if(!block.getFluidState().isEmpty() || !BLOCKS.contains(Registry.BLOCK.getId(block.getBlock()).toString()))throw new UnsupportedOperationException("NON_DRY_OR_NON_INERT_BLOCK");Integer index=ids.get(block);if(index==null){index=ids.size();ids.put(block,index);palette.add(CombatShadowTerrain.describe(block));}cells.add(index);}return Map.of("bounds",List.of(minX,minY,minZ,maxX,maxY,maxZ),"cellOrder","Y_Z_X","terrainPalette",palette,"cells",cells);
    }
    private static void issue(Session session,String phase,RuntimeException failure){if(session.issues.size()<8){session.issues.add(Map.of("phase",phase,"error",failure.toString()));System.err.println("[FredoArrowStepObserver] "+phase+" "+failure);}}
}
