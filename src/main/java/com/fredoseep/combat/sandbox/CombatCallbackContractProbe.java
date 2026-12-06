package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import com.mojang.authlib.GameProfile;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.TargetPredicate;
import net.minecraft.entity.ai.goal.FleeEntityGoal;
import net.minecraft.entity.ai.goal.GoalSelector;
import net.minecraft.entity.ai.goal.LookAtEntityGoal;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

/** Finite vanilla-constructor callback contracts on disposable, unregistered child fixtures.
 * Neither snapshot callbacks nor Goal lifecycle methods are called. No AI/entity ticks. */
final class CombatCallbackContractProbe {
    private CombatCallbackContractProbe(){}
    static Map<String,Object> validate(ServerWorld world){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("CALLBACK_PROBE_WORKER_REQUIRED");
        SkeletonEntity mob=new SkeletonEntity(EntityType.SKELETON,world);mob.setAiDisabled(true);
        FleeEntityGoal<PlayerEntity> flee=new FleeEntityGoal<>(mob,PlayerEntity.class,6,1,1.2);
        Predicate<LivingEntity> extra=predicateField(flee,"extraInclusionSelector"),inclusion=predicateField(flee,"inclusionSelector");
        TargetPredicate target=(TargetPredicate)read(unique(FleeEntityGoal.class,TargetPredicate.class),flee);
        Predicate<LivingEntity> combined=rawPredicate(target);
        int calls=0;
        for(int mode=0;mode<3;mode++){
            ProbePlayer player=new ProbePlayer(world,mode);
            if(!extra.test(player) || inclusion.test(player)!=(mode==0) || combined.test(player)!=(mode==0))throw new IllegalStateException("CALLBACK_PROBE_FLEE_CONTRACT");calls+=3;
        }
        // Test the raw LookAt filter, not TargetPredicate.test (which consults visibility caches).
        LookAtEntityGoal look=new LookAtEntityGoal(mob,PlayerEntity.class,8);
        Predicate<LivingEntity> riding=rawPredicate((TargetPredicate)read(unique(LookAtEntityGoal.class,TargetPredicate.class),look));
        ProbePlayer passenger=new ProbePlayer(world,0);
        if(!riding.test(passenger))throw new IllegalStateException("CALLBACK_PROBE_LOOK_FREE");calls++;
        if(!passenger.startRiding(mob,true))throw new IllegalStateException("CALLBACK_PROBE_RIDING_SETUP");
        try{if(riding.test(passenger))throw new IllegalStateException("CALLBACK_PROBE_LOOK_PASSENGER");calls++;}finally{passenger.stopRiding();}
        if(!riding.test(passenger))throw new IllegalStateException("CALLBACK_PROBE_LOOK_RELEASE");calls++;
        int suppliers=0;
        for(Field field:fieldMap(mob).values())if(field.getType()==GoalSelector.class){
            GoalSelector selector=(GoalSelector)read(field,mob);Supplier<?> profiler=(Supplier<?>)read(unique(GoalSelector.class,Supplier.class),selector);
            if(profiler.get()!=world.getProfiler())throw new IllegalStateException("CALLBACK_PROBE_PROFILER");suppliers++;calls++;
        }
        if(suppliers!=2)throw new IllegalStateException("CALLBACK_PROBE_SELECTOR_LAYOUT");
        return Map.of("schema","fredobot-callback-contract/1","fixtureOnly",true,"vanillaContractsVerified",true,"fixtureCallbackCalls",calls,"profilerSuppliersChecked",suppliers,"sourceCallbacksExecuted",0,"sourceCallbackSemanticsVerified",false,"restoredActorTicks",0);
    }
    @SuppressWarnings("unchecked")private static Predicate<LivingEntity> rawPredicate(TargetPredicate target){return (Predicate<LivingEntity>)read(unique(TargetPredicate.class,Predicate.class),target);}
    @SuppressWarnings("unchecked")private static Predicate<LivingEntity> predicateField(Object object,String name){for(Field field:fieldMap(object).values())if(field.getName().equals(name))return (Predicate<LivingEntity>)read(field,object);throw new IllegalStateException("CALLBACK_PROBE_FIELD");}
    private static final class ProbePlayer extends PlayerEntity {
        private final int mode;
        ProbePlayer(ServerWorld world,int mode){super(world,new BlockPos(0,4,0),new GameProfile(new UUID(175,mode),"callback_probe"));this.mode=mode;}
        @Override public boolean isCreative(){return mode==1;}
        @Override public boolean isSpectator(){return mode==2;}
    }
}
