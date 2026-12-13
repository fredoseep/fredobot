package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.CombatReactiveDodge;
import com.fredoseep.combat.sandbox.CombatOrbitPolicy;
import com.fredoseep.mixin.LiveDodgePlayerReadAccess;
import com.fredoseep.testing.CreativeTestContext;
import com.fredoseep.testing.CreativeWorldScenario;
import com.fredoseep.testing.TestBatch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/** A visible first-arrow timing test, isolated from the ordinary bot and capture runner. */
public final class LiveDodgeScenario implements CreativeWorldScenario {
    private static final Vec3d OPENING=new Vec3d(1,0,0);
    private static final int OPENING_TICKS=6, WEAPON_SLOT=1, COUNTER_TICKS=35;
    private static final Vec3d START=new Vec3d(0.5,4,0.5);
    private static final Vec3d SHOOTER_START=new Vec3d(0.5,4,9.5);
    private static final double ORBIT_RADIUS=CombatOrbitPolicy.RADIUS;
    private static final int OBSERVE_TICKS=16;
    private static volatile LiveDodgeScenario active;
    private enum Phase { SETUP, APPROACH, WAIT_PAUSE, RESUMING, COUNTER, FINISHED }
    private Phase phase=Phase.SETUP; // client thread only
    private volatile boolean closed;
    private final UUID shooter=UUID.randomUUID();
    private IntegratedServer server;
    private CompletableFuture<Integer> fixture;
    private CompletableFuture<Long> arm;
    private CompletableFuture<PostShot> postQuery;
    private volatile long contactTick=-1, nextArrowTick=-1;
    private int lastFixtureAttempt=-5, counterAge=-1, attackAge=-1;
    private Vec3d counterInput=Vec3d.ZERO, orbitInput=Vec3d.ZERO;
    private int orbitSide=1, fusionRejected, orbitBrakedTicks, counterDashes;
    private final List<Map<String,Object>> counterSamples=new ArrayList<>();
    private boolean counterSprint, reverseKnockback, pullUsedServerSample;
    private double attackCooldown;
    private volatile LiveReverseKnockbackAim.Plan pullAim;
    private volatile CounterObservation beforeCounter, afterCounter;
    private int postRequestedAge=-1,postSampleAge=-1,pullSampleAge=-1;
    private float targetHealthAtAttack;
    private PostShot post;
    private String counterEnd="NOT_STARTED";
    private boolean shooterSeen, armLogged;
    private String screenAtInterruption;
    private MinecraftClient client;
    private UUID playerId;
    private GameMenuScreen menu;
    // Only the integrated-server thread writes these marks. The client snapshots them.
    private volatile Launch launch;
    private volatile Frozen frozen;
    private volatile boolean wantsPause;
    private final Map<UUID,Sighting> sightings=new LinkedHashMap<>();
    private int setupAge,firstAppliedAge=-1;
    private long deadline,armedAt,approachAppliedAt,seenAt,pauseRequestedAt,clientPausedAt,plannedAt,resumeAt,appliedAt;
    private int seenAge=-1;
    private long seenWorldTick=-1,appliedClientWorldTick=-1;
    private int approachAppliedAge=-1;
    private final List<Map<String,Object>> openingSamples=new ArrayList<>();
    private Vec3d approachOrigin, lastApproachInput=OPENING, inputAtPauseRequest;
    private CombatReactiveDodge.LiveDodgePlan planned;
    private volatile LiveArrowCover.Plan coverPlan;
    private volatile CoverImpact coverImpact;
    private LiveArrowCover.Placement coverPlacement;
    private String coverDecision="NOT_EVALUATED";
    private long coverSentAt;
    private boolean scriptedSprint;
    private int orbitSampleAge=-1;
    private double orbitAngle, orbitDegreesPerTick;
    private double sideX, sideZ;
    private Map<String,Object> movementAtPauseRequest;
    private float healthAtPause,absorptionAtPause;
    private record Launch(UUID arrow,long tick,long nanos,double shooterRange,double travelSpeed){}
    private record Sighting(long nanos,int age,long tick){}
    private record Frozen(long tick,long nanos,CombatReactiveDodge.Shot shot,Box playerBox,float health,float absorption,int joinProtection){}
    private record CoverImpact(BlockPos block,long tick){}
    private record PostShot(long tick,boolean cleared,float playerHealth,float absorption,
                            float shooterHealth,int joinProtection,Vec3d shooterVelocity,int coverBlocksConfirmed,
                            Vec3d playerPosition,Vec3d shooterPosition,double knockbackResistance){}
    private record CounterObservation(long tick,Vec3d towardPlayer,Vec3d velocity,float health,float yaw,boolean sprinting){}

