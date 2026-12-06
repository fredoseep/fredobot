package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.world.ServerWorld;

/** Observed-input velocity contract, not prediction of future constructor RNG. Disposable,
 * unregistered arrows call the original method; snapshot/source actors never call it here. */
public final class CombatArrowLaunchReplay {
    private CombatArrowLaunchReplay(){}
    public static Map<String,Object> verify(ServerWorld world,Map<String,Object> snapshot){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        Map<String,Object> journal=map(snapshot.getOrDefault("arrowLaunches",Map.of("schema","fredobot-arrow-launch-capture/1","status","INACTIVE","samples",List.of(),"issues",List.of(),"sourceRngDrawsByObserver",0,"sourceEntityWritesByObserver",0)));
        if(!"fredobot-arrow-launch-capture/1".equals(journal.get("schema")) || !(journal.get("samples") instanceof List<?> samples) || samples.size()>8 || !(journal.get("issues") instanceof List<?> issues) || !issues.isEmpty() || ((Number)journal.get("sourceRngDrawsByObserver")).intValue()!=0 || ((Number)journal.get("sourceEntityWritesByObserver")).intValue()!=0 || !samples.isEmpty() && !"ARMED".equals(journal.get("status")))throw fail("CAPTURE_INVALID");
        var worldRandom=CombatRandomState.capture(world.random);List<Object> verified=new ArrayList<>();
        for(Object raw:samples){Map<String,Object> sample=map(raw);if(!"fredobot-arrow-launch-sample/1".equals(sample.get("schema")))throw fail("SAMPLE_SCHEMA");UUID owner=UUID.fromString((String)sample.get("owner"));if(!(world.getEntity(owner) instanceof SkeletonEntity shooter))throw fail("OWNER_NOT_RESTORED_SKELETON");
            Map<String,Object> input=map(sample.get("input"));List<?> direction=vector(input.get("direction")),position=vector(sample.get("position"));float speed=f32(input.get("speed")),divergence=f32(input.get("divergence"));double x=f64(direction.get(0)),y=f64(direction.get(1)),z=f64(direction.get(2));if(speed<=0 || divergence<0 || x*x+y*y+z*z<1e-20)throw fail("INPUT_RANGE");
            ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);arrow.setOwner(shooter);arrow.refreshPositionAndAngles(f64(position.get(0)),f64(position.get(1)),f64(position.get(2)),0,0);CombatRandomState.restore(CombatArrowLaunchCapture.generator(arrow),state(sample.get("beforeRng")));
            arrow.setVelocity(x,y,z,speed,divergence);Map<String,Object> observed=CombatArrowLaunchCapture.kinematics(arrow);String expected=CombatSnapshotIO.hash(map(sample.get("observed"))),actual=CombatSnapshotIO.hash(observed);if(!expected.equals(actual))throw fail("VELOCITY_OR_ROTATION_MISMATCH owner="+owner);if(!state(sample.get("afterRng")).equals(CombatArrowLaunchCapture.random(arrow)))throw fail("POST_RNG_MISMATCH owner="+owner);
            if(world.getEntity(arrow.getUuid())==arrow || world.getEntityById(arrow.getEntityId())==arrow || world.getEntities(ArrowEntity.class,arrow.getBoundingBox(),entity->entity==arrow).contains(arrow))throw fail("ARROW_REGISTERED");
            verified.add(Map.of("owner",owner.toString(),"sourceTick",sample.get("sourceTick"),"input",input,"observedHash",actual,"beforeRng",sample.get("beforeRng"),"afterRng",sample.get("afterRng")));
        }
        if(!worldRandom.equals(CombatRandomState.capture(world.random)))throw fail("WORLD_RNG_CONSUMED");
        return Map.ofEntries(Map.entry("schema","fredobot-arrow-launch-replay/1"),Map.entry("scope","OBSERVED_INPUT_NATIVE_VELOCITY_CONTRACT"),Map.entry("sampleCount",verified.size()),Map.entry("ownersObserved",verified.stream().map(v->map(v).get("owner")).distinct().sorted().toList()),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("samples",verified))),Map.entry("velocityProjectionVerified",true),Map.entry("rotationProjectionVerified",true),Map.entry("postRngVerified",true),Map.entry("nativeVelocityMethodCalls",verified.size()),Map.entry("unregisteredArrows",true),Map.entry("worldRngUnchanged",true),Map.entry("sourceRngDrawsByObserver",0),Map.entry("sourceEntityWritesByObserver",0),Map.entry("projectileTicks",0),Map.entry("sourceNextTickCompared",false),Map.entry("futureShotRngPredicted",false),Map.entry("fullArrowInitializationRestored",false),Map.entry("nativeReplayReady",false));
    }
    private static List<?> vector(Object encoded){if(!(encoded instanceof List<?> vector) || vector.size()!=3)throw fail("VECTOR");return vector;}
    private static double f64(Object encoded){double value=Double.longBitsToDouble(Long.parseUnsignedLong((String)map(encoded).get("doubleBits"),16));if(!Double.isFinite(value))throw fail("NONFINITE_DOUBLE");return value;}
    private static float f32(Object encoded){float value=Float.intBitsToFloat(Integer.parseUnsignedInt((String)map(encoded).get("floatBits"),16));if(!Float.isFinite(value))throw fail("NONFINITE_FLOAT");return value;}
    private static CombatRandomState.State state(Object encoded){Map<String,Object> value=map(encoded);if(!"fredobot-java-random/1".equals(value.get("schema")))throw fail("RNG_SCHEMA");return new CombatRandomState.State(((Number)value.get("seed48")).longValue(),(Boolean)value.get("gaussianCached"),Long.parseUnsignedLong((String)value.get("gaussianBits"),16));}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ARROW_LAUNCH_REPLAY_"+reason);}
}
