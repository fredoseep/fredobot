package com.fredoseep.combat;

import com.fredoseep.mixin.CombatMobReadAccess;
import com.fredoseep.mixin.RouteMeleeGoalReadAccess;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.entity.ai.goal.PrioritizedGoal;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.ZombieEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** One read-only server-thread sample in flight per route; consumes no game ticks. */
public final class RouteMeleeObservation {
    private record Sample(ClientWorld world,int age,List<MobPrediction.Enemy> enemies) {}
    private CompletableFuture<Sample> pending;
    private Sample latest;
    private int requestedAge=Integer.MIN_VALUE;

    public boolean waitingForFirstSample(MinecraftClient client) {
        return pending!=null && !hasFreshSample(client);
    }

    public boolean hasFreshSample(MinecraftClient client) {
        return latest!=null && latest.world()==client.world && client.player.age-latest.age()<=4;
    }

    public List<MobPrediction.Enemy> sample(MinecraftClient client) {
        if(client.player==null || client.world==null || client.getServer()==null || client.getServer().isRemote())return List.of();
        var player=client.player;
        var world=client.world;
        if(pending!=null && pending.isDone()){
            latest=pending.getNow(null);
            pending=null;
        }
        if(pending==null && requestedAge!=player.age && !client.isPaused()){
            requestedAge=player.age;
            int age=player.age;
            var ids=world.getEntities(ZombieEntity.class,player.getBoundingBox().expand(12,4,12),
                    mob->mob.isAlive() && RouteBodyPolicy.measuredMelee(mob)).stream().map(ZombieEntity::getUuid).toList();
            if(ids.isEmpty()){
                latest=new Sample(world,age,List.of());
            }else{
                var id=player.getUuid();var dimension=world.getRegistryKey();var server=client.getServer();
                var reply=new CompletableFuture<Sample>();
                pending=reply;
                server.execute(()->{
                    var enemies=new ArrayList<MobPrediction.Enemy>();
                    try{
                        var target=server.getPlayerManager().getPlayer(id);
                        if(target!=null && target.world.getRegistryKey().equals(dimension)){
                            var level=target.getServerWorld();
                            for(var mobId:ids){
                                if(!(level.getEntity(mobId) instanceof ZombieEntity mob)
                                        || !mob.isAlive() || !RouteBodyPolicy.measuredMelee(mob) || mob.getTarget()!=target)continue;
                                var goal=((CombatMobReadAccess)mob).fredobot$readGoals().getRunningGoals()
                                        .map(PrioritizedGoal::getGoal).filter(MeleeAttackGoal.class::isInstance)
                                        .map(MeleeAttackGoal.class::cast).findFirst().orElse(null);
                                if(goal==null)continue;
                                var timing=(RouteMeleeGoalReadAccess)goal;
                                var velocity=mob.getVelocity();
                                double speed=Math.min(.35,Math.max(0,mob.getAttributeValue(EntityAttributes.GENERIC_MOVEMENT_SPEED)*.55));
                                enemies.add(new MobPrediction.Enemy(mobId,MobPrediction.Kind.MELEE,
                                        mob.getX(),mob.getY(),mob.getZ(),velocity.x,velocity.z,mob.getWidth(),mob.getHeight(),speed,0,true,
                                        timing.fredobot$attackReachSquared(target),timing.fredobot$attackCooldown()));
                            }
                        }
                        reply.complete(new Sample(world,age,List.copyOf(enemies)));
                    }catch(RuntimeException failure){
                        reply.complete(null);
                    }
                });
            }
        }
        if(latest==null || latest.world()!=world || player.age-latest.age()>4)return List.of();
        int elapsed=Math.max(1,player.age-latest.age());
        return latest.enemies().stream().map(e->e.withElapsedCooldown(elapsed)).toList();
    }
}