    @Override public String name(){return "combat_live_dodge";}
    @Override public boolean tickWhilePaused(){return true;}

    @Override public void start(CreativeTestContext c){
        client=c.client;
        server=client.getServer();
        playerId=client.player.getUuid();
        setupAge=client.player.age;
        deadline=System.nanoTime()+15_000_000_000L;
        c.command("/difficulty normal");
        c.command("/gamerule doMobSpawning false");
        c.command("/gamerule doDaylightCycle false");
        c.command("/time set midnight");
        c.command("/fill -16 3 -16 16 3 16 minecraft:stone");
        c.command("/fill -16 4 -16 16 10 16 minecraft:air");
        c.command("/tp @s 0.5 4 0.5 0 0");
        c.command("/effect clear @s");
        c.command("/effect give @s minecraft:instant_health 1 2 true");
        c.command("/replaceitem entity @s hotbar."+WEAPON_SLOT+" minecraft:stone_axe");
        c.command("/replaceitem entity @s hotbar.2 minecraft:cobblestone 2");
        c.command("/gamemode survival");
        c.phase("实机躲箭：准备场地，等待进入生存模式");
    }

    @Override public void tick(CreativeTestContext c){
        if(phase==Phase.FINISHED)return;
        if(System.nanoTime()>deadline){
            String reason=phase==Phase.SETUP?(fixture==null?"PLAYER_NOT_READY":
                    !fixture.isDone()?"SHOOTER_SPAWN_NOT_CONFIRMED":"SHOOTER_NOT_VISIBLE_TO_CLIENT"):
                    phase==Phase.APPROACH?(!armLogged?"SHOOTER_NOT_ARMED":"NO_MATCHING_ARROW"):
                    "TIMEOUT_"+phase;
            finish(c,TestBatch.Outcome.ERROR,"LIVE_DODGE_"+reason);
            return;
        }
        switch(phase){
            case SETUP -> {
                if(client.player.age-setupAge<25 || client.currentScreen!=null
                        || client.player.abilities.creativeMode || !client.player.isOnGround()
                        || client.player.getPos().squaredDistanceTo(START)>0.25)return;
                if(fixture==null){
                    if(client.player.age-lastFixtureAttempt<5)return;
                    lastFixtureAttempt=client.player.age;
                    fixture=spawnShooter();
                    c.phase("实机躲箭：等待骷髅出现在客户端");
                    return;
                }
                if(!fixture.isDone())return;
                int id=fixture.join();
                if(id<0){fixture=null;return;}
                Entity entity=client.world.getEntityById(id);
                if(!(entity instanceof SkeletonEntity) || !shooter.equals(entity.getUuid()))return;
                if(client.player.inventory.getStack(WEAPON_SLOT).getItem()!=Items.STONE_AXE)return;
                client.player.inventory.selectedSlot=WEAPON_SLOT;
                face(client.player,entity);
                shooterSeen=true;
                c.event("live_dodge_shooter_ready",Map.of("entityId",id,"uuid",shooter.toString(),
                        "position",vec(entity.getPos()),"clientAge",client.player.age));
                armedAt=System.nanoTime();
                phase=Phase.APPROACH;
                deadline=armedAt+8_000_000_000L;
                active=this;
                arm=armShooter();
                c.phase("实机躲箭：骷髅已确认，准备侧移");
            }
            case APPROACH -> {
                if(client.currentScreen!=null){
                    screenAtInterruption=client.currentScreen.getClass().getSimpleName();
                    finish(c,TestBatch.Outcome.ERROR,"LIVE_DODGE_INTERRUPTED");
                    return;
                }
                if(!arm.isDone())return;
                if(!armLogged){
                    long tick=arm.join();
                    armLogged=true;
                    c.event("live_dodge_shooter_armed",Map.of("serverTick",tick,"uuid",shooter.toString()));
                    c.phase("实机躲箭：侧移前进，等待出箭");
                }
                requestPauseForMatchingSighting();
                if(phase==Phase.APPROACH){
                    SkeletonEntity target=target();
                    if(target==null){
                        finish(c,TestBatch.Outcome.SKIP,"LIVE_DODGE_SHOOTER_LOST_BEFORE_ARROW");
                        return;
                    }
                    face(client.player,target);
                    var choice=LiveCombatFusion.orbit(client,target,orbitSide,
                            approachAppliedAge<0 || client.player.age-approachAppliedAge<OPENING_TICKS);
                    fusionRejected+=choice.rejected();
                    orbitInput=toLocal(client.player,choice.worldInput());
                    if(choice.side()!=0)orbitSide=choice.side();
                    orbitBrakedTicks=choice.worldInput().lengthSquared()>1e-8?0:orbitBrakedTicks+1;
                    if(orbitBrakedTicks>=8)finish(c,TestBatch.Outcome.SKIP,"LIVE_DODGE_ORBIT_NO_SAFE_PATH");
                }
            }
            case WAIT_PAUSE -> {
                if(client.currentScreen!=menu){
                    finish(c,TestBatch.Outcome.ERROR,"LIVE_DODGE_PAUSE_INTERRUPTED");
                    return;
                }
                if(!client.isPaused())return;
                if(clientPausedAt==0){
                    clientPausedAt=System.nanoTime();
                    c.phase("实机躲箭：已请求暂停，等待服务端确认并计算");
                }
                Frozen state=frozen;
                if(state==null)return;
                if(state.shot()==null){
                    finish(c,TestBatch.Outcome.SKIP,"LIVE_DODGE_ARROW_GONE_BEFORE_PAUSE");
                    return;
                }
                healthAtPause=state.health();
                absorptionAtPause=state.absorption();
                setScriptedSprint(client.player,true);
                planned=CombatReactiveDodge.liveCorrection(client.player,state.playerBox(),state.shot(),inputAtPauseRequest);
                if(planned.clearance()>1e-8)coverDecision="MOVEMENT_CLEAR";
                else if(LiveArrowCover.material(client)<0)coverDecision="NO_MATERIAL";
                else{
                    coverPlan=LiveArrowCover.plan(client,state.shot(),state.playerBox(),planned.input());
                    coverDecision=coverPlan==null?"NO_PLACEABLE_INTERCEPT":"INTERCEPT_PLANNED";
                }
                plannedAt=System.nanoTime();
                phase=Phase.RESUMING;
                wantsPause=false;
                resumeAt=System.nanoTime();
                deadline=resumeAt+8_000_000_000L;
                client.openScreen(null);
                if(coverPlan!=null){
                    coverSentAt=System.nanoTime();
                    coverPlacement=LiveArrowCover.place(client,coverPlan);
                }
                c.phase(coverPlan==null?"实机躲箭：恢复并执行修正":"实机躲箭：尝试放方块挡箭并继续躲避");
            }
            case RESUMING -> {
                if(client.currentScreen!=null || !client.player.isAlive()){
                    finish(c,TestBatch.Outcome.ERROR,"LIVE_DODGE_RESUME_INTERRUPTED");
                    return;
                }
                if(firstAppliedAge<0)return;
                pollPostShot();
                if(post!=null && post.cleared()){
                    setScriptedSprint(client.player,false);
                    counterAge=client.player.age;
                    phase=Phase.COUNTER;
                    c.phase("实机躲箭：首箭已离开，计算反击窗口");
                    tickCounter(c);
                }else if(client.player.age-firstAppliedAge>=OBSERVE_TICKS){
                    counterEnd="FIRST_ARROW_NOT_CLEARED";
                    finish(c,TestBatch.Outcome.PASS,"LIVE_DODGE_COUNTER_NOT_STARTED");
                }
            }
            case COUNTER -> tickCounter(c);
            default -> {}
        }
    }

