package com.fredoseep.combat.sandbox;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.level.ServerWorldProperties;

/** Fixed owned fixture: coupled native AI, travel and actual arrow tick collision/damage.
 * This is repeatability of a controlled schedule, NOT reproduction of source future ticks. */
public final class CombatCoupledTrial {
    private CombatCoupledTrial(){}
    private static final long SEED=190001L;
    public static Map<String,Object> verify()throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        int width=49,height=11;BlockState[] states=new BlockState[width*width*height];int index=0;
        for(int y=0;y<height;y++)for(int z=-24;z<=24;z++)for(int x=-24;x<=24;x++)states[index++]=y<=3?Blocks.STONE.getDefaultState():Blocks.AIR.getDefaultState();
        try(CombatShadowServerWorld world=new CombatShadowServerWorld(Map.of("dimension","minecraft:overworld","worldTick",0),new CombatShadowTerrain(new int[]{-24,0,-24,24,10,24},states))){return world.runOwnedCoupledTrial();}
    }
    static Map<String,Object> runInWorld(ServerWorld world)throws Exception{
        ServerPlayerEntity player=CombatShadowPlayer.createTravel(world,id("player"),GameMode.SURVIVAL);player.refreshPositionAndAngles(.5,4,.5,0,0);player.stepHeight=.6f;player.getAttributes().getCustomInstance(EntityAttributes.GENERIC_MAX_HEALTH).setBaseValue(40);player.setHealth(40);player.getRandom().setSeed(SEED);
        List<SeededSkeleton> mobs=new ArrayList<>();Set<Long> tickets=new LinkedHashSet<>();List<Object> steps=new ArrayList<>();Set<UUID> seenArrows=new HashSet<>(),shooters=new HashSet<>();int arrowTicks=0,hits=0,boundaryDiscards=0;boolean cleanup=false;CombatSimulationClock clock=new CombatSimulationClock(0);
        try(clock;var registration=CombatShadowPlayer.register(world,player)){
            try{
                for(int i=0;i<2;i++){SeededSkeleton mob=new SeededSkeleton(world,i);mob.setUuid(id("skeleton-"+i));mob.refreshPositionAndAngles(i==0?-4.5:5.5,4,7.5,180,0);mob.bodyYaw=mob.headYaw=mob.prevBodyYaw=mob.prevHeadYaw=180;mob.setAiDisabled(true);mob.equipStack(EquipmentSlot.MAINHAND,new ItemStack(Items.BOW));mob.getRandom().setSeed(SEED+100+i);if(!world.spawnEntity(mob))throw fail("MOB_REGISTER");mobs.add(mob);}
                mobs.sort(Comparator.comparing(m->m.getUuid().toString()));for(SeededSkeleton mob:mobs){ready(world,mob,tickets);mob.setTarget(player);mob.setAiDisabled(false);}world.random.setSeed(SEED);
                for(int tick=1;tick<=CombatCoupledContract.TICKS;tick++){
                    List<ArrowEntity> oldArrows=arrows(world);List<Object> impacts=new ArrayList<>();int tickArrowCalls=0,tickDiscards=0;clock.advanceTicks(1);((ServerWorldProperties)world.getLevelProperties()).setTime(tick);
                    try(var scope=clock.enter()){
                        player.age++;player.tick();player.baseTick();Vec3d v=player.getVelocity();player.setVelocity(CombatMovementChain.deadzone(v.x),CombatMovementChain.deadzone(v.y),CombatMovementChain.deadzone(v.z));player.travel(tick<=20?new Vec3d(.2,0,0):Vec3d.ZERO);
                        for(SeededSkeleton mob:mobs){if(!mob.isAlive())throw fail("FIXTURE_MOB_DIED");ready(world,mob,tickets);int age=mob.age;world.tickEntity(mob);if(mob.age!=age+1)throw fail("MOB_TICK_NOT_ADVANCED");}
                        for(ArrowEntity arrow:oldArrows){if(arrow.removed)continue;if(Math.abs(arrow.getX())>21 || Math.abs(arrow.getZ())>21 || arrow.getY()<1 || arrow.getY()>8){world.removeEntity(arrow);boundaryDiscards++;tickDiscards++;continue;}ready(world,arrow,tickets);float health=player.getHealth(),absorption=player.getAbsorptionAmount();int age=arrow.age;world.tickEntity(arrow);if(arrow.age!=age+1)throw fail("ARROW_TICK_NOT_ADVANCED");arrowTicks++;tickArrowCalls++;if(player.getHealth()<health || player.getAbsorptionAmount()<absorption){hits++;impacts.add(Map.of("arrow",arrow.getUuid().toString(),"healthBefore",health,"healthAfter",player.getHealth(),"absorptionBefore",absorption,"absorptionAfter",player.getAbsorptionAmount()));}if(arrow.removed)world.removeEntity(arrow);}
                    }
                    if(!player.isAlive())throw fail("FIXTURE_PLAYER_DIED");List<Object> projectileRows=new ArrayList<>();for(ArrowEntity arrow:arrows(world)){Entity owner=arrow.getOwner();if(owner==null || !mobs.contains(owner))throw fail("ARROW_OWNER");seenArrows.add(arrow.getUuid());shooters.add(owner.getUuid());projectileRows.add(Map.of("uuid",arrow.getUuid().toString(),"owner",owner.getUuid().toString(),"position",vec(arrow.getPos()),"velocity",vec(arrow.getVelocity()),"age",arrow.age,"damage",arrow.getDamage(),"stateHash",CombatSnapshotIO.hash(CombatArrowStepState.capture(arrow))));}
                    List<Object> mobRows=new ArrayList<>();for(SeededSkeleton mob:mobs)mobRows.add(Map.of("uuid",mob.getUuid().toString(),"position",vec(mob.getPos()),"velocity",vec(mob.getVelocity()),"age",mob.age,"usingBow",mob.isUsingItem(),"target",mob.getTarget()==null?"":mob.getTarget().getUuid().toString(),"health",mob.getHealth(),"rngHash",CombatSnapshotIO.hash(CombatRandomState.capture(mob.getRandom()).projection())));
                    steps.add(Map.of("tick",tick,"player",Map.of("position",vec(player.getPos()),"velocity",vec(player.getVelocity()),"health",player.getHealth(),"hurtTime",player.hurtTime,"timeUntilRegen",player.timeUntilRegen),"mobs",mobRows,"arrows",projectileRows,"arrowTickCalls",tickArrowCalls,"boundaryDiscards",tickDiscards,"impacts",impacts));
                    if(tick%20==0)System.err.println("[FredoCoupled] tick="+tick+"/"+CombatCoupledContract.TICKS+" arrows="+seenArrows.size()+" hits="+hits+" health="+player.getHealth());
                }
            }finally{
                for(SeededSkeleton mob:mobs){mob.setAiDisabled(true);world.removeEntity(mob);}for(ArrowEntity arrow:arrows(world))world.removeEntity(arrow);for(long packed:tickets){ChunkPos chunk=new ChunkPos(packed);world.setChunkForced(chunk.x,chunk.z,false);if(world.getForcedChunks().contains(packed))throw fail("TICKET_RELEASE");}cleanup=mobs.stream().noneMatch(m->world.getEntity(m.getUuid())!=null) && arrows(world).isEmpty();
            }
        }
        if(world.getEntity(player.getUuid())!=null || world.getServer().getPlayerManager().getPlayer(player.getUuid())!=null)throw fail("PLAYER_CLEANUP");
        Map<String,Object> r=new LinkedHashMap<>(Map.ofEntries(Map.entry("schema","fredobot-coupled-trial/1"),Map.entry("specHash",CombatSnapshotIO.hash(CombatCoupledContract.spec())),Map.entry("schedule",CombatCoupledContract.SCHEDULE),Map.entry("ticks",CombatCoupledContract.TICKS),Map.entry("playerTickCalls",CombatCoupledContract.TICKS),Map.entry("playerBaseTickCalls",CombatCoupledContract.TICKS),Map.entry("playerTravelCalls",CombatCoupledContract.TICKS),Map.entry("mobTickCalls",CombatCoupledContract.TICKS*2),Map.entry("arrowTickCalls",arrowTicks),Map.entry("arrowsLaunched",seenArrows.size()),Map.entry("shootersObserved",shooters.size()),Map.entry("acceptedPlayerHits",hits),Map.entry("boundaryArrowDiscards",boundaryDiscards),Map.entry("interTickStateRestores",0),Map.entry("serverWorldTickCalls",0),Map.entry("steps",steps),Map.entry("traceHash",CombatSnapshotIO.hash(Map.of("steps",steps)))));
        for(String flag:List.of("trialCompleted","continuousStateCarried","nativeAiUsed","nativeArrowCollisionAndDamageUsed","ownedSeededArrowFactory","temporaryTicketsReleased"))r.put(flag,true);r.put("entityCleanupVerified",cleanup);r.put("clockCleanupVerified",clock.cleanupVerified());
        for(String flag:List.of("restoredSourceActors","sourceFutureTicksCompared","fullClientTickCompared","fullWorldTickCompared","sourceProjectileRngPredicted","nativeReplayReady"))r.put(flag,false);r.put("sourceObserverWrites",0);r.put("sourceObserverRngDraws",0);CombatCoupledContract.verify(r);return Map.copyOf(r);
    }
    private static final class SeededSkeleton extends SkeletonEntity {
        private final int slot;private int shots;
        SeededSkeleton(ServerWorld world,int slot){super(EntityType.SKELETON,world);this.slot=slot;}
        @Override protected PersistentProjectileEntity createArrowProjectile(ItemStack stack,float pull){
            ArrowEntity arrow=new ArrowEntity(world,this);arrow.setUuid(id("skeleton-"+slot+"/arrow-"+ ++shots));CombatArrowLaunchCapture.generator(arrow).setSeed(SEED+10000L*slot+shots);arrow.applyEnchantmentEffects(this,pull);return arrow;
        }
    }
    private static void ready(ServerWorld world,Entity entity,Set<Long> tickets){ChunkPos chunk=new ChunkPos(entity.getBlockPos());long packed=chunk.toLong();if(!world.getForcedChunks().contains(packed)){tickets.add(packed);world.setChunkForced(chunk.x,chunk.z,true);}long deadline=System.nanoTime()+5_000_000_000L;while(!world.getChunkManager().shouldTickEntity(entity)){if(System.nanoTime()>deadline)throw fail("CHUNK_READY_TIMEOUT "+entity.getBlockPos());world.getChunkManager().executeQueuedTasks();Thread.yield();}world.checkChunk(entity);if(!entity.updateNeeded)throw fail("ENTITY_NOT_REGISTERED_FOR_TICK");}
    private static List<ArrowEntity> arrows(ServerWorld world){List<ArrowEntity> result=new ArrayList<>();for(Entity e:world.iterateEntities())if(e instanceof ArrowEntity a && !a.removed)result.add(a);result.sort(Comparator.comparing(e->e.getUuid().toString()));return result;}
    private static UUID id(String suffix){return UUID.nameUUIDFromBytes(("fredobot/coupled/190/"+suffix).getBytes(StandardCharsets.UTF_8));}
    private static List<Double> vec(Vec3d v){return List.of(v.x,v.y,v.z);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("COUPLED_TRIAL_"+reason);}
}
