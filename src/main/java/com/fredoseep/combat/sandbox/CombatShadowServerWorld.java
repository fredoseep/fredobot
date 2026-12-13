package com.fredoseep.combat.sandbox;

import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.Lifecycle;
import net.minecraft.datafixer.Schemas;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayerEntity;
import java.util.LinkedHashMap;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.datafixer.NbtOps;
import net.minecraft.resource.DataPackSettings;
import net.minecraft.resource.DefaultResourcePack;
import net.minecraft.resource.ResourcePackManager;
import net.minecraft.resource.ResourcePackProfile;
import net.minecraft.resource.ServerResourceManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerManager;
import net.minecraft.server.WorldGenerationProgressListener;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.registry.RegistryKey;
import net.minecraft.util.registry.RegistryTracker;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.World;
import net.minecraft.world.Heightmap;
import net.minecraft.world.biome.Biomes;
import java.util.EnumSet;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.gen.chunk.FlatChunkGenerator;
import net.minecraft.world.gen.chunk.FlatChunkGeneratorConfig;
import net.minecraft.world.gen.chunk.StructuresConfig;
import net.minecraft.world.level.LevelInfo;
import net.minecraft.world.level.LevelProperties;
import net.minecraft.world.level.ServerWorldProperties;
import net.minecraft.world.level.storage.LevelStorage;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import java.io.IOException;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Fresh isolated overworld fixture. Never loads the user's save; snapshot actors are recreated here.
 * Only created behind the worker guard. Does not call setupServer/runServer or bind a socket. */