    private SkeletonEntity target(){
        if(fixture==null || !fixture.isDone())return null;
        Entity entity=client.world.getEntityById(fixture.join());
        return entity instanceof SkeletonEntity skeleton && shooter.equals(skeleton.getUuid()) && skeleton.isAlive()
                ?skeleton:null;
    }

    private static void face(PlayerEntity player,Entity target){
        Vec3d delta=target.getPos().subtract(player.getPos());
        player.yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
    }

    private static Vec3d toLocal(PlayerEntity player,Vec3d input){
        double yaw=Math.toRadians(player.yaw),sin=Math.sin(yaw),cos=Math.cos(yaw);
        return new Vec3d(input.x*cos+input.z*sin,0,-input.x*sin+input.z*cos);
    }

    private static int joinProtection(PlayerEntity player){
        return Math.max(0,((LiveDodgePlayerReadAccess)player).fredobot$getJoinInvulnerabilityTicks());
    }

    private void pollPostShot(){
        if(postQuery!=null){
            if(!postQuery.isDone())return;
            post=postQuery.join();
            postSampleAge=postRequestedAge;
        }
        postRequestedAge=client.player.age;
        postQuery=server.submit(()->{
            ServerWorld world=server.getWorld(World.OVERWORLD);
            var player=server.getPlayerManager().getPlayer(playerId);
            if(world==null || player==null || player.world!=world)
                throw new IllegalStateException("LIVE_DODGE_POST_SHOT_PLAYER_MISSING");
            Entity entity=world.getEntity(launch.arrow());
            boolean cleared=!(entity instanceof ArrowEntity arrow) || arrow.removed
                    || CombatReactiveDodge.pastPlayer(player,arrow);
            Entity shooterEntity=world.getEntity(shooter);
            var cover=coverPlan;
            int coverBlocks=cover==null?0:(int)cover.blocks().stream()
                    .filter(pos->world.getBlockState(pos).isOf(Blocks.COBBLESTONE)).count();
            return new PostShot(world.getTime(),cleared,player.getHealth(),player.getAbsorptionAmount(),
                    shooterEntity instanceof SkeletonEntity skeleton?skeleton.getHealth():0f,joinProtection(player),
                    shooterEntity==null?Vec3d.ZERO:shooterEntity.getVelocity(),coverBlocks,player.getPos(),
                    shooterEntity==null?null:shooterEntity.getPos(),
                    shooterEntity instanceof SkeletonEntity skeleton
                            ?skeleton.getAttributeValue(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE):0d);
        });
    }

    private void tickCounter(CreativeTestContext c){
        if(client.currentScreen!=null || !client.player.isAlive()){
            finish(c,TestBatch.Outcome.ERROR,"LIVE_DODGE_COUNTER_INTERRUPTED");
            return;
        }
        pollPostShot();
        int age=client.player.age;
        if(attackAge>=0){
            if(post!=null && post.shooterHealth()<targetHealthAtAttack){
                counterEnd="HIT_CONFIRMED";
                finish(c,TestBatch.Outcome.PASS,"LIVE_DODGE_COUNTER_HIT_CONFIRMED");
            }else if(age-attackAge>=8){
                counterEnd="HIT_NOT_CONFIRMED";
                finish(c,TestBatch.Outcome.PASS,"LIVE_DODGE_COUNTER_HIT_NOT_CONFIRMED");
            }
            return;
        }
        SkeletonEntity target=target();
        if(nextArrowTick>=0 || contactTick>=0 || target==null || post.playerHealth()<healthAtPause
                || post.absorption()<absorptionAtPause || age-counterAge>=COUNTER_TICKS){
            counterEnd=nextArrowTick>=0?"NEXT_ARROW":contactTick>=0?"FIRST_ARROW_CONTACT":
                    target==null?"SHOOTER_LOST":post.playerHealth()<healthAtPause || post.absorption()<absorptionAtPause
                    ?"PLAYER_DAMAGED":"NO_SAFE_ATTACK_WINDOW";
            finish(c,TestBatch.Outcome.PASS,"LIVE_DODGE_COUNTER_NOT_SENT");
            return;
        }
        var player=client.player;
        face(player,target);
        double range=Math.hypot(player.getX()-target.getX(),player.getZ()-target.getZ());
        boolean reach=range<=2.75+target.getWidth()*.5 && Math.abs(player.getY()-target.getY())<=.45
                && player.canSee(target);
        double cooldown=player.getAttackCooldownProgress(.5f);
        boolean canStrike=reach && cooldown>=.99;
        var choice=LiveCombatFusion.counter(client,target,!reach,canStrike);
        fusionRejected+=choice.rejected();
        counterInput=toLocal(player,choice.worldInput());
        counterSprint=counterInput.lengthSquared()>1e-8;
        if(choice.mode().startsWith("DASH"))counterDashes++;
        if(counterSamples.size()<COUNTER_TICKS)
            counterSamples.add(Map.of("age",age,"range",range,"cooldown",cooldown,"mode",choice.mode(),
                    "speed",Math.hypot(player.getVelocity().x,player.getVelocity().z)));
        if(!canStrike || !choice.mode().equals("BRAKE") || client.interactionManager==null
                || client.getNetworkHandler()==null || player.getMainHandStack().getItem()!=Items.STONE_AXE
                || nextArrowTick>=0 || contactTick>=0)return;
        attackAge=age;
        attackCooldown=cooldown;
        targetHealthAtAttack=post.shooterHealth();
        counterInput=Vec3d.ZERO;
        counterSprint=false;
        reverseKnockback=range>.8;
        float normalYaw=player.yaw;
        if(reverseKnockback){
            pullSampleAge=age-postSampleAge;
            boolean fresh=post.shooterPosition()!=null && postSampleAge>=0 && pullSampleAge<=2;
            pullUsedServerSample=fresh;
            pullAim=LiveReverseKnockbackAim.choose(fresh?post.playerPosition():player.getPos(),
                    fresh?post.shooterPosition():target.getPos(),
                    fresh?post.shooterVelocity():target.getVelocity(),
                    fresh?post.knockbackResistance():target.getAttributeValue(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE),
                    normalYaw+180);
        }
        try{
            if(reverseKnockback){
                player.yaw=pullAim.yaw();
                client.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(player.yaw,player.pitch,player.isOnGround()));
                setScriptedSprint(player,true);
                client.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(player,ClientCommandC2SPacket.Mode.START_SPRINTING));
            }
            client.interactionManager.attackEntity(player,target);
            player.swingHand(Hand.MAIN_HAND);
        }finally{
            player.yaw=normalYaw;
            setScriptedSprint(player,false);
            if(reverseKnockback){
                client.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(player,ClientCommandC2SPacket.Mode.STOP_SPRINTING));
                client.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(normalYaw,player.pitch,player.isOnGround()));
            }
        }
    }

    private CompletableFuture<Integer> spawnShooter(){
        return server.submit(()->{
            if(closed)throw new IllegalStateException("Live dodge test already closed");
            ServerWorld world=server.getWorld(World.OVERWORLD);
            var player=server.getPlayerManager().getPlayer(playerId);
            if(world==null || player==null || player.world!=world || player.isCreative() || player.isSpectator())
                throw new IllegalStateException("LIVE_DODGE_SERVER_PLAYER_NOT_READY");
            if(joinProtection(player)>0)return -1;
            SkeletonEntity skeleton=EntityType.SKELETON.create(world);
            if(skeleton==null)throw new IllegalStateException("LIVE_DODGE_CANNOT_CREATE_SHOOTER");
            skeleton.setUuid(shooter);
            skeleton.refreshPositionAndAngles(SHOOTER_START.x,SHOOTER_START.y,SHOOTER_START.z,180,0);
            skeleton.equipStack(EquipmentSlot.MAINHAND,new ItemStack(Items.BOW));
            skeleton.setPersistent();
            skeleton.setAiDisabled(true);
            if(!world.spawnEntity(skeleton))throw new IllegalStateException("LIVE_DODGE_SHOOTER_SPAWN_REJECTED");
            return skeleton.getEntityId();
        });
    }

    private CompletableFuture<Long> armShooter(){
        return server.submit(()->{
            if(closed)throw new IllegalStateException("Live dodge test already closed");
            ServerWorld world=server.getWorld(World.OVERWORLD);
            var player=server.getPlayerManager().getPlayer(playerId);
            if(world==null || player==null || player.world!=world || player.isCreative() || player.isSpectator()
                    || !(world.getEntity(shooter) instanceof SkeletonEntity skeleton) || !skeleton.isAlive()
                    || skeleton.getMainHandStack().getItem()!=Items.BOW)
                throw new IllegalStateException("LIVE_DODGE_SHOOTER_CANNOT_ARM");
            skeleton.setTarget(player);
            skeleton.setAiDisabled(false);
            return world.getTime();
        });
    }

    public static void acceptedSpawn(ServerWorld world,Entity entity){
        var test=active;
        if(test==null || test.server!=world.getServer() || !(entity instanceof ArrowEntity arrow))return;
        Entity owner=arrow.getOwner();
        if(owner==null || !test.shooter.equals(owner.getUuid()))return;
        if(test.launch==null){
            var player=world.getServer().getPlayerManager().getPlayer(test.playerId);
            if(player==null || player.world!=world)return;
            test.launch=new Launch(arrow.getUuid(),world.getTime(),System.nanoTime(),
                    Math.hypot(owner.getX()-player.getX(),owner.getZ()-player.getZ()),
                    arrow.getVelocity().length());
        }
        else if(!test.launch.arrow().equals(arrow.getUuid()) && test.nextArrowTick<0)test.nextArrowTick=world.getTime();
    }

    public static void observedContact(PersistentProjectileEntity projectile,Entity hit){
        var test=active;
        if(test==null || !(projectile.world instanceof ServerWorld world) || world.getServer()!=test.server
                || !test.playerId.equals(hit.getUuid()))return;
        var first=test.launch;
        if(first!=null && first.arrow().equals(projectile.getUuid()) && test.contactTick<0)
            test.contactTick=world.getTime();
    }

    public static void observeCounter(PlayerEntity attacker,Entity target,boolean after){
        var test=active;
        if(test==null || test.pullAim==null || !(attacker.world instanceof ServerWorld world)
                || world.getServer()!=test.server || !test.playerId.equals(attacker.getUuid())
                || !(target instanceof SkeletonEntity skeleton) || !test.shooter.equals(skeleton.getUuid()))return;
        var observation=new CounterObservation(world.getTime(),LiveReverseKnockbackAim.axis(attacker.getPos(),target.getPos()),
                target.getVelocity(),skeleton.getHealth(),attacker.yaw,attacker.isSprinting());
        if(!after && test.beforeCounter==null)test.beforeCounter=observation;
        if(after && test.beforeCounter!=null && test.afterCounter==null)test.afterCounter=observation;
    }

    public static void observedBlockContact(PersistentProjectileEntity projectile,BlockPos block){
        var test=active;
        if(test==null || !(projectile.world instanceof ServerWorld world) || world.getServer()!=test.server)return;
        var plan=test.coverPlan;
        var first=test.launch;
        if(plan!=null && first!=null && first.arrow().equals(projectile.getUuid())
                && plan.blocks().contains(block) && world.getBlockState(block).isOf(Blocks.COBBLESTONE)
                && test.coverImpact==null)
            test.coverImpact=new CoverImpact(block.toImmutable(),world.getTime());
    }

    public static void clientSpawn(MinecraftClient client,UUID arrowId){
        var test=active;
        if(test==null || test.client!=client || !client.isOnThread() || test.phase!=Phase.APPROACH
                || client.world==null || client.currentScreen!=null)return;
        if(test.sightings.size()<16)test.sightings.putIfAbsent(arrowId,
                new Sighting(System.nanoTime(),client.player.age,client.world.getTime()));
        test.requestPauseForMatchingSighting();
    }

    private void requestPauseForMatchingSighting(){
        Launch shot=launch;
        if(shot==null)return;
        Sighting seen=sightings.get(shot.arrow());
        if(seen==null)return;
        seenAt=seen.nanos();
        seenAge=seen.age();
        seenWorldTick=seen.tick();
        inputAtPauseRequest=lastApproachInput;
        if(approachOrigin!=null)movementAtPauseRequest=approachSample(client.player);
        menu=new GameMenuScreen(true);
        phase=Phase.WAIT_PAUSE;
        pauseRequestedAt=System.nanoTime();
        deadline=pauseRequestedAt+5_000_000_000L;
        wantsPause=true;
        client.openScreen(menu);
    }

    /** Called at the integrated-server branch that commits to skipping world ticks. */
    public static void serverPaused(IntegratedServer server){
        var test=active;
        if(test==null || server!=test.server || !test.wantsPause || test.frozen!=null)return;
        Launch launch=test.launch;
        ServerWorld world=server.getWorld(World.OVERWORLD);
        var player=server.getPlayerManager().getPlayer(test.playerId);
        if(launch==null || world==null || player==null)return;
        long now=System.nanoTime();
        Entity entity=world.getEntity(launch.arrow());
        CombatReactiveDodge.Shot shot=entity instanceof ArrowEntity arrow && !arrow.removed?
                new CombatReactiveDodge.Shot(arrow.getPos(),arrow.getVelocity(),!arrow.hasNoGravity()):null;
        test.frozen=new Frozen(world.getTime(),now,shot,player.getBoundingBox(),player.getHealth(),player.getAbsorptionAmount(),joinProtection(player));
    }

    /** Called from the real local travel call; the first corrected input is measured here. */
    public static Vec3d scriptedTravel(PlayerEntity player,Vec3d vanilla){
        var test=active;
        if(test==null || test.client.player!=player)return vanilla;
        if(test.phase==Phase.APPROACH){
            if(!test.armLogged)return vanilla;
            test.setScriptedSprint(player,test.orbitInput.lengthSquared()>1e-8);
            var target=test.target();
            if(target!=null)test.sampleOrbitAngle(player,target);
            if(test.approachAppliedAt==0){
                test.approachAppliedAt=System.nanoTime();
                test.approachAppliedAge=player.age;
                test.approachOrigin=player.getPos();
                double yaw=Math.toRadians(player.yaw);
                test.sideX=Math.cos(yaw);
                test.sideZ=Math.sin(yaw);
            }
            int ticks=player.age-test.approachAppliedAge;
            // At the head of travel, the displacement represents the preceding inputs.
            if(ticks==1 || ticks==3 || ticks==OPENING_TICKS || ticks==10){
                if(test.openingSamples.isEmpty()
                        || !test.openingSamples.get(test.openingSamples.size()-1).get("ticks").equals(ticks))
                    test.openingSamples.add(test.approachSample(player));
            }
            test.lastApproachInput=test.orbitInput;
            return test.lastApproachInput;
        }
        if(test.phase==Phase.WAIT_PAUSE){
            test.setScriptedSprint(player,true);
            return test.lastApproachInput;
        }
        if(test.client.isPaused())return vanilla;
        if(test.phase==Phase.COUNTER){
            boolean allowed=test.nextArrowTick<0 && test.contactTick<0;
            test.setScriptedSprint(player,allowed && test.counterSprint);
            return allowed?test.counterInput:Vec3d.ZERO;
        }
        if(test.phase!=Phase.RESUMING)return vanilla;
        test.setScriptedSprint(player,true);
        if(test.firstAppliedAge<0){
            test.firstAppliedAge=player.age;
            test.appliedAt=System.nanoTime();
            test.appliedClientWorldTick=player.world.getTime();
        }
        return test.planned.input();
    }

    private void setScriptedSprint(PlayerEntity player,boolean enabled){
        if(enabled || scriptedSprint)player.setSprinting(enabled);
        scriptedSprint=enabled;
    }

    private void sampleOrbitAngle(PlayerEntity player,Entity target){
        if(player.age==orbitSampleAge)return;
        double angle=Math.atan2(player.getZ()-target.getZ(),player.getX()-target.getX());
        if(orbitSampleAge>=0){
            double change=angle-orbitAngle;
            orbitDegreesPerTick=Math.toDegrees(Math.atan2(Math.sin(change),Math.cos(change)))/(player.age-orbitSampleAge);
        }
        orbitAngle=angle;
        orbitSampleAge=player.age;
    }

    private Map<String,Object> approachSample(PlayerEntity player){
        Vec3d delta=player.getPos().subtract(approachOrigin);
        Vec3d velocity=player.getVelocity();
        Entity target=target();
        return Map.of("ticks",player.age-approachAppliedAge,
                "shooterRange",target==null?-1:Math.hypot(player.getX()-target.getX(),player.getZ()-target.getZ()),
                "orbitDegreesPerTick",orbitDegreesPerTick,
                "movementSpeed",player.getMovementSpeed(),
                "sideBlocks",delta.x*sideX+delta.z*sideZ,
                "forwardBlocks",delta.z*sideX-delta.x*sideZ,
                "sideVelocity",velocity.x*sideX+velocity.z*sideZ,
                "input",vec(lastApproachInput));
    }

    private void finish(CreativeTestContext c,TestBatch.Outcome outcome,String reason){
        Map<String,Object> report=new LinkedHashMap<>();
        report.put("shooterSeen",shooterSeen);
        report.put("shooterArmed",armLogged);
        if(screenAtInterruption!=null)report.put("screenAtInterruption",screenAtInterruption);
        report.put("openingInput",vec(OPENING));
        report.put("openingTicks",OPENING_TICKS);
        report.put("orbitRadius",ORBIT_RADIUS);
        report.put("counterEnd",counterEnd);
        report.put("fusionRejectedCandidates",fusionRejected);
        report.put("counterDashTicks",counterDashes);
        report.put("counterSamples",counterSamples);
        report.put("coverDecision",coverDecision);
        if(coverPlan!=null){
            report.put("coverPlannedBlocks",coverPlan.blocks().stream().map(LiveDodgeScenario::block).toList());
            report.put("coverForecastBlockTick",coverPlan.blockTick());
            report.put("coverForecastBodyTick",coverPlan.bodyTick());
        }
        if(coverPlacement!=null){
            report.put("coverSentBlocks",coverPlacement.sent().stream().map(LiveDodgeScenario::block).toList());
            report.put("coverLocalResult",coverPlacement.result());
            stamp(report,"coverSentMs",coverSentAt);
        }
        var impact=coverImpact;
        if(impact!=null){
            report.put("coverHitBlock",block(impact.block()));
            report.put("coverHitServerTick",impact.tick());
        }
        report.put("firstArrowOutcome",contactTick>=0?"CONTACT":impact!=null?"BLOCKED_BY_COVER":
                post!=null && post.cleared()?"CLEARED_WITHOUT_OBSERVED_CONTACT":"UNRESOLVED");
        if(contactTick>=0)report.put("firstArrowContactServerTick",contactTick);
        if(nextArrowTick>=0)report.put("nextArrowServerTick",nextArrowTick);
        if(counterAge>=0)report.put("counterStartClientAge",counterAge);
        if(attackAge>=0){
            report.put("attackClientAge",attackAge);
            report.put("attackCooldown",attackCooldown);
            report.put("reverseKnockbackRequested",reverseKnockback);
            report.put("targetHealthAtAttack",targetHealthAtAttack);
        }
        if(post!=null){
            report.put("firstArrowCleared",post.cleared());
            report.put("coverBlocksConfirmed",post.coverBlocksConfirmed());
            report.put("postShotServerTick",post.tick());
            report.put("postShotServerHealth",post.playerHealth());
            report.put("postShotJoinProtectionTicks",post.joinProtection());
            report.put("postShotShooterHealth",post.shooterHealth());
            report.put("postShotShooterVelocity",vec(post.shooterVelocity()));
            if(pullAim!=null && "HIT_CONFIRMED".equals(counterEnd))
                report.put("shooterSpeedTowardPlayerAfterHit",post.shooterVelocity().dotProduct(pullAim.axis()));
        }
        var aim=pullAim;
        if(aim!=null){
            report.put("reverseAimYaw",aim.yaw());
            report.put("reverseAimLimited",aim.limited());
            report.put("reverseAimSampleAge",pullSampleAge);
            report.put("reverseAimSource",pullUsedServerSample?"SERVER":"CLIENT");
            report.put("reversePredictedVelocity",vec(aim.predictedVelocity()));
        }
        var before=beforeCounter;
        var after=afterCounter;
        if(before!=null && after!=null){
            var direction=LiveReverseKnockbackAim.measure(before.towardPlayer(),after.velocity());
            report.put("reverseServerAttackTick",before.tick());
            report.put("reverseServerAttackYaw",before.yaw());
            report.put("reverseServerWasSprinting",before.sprinting());
            report.put("reverseServerAppliedDamage",before.health()-after.health());
            report.put("reverseServerTowardAxis",vec(before.towardPlayer()));
            report.put("reverseServerVelocityBefore",vec(before.velocity()));
            report.put("reverseServerVelocityAfter",vec(after.velocity()));
            report.put("reverseServerSpeedTowardPlayer",direction.toward());
            report.put("reverseServerSidewaysSpeed",direction.sideways());
            if(Math.hypot(after.velocity().x,after.velocity().z)>1e-8)
                report.put("reverseServerAngleDegrees",direction.angleDegrees());
        }
        report.put("openingSamples",openingSamples);
        if(inputAtPauseRequest!=null)report.put("inputAtPauseRequest",vec(inputAtPauseRequest));
        if(movementAtPauseRequest!=null)report.put("movementAtPauseRequest",movementAtPauseRequest);
        stamp(report,"armedMs",armedAt);
        stamp(report,"firstApproachAppliedMs",approachAppliedAt);
        if(approachAppliedAge>=0)report.put("firstApproachClientAge",approachAppliedAge);
        Launch shot=launch;
        if(shot!=null){
            report.put("arrowId",shot.arrow().toString());
            report.put("launchServerTick",shot.tick());
            report.put("shooterRangeAtLaunch",shot.shooterRange());
            report.put("arrowSpeedAtLaunch",shot.travelSpeed());
            stamp(report,"serverLaunchMs",shot.nanos());
        }
        Frozen state=frozen;
        if(state!=null){
            report.put("pausedServerTick",state.tick());
            report.put("serverTicksFromLaunchToPause",state.tick()-shot.tick());
            stamp(report,"serverPauseMs",state.nanos());
            report.put("joinProtectionTicksAtPause",state.joinProtection());
            report.put("healthAtPause",state.health());
            report.put("absorptionAtPause",state.absorption());
        }
        if(seenAge>=0){report.put("seenClientAge",seenAge);report.put("seenClientWorldTick",seenWorldTick);}
        stamp(report,"clientSawArrowMs",seenAt);
        stamp(report,"pauseRequestedMs",pauseRequestedAt);
        stamp(report,"clientPauseObservedMs",clientPausedAt);
        stamp(report,"planReadyMs",plannedAt);
        stamp(report,"resumeRequestedMs",resumeAt);
        if(planned!=null){
            report.put("plannedInput",vec(planned.input()));
            report.put("forecastMinClearance",planned.clearance());
            report.put("correctionChangedInput",!inputAtPauseRequest.equals(planned.input()));
        }
        if(firstAppliedAge>=0){
            report.put("firstCorrectionClientAge",firstAppliedAge);
            report.put("firstCorrectionClientWorldTick",appliedClientWorldTick);
            report.put("clientHealthLossSincePause",healthAtPause-client.player.getHealth());
            report.put("clientAbsorptionLossSincePause",absorptionAtPause-client.player.getAbsorptionAmount());
        }
        stamp(report,"firstCorrectionAppliedMs",appliedAt);
        close(c);
        c.complete(outcome,reason,report);
    }

    private void stamp(Map<String,Object> report,String key,long nanos){
        if(armedAt!=0 && nanos!=0)report.put(key,(nanos-armedAt)/1_000_000.0);
    }
    private static List<Double> vec(Vec3d value){return List.of(value.x,value.y,value.z);}

    private static List<Integer> block(BlockPos pos){return List.of(pos.getX(),pos.getY(),pos.getZ());}

    @Override public void close(CreativeTestContext c){
        closed=true;
        if(c.client.player!=null)setScriptedSprint(c.client.player,false);
        phase=Phase.FINISHED;
        wantsPause=false;
        if(active==this)active=null;
        if(menu!=null && c.client.currentScreen==menu)c.client.openScreen(null);
    }
}