public final class CombatShadowServerWorld implements AutoCloseable {
    private final Path directory;
    private LevelStorage.Session session;
    private ServerResourceManager resources;
    private ResourcePackManager<ResourcePackProfile> packs;
    private Host server;
    private BoundedWorld world;
    private boolean closed;
    private boolean brainVerified,attributesVerified,attributeCallbacksVerified,goalsVerified,actionsVerified,damageVerified,trialConsumed;
    private CombatActorBase.Restored actorBases;
    private CombatActorIndex actorIndex;
    private CombatNavigationState.Restored navigationState;
    private CombatMotionState.Restored motionState;
    private CombatRandomRestore.Restored randomState;
    private CombatSimulationClock simulationClock;
    private Map<String,Object> clockReport;
    private final Map<String,String> trialRestoreHashes=new LinkedHashMap<>();
    private static final WorldGenerationProgressListener PROGRESS=new WorldGenerationProgressListener(){
        public void start(ChunkPos pos){}public void setChunkStatus(ChunkPos pos,ChunkStatus status){}public void stop(){}
    };
    public CombatShadowServerWorld(Map<String,Object> snapshot,CombatShadowTerrain terrain)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IOException("SHADOW_WORLD_REQUIRES_WORKER");
        if(!"minecraft:overworld".equals(snapshot.get("dimension")))throw new IOException("SHADOW_WORLD_BOOTSTRAP_OVERWORLD_ONLY");
        Path root=Path.of(System.getProperty("fredobot.shadow.worldRoot","worlds")).toAbsolutePath().normalize();Files.createDirectories(root);directory=Files.createTempDirectory(root,"job-");
        try{
            System.err.println("[FredoShadow] world bootstrap: resources");
            resources=ServerResourceManager.reload(List.of(new DefaultResourcePack("minecraft")),CommandManager.RegistrationEnvironment.ALL,2,Runnable::run,Runnable::run).join();
            resources.loadRegistryTags();packs=new ResourcePackManager<>(ResourcePackProfile::new);
            RegistryTracker.Modifiable tracker=RegistryTracker.create();
            LevelStorage storage=new LevelStorage(root,root.resolve("backups"),Schemas.getFixer());session=storage.createSession(directory.getFileName().toString());
            CompoundTag ruleTag=new CompoundTag();for(String key:List.of("doMobSpawning","doDaylightCycle","doWeatherCycle","doFireTick","doPatrolSpawning","doTraderSpawning"))ruleTag.putString(key,"false");ruleTag.putString("randomTickSpeed","0");
            GameRules rules=new GameRules(new Dynamic<>(NbtOps.INSTANCE,ruleTag));
            LevelInfo info=new LevelInfo("Fredo shadow fixture",GameMode.ADVENTURE,false,Difficulty.NORMAL,false,rules,DataPackSettings.SAFE_MODE);
            GeneratorOptions options=new GeneratorOptions(0L,false,false,DimensionType.method_28517(0L));
            LevelProperties properties=new LevelProperties(info,options,Lifecycle.stable());properties.setTime(((Number)snapshot.get("worldTick")).longValue());properties.setTimeOfDay(18000);properties.setInitialized(true);
            server=new Host(tracker,session,properties,packs,resources);server.setPlayerManager(new PlayerManager(server,tracker,session.method_27427(),1){});
            FlatChunkGeneratorConfig flat=new FlatChunkGeneratorConfig(new StructuresConfig(Optional.empty(),Map.of()));flat.setBiome(Biomes.PLAINS);flat.getLayers().clear();flat.updateLayerBlocks();
            System.err.println("[FredoShadow] world bootstrap: create ServerWorld");
            world=new BoundedWorld(server,session,properties,new FlatChunkGenerator(flat));server.world=world;
            world.savingDisabled=true;world.setWeather(0,0,false,false);
            installTerrain(terrain);
        }catch(Exception | Error failure){try{close();}catch(Exception cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    private void installTerrain(CombatShadowTerrain terrain){
        int[] previous=world.bounds;world.bounds=null;
        try{
            int[] b=terrain.bounds();
            // Only request chunks intersecting the snapshot. Internal vanilla generation dependencies
            // stay in this new void world, never in the real integrated server.
            for(int x=b[0]>>4;x<=b[3]>>4;x++)for(int z=b[2]>>4;z<=b[5]>>4;z++)world.getChunk(x,z);
            System.err.println("[FredoShadow] world bootstrap: install snapshot sections");
            for(int y=b[1];y<=b[4];y++)for(int z=b[2];z<=b[5];z++)for(int x=b[0];x<=b[3];x++){
                WorldChunk chunk=world.getChunk(x>>4,z>>4);ChunkSection[] sections=chunk.getSectionArray();int section=y>>4;
                if(sections[section]==null || sections[section]==WorldChunk.EMPTY_SECTION)sections[section]=new ChunkSection(section<<4);
                // Raw fixture population: do not fire neighbour updates, fluids or block callbacks.
                sections[section].setBlockState(x&15,y&15,z&15,terrain.getBlockState(new BlockPos(x,y,z)));
            }
            for(int x=b[0]>>4;x<=b[3]>>4;x++)for(int z=b[2]>>4;z<=b[5]>>4;z++)Heightmap.populateHeightmaps(world.getChunk(x,z),EnumSet.of(Heightmap.Type.MOTION_BLOCKING,Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,Heightmap.Type.OCEAN_FLOOR,Heightmap.Type.WORLD_SURFACE));
            world.bounds=b;
        }catch(RuntimeException | Error failure){world.bounds=previous;throw failure;}
    }
    /** Update only the owned block view, never the continuous player's state. */
    void installObservedMovementTerrain(Map<String,Object> sample){
        if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null)throw new IllegalStateException("MOVEMENT_CHAIN_TERRAIN_OWNERSHIP");installTerrain(CombatShadowTerrain.restore(sample));
    }
    public Map<String,Object> validate(CombatShadowTerrain expected)throws Exception{
        int[] b=expected.bounds();List<BlockState> observed=new ArrayList<>();for(int y=b[1];y<=b[4];y++)for(int z=b[2];z<=b[5];z++)for(int x=b[0];x<=b[3];x++)observed.add(world.getBlockState(new BlockPos(x,y,z)));
        Map<String,Object> worldTerrain=new CombatShadowTerrain(b,observed.toArray(BlockState[]::new)).fingerprint(world);
        if(!CombatSnapshotIO.hash(expected.fingerprint()).equals(CombatSnapshotIO.hash(worldTerrain)))throw new IOException("SHADOW_SERVER_WORLD_TERRAIN_MISMATCH");
        for(BlockPos outside:List.of(new BlockPos(b[0]-1,b[1],b[2]),new BlockPos(b[3]+1,b[1],b[2]),new BlockPos(b[0],b[1]-1,b[2]),new BlockPos(b[0],b[4]+1,b[2]),new BlockPos(b[0],b[1],b[2]-1),new BlockPos(b[0],b[1],b[5]+1))){
            if(outside.getY()<0 || outside.getY()>255){if(world.getBlockState(outside).getBlock()!=Blocks.VOID_AIR || !world.getFluidState(outside).isEmpty())throw new IOException("SHADOW_WORLD_BUILD_HEIGHT_SEMANTICS");continue;}
            boolean rejected=false;try{world.getBlockState(outside);}catch(IllegalStateException error){rejected=error.getMessage().startsWith("SHADOW_WORLD_OUTSIDE_SNAPSHOT");}if(!rejected)throw new IOException("SHADOW_WORLD_BOUNDARY_NOT_GUARDED");
        }
        System.err.println("[FredoShadow] world bootstrap: controlled world/entity tick");
        long before=world.getTime();world.tick(()->true);long after=world.getTime();if(after!=before+1)throw new IOException("SHADOW_WORLD_TICK_NOT_ADVANCED");
        ZombieEntity marker=new ZombieEntity(EntityType.ZOMBIE,world);marker.setAiDisabled(true);marker.setNoGravity(true);marker.setUuid(UUID.randomUUID());
        marker.refreshPositionAndAngles((b[0]+b[3])*.5+.5,Math.min(b[4]-1,b[1]+6),(b[2]+b[5])*.5+.5,0,0);
        if(!world.spawnEntity(marker))throw new IOException("SHADOW_FIXTURE_ENTITY_NOT_SPAWNED");int age=marker.age;
        int chunkX=marker.getBlockPos().getX()>>4,chunkZ=marker.getBlockPos().getZ()>>4;world.setChunkForced(chunkX,chunkZ,true);
        long readyDeadline=System.nanoTime()+5_000_000_000L;
        while(!world.getChunkManager().shouldTickEntity(marker) && System.nanoTime()<readyDeadline){world.getChunkManager().executeQueuedTasks();Thread.yield();}
        if(!world.getChunkManager().shouldTickEntity(marker))throw new IOException("SHADOW_ENTITY_CHUNK_NOT_TICKING");
        try{world.tickEntity(marker);if(marker.age!=age+1)throw new IOException("SHADOW_FIXTURE_ENTITY_TICK_NOT_ADVANCED");}finally{world.removeEntity(marker);}
        return Map.ofEntries(Map.entry("attributeCallbackContractReport",CombatAttributeCallbackState.contractProbe()),Map.entry("callbackContractReport",CombatCallbackContractProbe.validate(world)),Map.entry("schema","fredobot-shadow-world/1"),Map.entry("worldType","ServerWorld"),Map.entry("blockFluidBoundaryGuardVerified",true),Map.entry("blockEntitySupport",false),Map.entry("dimension",world.getRegistryKey().getValue().toString()),
                Map.entry("worldTickBefore",before),Map.entry("worldTickAfter",after),Map.entry("fixtureEntityTickDelta",marker.age-age),Map.entry("fixtureEntityAiEnabled",false),
                Map.entry("terrainFingerprint",worldTerrain),Map.entry("networkBound",false),Map.entry("snapshotEntitiesRestored",false),Map.entry("biomeMode","VOID_PLAINS_FIXTURE"),Map.entry("resourceMode","VANILLA_BOOTSTRAP"));
    }
    public Map<String,Object> restoreBrainState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || closed)throw new IllegalStateException("BRAIN_STATE_REQUIRES_ACTORS");
        System.err.println("[FredoShadow] restoring empty-profile Brain projection; actor AI remains disabled");
        Map<String,Object> report=CombatBrainState.restore(world,snapshot);brainVerified=true;trialRestoreHashes.put("brain",CombatSnapshotIO.hash(snapshot));return report;
    }
    public Map<String,Object> restoreClockState(Map<String,Object> snapshot){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("CLOCK_STATE_WORKER_REQUIRED");
        if(closed || actorBases!=null || simulationClock!=null)throw new IllegalStateException("CLOCK_STATE_REQUIRES_FRESH_WORLD");
        System.err.println("[FredoShadow] binding source-epoch virtual clock; validating fixture navigation guards only");
        long origin=CombatSimulationClock.capturedOrigin(snapshot),sourceTick=((Number)snapshot.get("worldTick")).longValue(),sourceDay=((Number)snapshot.get("worldTimeOfDay")).longValue();
        ServerWorldProperties properties=(ServerWorldProperties)world.getLevelProperties();properties.setTime(sourceTick);properties.setTimeOfDay(sourceDay);simulationClock=new CombatSimulationClock(origin);
        Map<String,Object> probe=CombatNavigationClockProbe.validate(world,simulationClock);if(world.getTime()!=sourceTick || world.getTimeOfDay()!=sourceDay)throw new IllegalStateException("CLOCK_WORLD_TIME_MISMATCH");
        Map<String,Object> report=new LinkedHashMap<>(probe);report.put("schema","fredobot-clock-report/1");report.put("clockPolicy","SOURCE_EPOCH_VIRTUAL_TICKS");report.put("originNanos",origin);report.put("tickMillis",50);report.put("worldTick",sourceTick);report.put("worldTimeOfDay",sourceDay);report.put("clockRebased",true);report.put("ownerThreadScoped",true);report.put("aiStateRestored",false);report.put("restoredActorTicks",0);clockReport=Map.copyOf(report);return clockReport;
    }
    public Map<String,Object> clockStateReport(){
        if(!closed || simulationClock==null || clockReport==null)throw new IllegalStateException("CLOCK_REPORT_REQUIRES_CLOSE");
        Map<String,Object> report=new LinkedHashMap<>(clockReport);report.put("clockCleanupVerified",simulationClock.cleanupVerified());return Map.copyOf(report);
    }
    public Map<String,Object> restoreActorBases(Map<String,Object> snapshot)throws Exception{
        if(!(snapshot.get("actors") instanceof List<?> actors))throw new IOException("ACTOR_LIST_MISSING");
        System.err.println("[FredoShadow] restore actor base state and references; AI remains disabled");
        if(actorBases!=null)throw new IOException("SHADOW_ACTORS_ALREADY_RESTORED");
        CombatActorBase.Restored restored=CombatActorBase.restore(world,actors,this::createPlayer);
        actorIndex=new CombatActorIndex(world,restored,actors);actorBases=restored;trialRestoreHashes.put("actors",CombatSnapshotIO.hash(snapshot));
        Map<String,Object> report=new LinkedHashMap<>(restored.report());report.put("registeredInWorld",true);return Map.copyOf(report);
    }
    public Map<String,Object> restoreNavigationState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || closed)throw new IllegalStateException("NAVIGATION_STATE_REQUIRES_INDEXED_ACTORS");
        System.err.println("[FredoShadow] restoring navigation, paths and cache projections; no tick or search");
        if(simulationClock==null)throw new IllegalStateException("NAVIGATION_REQUIRES_CLOCK");navigationState=CombatNavigationState.restore(world,snapshot,simulationClock);markTrialStage("navigation",snapshot);return navigationState.report();
    }
    public Map<String,Object> restoreMotionState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || navigationState==null || closed)throw new IllegalStateException("MOTION_STATE_REQUIRES_NAVIGATION_AND_ACTORS");
        System.err.println("[FredoShadow] restoring movement/look/jump/body controllers and living scalars; no ticks");
        motionState=CombatMotionState.restore(world,snapshot,navigationState.bindings());markTrialStage("motion",snapshot);return motionState.report();
    }
    public Map<String,Object> restoreRandomState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || motionState==null || closed)throw new IllegalStateException("RANDOM_STATE_REQUIRES_MOTION_AND_ACTORS");
        System.err.println("[FredoShadow] restoring constructor-owned Random state; probe advances disposable copies only");
        randomState=CombatRandomRestore.restore(world,snapshot,motionState.bindings());markTrialStage("random",snapshot);return randomState.report();
    }
    public void verifyRandomState(){
        if(randomState==null || closed)throw new IllegalStateException("RANDOM_STATE_REQUIRES_OPEN_RESTORED_WORLD");
        CombatRandomRestore.verifyUnconsumed(randomState);
    }
    public Map<String,Object> restoreGoalState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || closed)throw new IllegalStateException("GOAL_STATE_REQUIRES_INDEXED_ACTORS");
        System.err.println("[FredoShadow] restoring Goal scalars and selector control owners; no AI tick");
        if(randomState==null)throw new IllegalStateException("GOAL_STATE_REQUIRES_RANDOM_BINDINGS");
        Map<String,Object> report=CombatGoalState.restore(world,snapshot,randomState.bindings());goalsVerified=true;trialRestoreHashes.put("goals",CombatSnapshotIO.hash(snapshot));return report;
    }
    public Map<String,Object> restoreAttributeRuntime(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || closed)throw new IllegalStateException("ATTRIBUTE_RUNTIME_REQUIRES_INDEXED_ACTORS");
        System.err.println("[FredoShadow] restoring attribute cache bits and tracked membership into owned containers");
        Map<String,Object> report=CombatAttributeRuntimeState.restore(world,snapshot);attributesVerified=true;trialRestoreHashes.put("attributes",CombatSnapshotIO.hash(snapshot));return report;
    }
    public Map<String,Object> verifyAttributeCallbacks(Map<String,Object> snapshot){
        if(actorBases==null || actorIndex==null || closed)throw new IllegalStateException("ATTRIBUTE_CALLBACK_REQUIRES_INDEXED_ACTORS");
        System.err.println("[FredoShadow] verifying attribute callback containers and frozen builders; no callbacks invoked");
        Map<String,Object> report=CombatAttributeCallbackState.verify(world,snapshot);attributeCallbacksVerified=true;trialRestoreHashes.put("attributeCallbacks",CombatSnapshotIO.hash(snapshot));return report;
    }
    public Map<String,Object> restoreDamageState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || closed)throw new IllegalStateException("DAMAGE_STATE_REQUIRES_INDEXED_ACTORS");
        System.err.println("[FredoShadow] restoring damage history; removed arrows stay unregistered, other external sources deferred");
        Map<String,Object> report=CombatDamageState.restore(world,snapshot);damageVerified=true;trialRestoreHashes.put("damage",CombatSnapshotIO.hash(snapshot));return report;
    }
    public Map<String,Object> restoreActionState(Map<String,Object> snapshot)throws Exception{
        if(actorBases==null || actorIndex==null || motionState==null || closed)throw new IllegalStateException("ACTION_STATE_REQUIRES_MOTION_AND_ACTORS");
        System.err.println("[FredoShadow] restoring active item aliases, byte flags and status effects; no ticks or effect hooks");
        Map<String,Object> report=CombatActionState.restore(world,snapshot);actionsVerified=true;trialRestoreHashes.put("action",CombatSnapshotIO.hash(snapshot));return report;
    }
    private boolean coupledTrialConsumed;
    public Map<String,Object> runOwnedCoupledTrial()throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null || coupledTrialConsumed)throw new IllegalStateException("COUPLED_TRIAL_REQUIRES_FRESH_OWNED_WORLD");coupledTrialConsumed=true;return CombatCoupledTrial.runInWorld(world);
    }
    public CombatDuplexReplay.Client openDuplexClient(Map<String,Object> initial,UUID uuid)throws Exception{if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null)throw new IllegalStateException("DUPLEX_FRESH_OWNED_WORLD_REQUIRED");return new CombatDuplexReplay.Client(this,world,initial,uuid);}
    public void runObservedTravelChain(List<?> frames)throws Exception{runObservedTravelChain(frames,Map.of());}
    public void runObservedTravelChain(List<?> frames,Map<String,Object> journal)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null || frames.isEmpty())throw new IllegalStateException("MOVEMENT_CHAIN_REQUIRES_FRESH_OWNED_WORLD");CombatMovementChainReplay.runInWorld(this,world,frames,journal);
    }
    public Map<String,Object> runObservedMovement(Map<String,Object> sample)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null)throw new IllegalStateException("MOVEMENT_REQUIRES_FRESH_OWNED_WORLD");return CombatMovementReplay.runInWorld(world,sample);
    }
    public Map<String,Object> runObservedArrowImpact(Map<String,Object> sample)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null)throw new IllegalStateException("ARROW_IMPACT_REQUIRES_FRESH_OWNED_WORLD");
        ((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)sample.get("worldTimeOfDay")).longValue());return CombatArrowImpactReplay.runInWorld(world,sample);
    }
    public Map<String,Object> runObservedArrowStep(Map<String,Object> sample)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || closed || actorBases!=null)throw new IllegalStateException("ARROW_STEP_REQUIRES_FRESH_OWNED_WORLD");
        ((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)sample.get("worldTimeOfDay")).longValue());return CombatArrowStepReplay.runInWorld(world,sample);
    }
    public Map<String,Object> verifyArrowLaunches(Map<String,Object> snapshot){
        if(closed || actorBases==null || actorIndex==null || randomState==null)throw new IllegalStateException("ARROW_LAUNCH_REPLAY_REQUIRES_ACTORS_AND_RNG");
        System.err.println("[FredoShadow] validating observed arrow launch inputs on unregistered native arrows");return CombatArrowLaunchReplay.verify(world,snapshot);
    }
    Map<String,Object> runScriptedCombat(Map<String,Object> initial,Map<String,Object> start,List<Double> script,int[] bounds,ServerPlayerEntity client,CombatObservedLaunchReplay.Plan replay,Long sampleSeed,CombatReactiveDodge controller)throws Exception{
        if(closed || actorBases==null || simulationClock==null || trialConsumed || trialRestoreHashes.size()!=10
                || trialRestoreHashes.values().stream().anyMatch(hash->!hash.equals(CombatSnapshotIO.hash(initial))))throw new IllegalStateException("SCRIPTED_COMBAT_REQUIRES_RESTORED_WORLD");
        trialConsumed=true;
        return CombatScriptedTrial.run(world,simulationClock,initial,start,script,bounds,client,replay,sampleSeed,controller);
    }
    Map<String,Object> scriptedClientContext(Map<String,Object> start)throws Exception{
        CombatPlayerChain.initialize(world,start);
        return CombatPlayerMotionState.capture(CombatPlayerCombatState.player(world,CombatRuntimeGraph.map(start.get("initialPlayerState"))));
    }
    public void runObservedMobTrace(Map<String,Object> journal)throws Exception{
        if(closed || actorBases==null || actorIndex==null || navigationState==null || motionState==null || randomState==null || simulationClock==null || !brainVerified || !attributesVerified || !attributeCallbacksVerified || !goalsVerified || !actionsVerified || !damageVerified || trialConsumed)throw new IllegalStateException("OBSERVED_MOB_REQUIRES_RESTORED_WORLD");
        if(trialRestoreHashes.values().stream().anyMatch(hash->!hash.equals(CombatSnapshotIO.hash(CombatRuntimeGraph.map(journal.get("initial"))))))throw new IllegalStateException("OBSERVED_MOB_RESTORE_INPUT");trialConsumed=true;CombatObservedMobReplay.runInWorld(world,journal,simulationClock,actorBases.entities());
    }
    public Map<String,Object> runNativeTickTrial(Map<String,Object> snapshot)throws Exception{
        if(closed || actorBases==null || actorIndex==null || navigationState==null || motionState==null || randomState==null || simulationClock==null || !brainVerified || !attributesVerified || !attributeCallbacksVerified || !goalsVerified || !actionsVerified || !damageVerified)throw new IllegalStateException("NATIVE_TICK_TRIAL_REQUIRES_ALL_RESTORE_STAGES");
        String trialInputHash=CombatSnapshotIO.hash(snapshot);if(trialRestoreHashes.size()!=10 || trialRestoreHashes.values().stream().anyMatch(hash->!hash.equals(trialInputHash)))throw new IllegalStateException("NATIVE_TICK_TRIAL_RESTORE_INPUT_MISMATCH stages="+trialRestoreHashes.keySet()+" mismatched="+trialRestoreHashes.entrySet().stream().filter(e->!e.getValue().equals(trialInputHash)).map(Map.Entry::getKey).toList());
        if(trialConsumed)throw new IllegalStateException("NATIVE_TICK_TRIAL_ALREADY_CONSUMED");
        verifyRandomState();trialConsumed=true;System.err.println("[FredoShadow] exploratory one-tick native skeleton trial; static player/projectiles; NOT source replay equivalence");
        Map<String,Object> report=CombatNativeTickTrial.run(world,snapshot,simulationClock,actorBases.entities());System.err.println("[FredoShadow] native tick trial completed mobTicks="+report.get("mobEntityTicks")+" arrowsEmitted="+report.get("spawnedEntities")+" afterHash="+report.get("afterProjectionHash"));return report;
    }
    private void markTrialStage(String stage,Map<String,Object> snapshot){trialRestoreHashes.put(stage,CombatSnapshotIO.hash(snapshot));}
    private ServerPlayerEntity createPlayer(Map<String,Object> state){
        List<?> p=(List<?>)state.get("position");world.playerConstructionSpawn=new BlockPos(((Number)p.get(0)).doubleValue(),((Number)p.get(1)).doubleValue(),((Number)p.get(2)).doubleValue());
        try{return CombatShadowPlayer.create(world,UUID.fromString((String)state.get("uuid")),GameMode.valueOf((String)state.get("gameMode")));}finally{world.playerConstructionSpawn=null;}
    }
    public Map<String,Object> actorIndexReport(){if(!closed || actorIndex==null)throw new IllegalStateException("ACTOR_INDEX_REPORT_REQUIRES_CLOSE");return actorIndex.report();}
    @Override public void close()throws Exception{
        if(closed)return;closed=true;actorBases=null;navigationState=null;motionState=null;randomState=null;Exception failure=null;
        try{if(simulationClock!=null)simulationClock.close();}catch(Exception error){failure=error;}
        try{if(actorIndex!=null)actorIndex.close();}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}
        try{if(world!=null){world.bounds=null;world.close();}}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}
        try{if(server!=null)server.getNetworkIo().stop();}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}
        try{if(resources!=null)resources.close();if(packs!=null)packs.close();}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}
        try{if(session!=null)session.close();}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}
        try(var paths=Files.walk(directory)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}catch(Exception error){if(failure==null)failure=error;else failure.addSuppressed(error);}
        if(failure!=null)throw failure;
    }
    private static final class BoundedWorld extends ServerWorld {
        int[] bounds;
        BlockPos playerConstructionSpawn;
        @Override public BlockPos getSpawnPos(){return playerConstructionSpawn!=null?playerConstructionSpawn:super.getSpawnPos();}
        @Override public boolean doesNotCollide(Entity entity){return playerConstructionSpawn!=null || super.doesNotCollide(entity);}
        BoundedWorld(Host server,LevelStorage.Session session,LevelProperties properties,FlatChunkGenerator generator){
            super(server,Runnable::run,session,properties,World.OVERWORLD,DimensionType.OVERWORLD_REGISTRY_KEY,DimensionType.getOverworldDimensionType(),PROGRESS,generator,false,0L,List.of(),true);
        }
        // Outside the 1.16.1 build height, vanilla itself supplies VOID_AIR/empty fluid.
        // This is known world geometry; in-height uncaptured terrain still fails closed.
        private void check(BlockPos p){if(p.getY()<0 || p.getY()>255)return;int[] b=bounds;if(b!=null && (p.getX()<b[0] || p.getX()>b[3] || p.getY()<b[1] || p.getY()>b[4] || p.getZ()<b[2] || p.getZ()>b[5]))throw new IllegalStateException("SHADOW_WORLD_OUTSIDE_SNAPSHOT "+p.toShortString());}
        @Override public BlockState getBlockState(BlockPos p){check(p);return super.getBlockState(p);}
        @Override public FluidState getFluidState(BlockPos p){check(p);return super.getFluidState(p);}
        @Override public BlockEntity getBlockEntity(BlockPos p){check(p);if(bounds!=null)throw new IllegalStateException("SHADOW_WORLD_BLOCK_ENTITY_QUERY_UNSUPPORTED");return super.getBlockEntity(p);}
    }
    private static final class Host extends MinecraftServer {
        ServerWorld world;
        Host(RegistryTracker.Modifiable tracker,LevelStorage.Session session,LevelProperties properties,ResourcePackManager<ResourcePackProfile> packs,ServerResourceManager resources){
            super(Thread.currentThread(),tracker,session,properties,packs,Proxy.NO_PROXY,Schemas.getFixer(),resources,null,null,null,radius->PROGRESS);
        }
        @Override protected boolean setupServer(){throw new UnsupportedOperationException("NO_NETWORK_SERVER_LOOP");}
        @Override public int getOpPermissionLevel(){return 0;}
        @Override public int getFunctionPermissionLevel(){return 0;}
        @Override public boolean shouldBroadcastRconToOps(){return false;}
        @Override public boolean shouldReceiveFeedback(){return false;}
        @Override public boolean shouldTrackOutput(){return false;}
        @Override public boolean shouldBroadcastConsoleToOps(){return false;}
        @Override public Optional<String> getModdedStatusMessage(){return Optional.of("Fredo isolated fixture");}
        @Override public boolean isDedicated(){return false;}
        @Override public boolean isUsingNativeTransport(){return false;}
        @Override public boolean areCommandBlocksEnabled(){return false;}
        @Override public boolean isRemote(){return false;}
        @Override public boolean openToLan(GameMode mode,boolean cheats,int port){return false;}
        @Override public boolean isHost(GameProfile profile){return false;}
        @Override public ServerWorld getWorld(RegistryKey<World> key){return key.equals(World.OVERWORLD)?world:null;}
        @Override public Iterable<ServerWorld> getWorlds(){return world==null?List.of():List.of(world);}
        @Override public Set<RegistryKey<World>> getWorldRegistryKeys(){return world==null?Set.of():Set.of(World.OVERWORLD);}
    }
}
