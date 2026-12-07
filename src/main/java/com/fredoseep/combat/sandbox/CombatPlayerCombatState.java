package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;

/** Combat state carried through native player/arrow calls. Client position is still an input. */
public final class CombatPlayerCombatState {
    private CombatPlayerCombatState(){}
    private static final Set<String> FIELDS=Set.of("hurtTime","maxHurtTime","timeUntilRegen","lastDamageTaken","lastDamageTime","lastAttackedTime","lastAttackTime","lastAttackedTicks","joinInvulnerabilityTicks","attacker","attacking","attackingPlayer");
    public static Map<String,Object> capture(ServerPlayerEntity player){
        Map<String,Object> scalars=new TreeMap<>();for(var entry:fieldMap(player).entrySet())if(FIELDS.contains(entry.getValue().getName()))scalars.put(entry.getKey(),encode(read(entry.getValue(),player)));
        Map<String,Object> action=new LinkedHashMap<>(CombatActionState.capture(player));action.remove("entityFlags");
        return Map.of("schema","fredobot-player-combat-chain/1","uuid",player.getUuid().toString(),"health",encode(player.getHealth()),"absorption",encode(player.getAbsorptionAmount()),"scalars",scalars,"rng",CombatRandomState.capture(player.getRandom()).projection(),"action",action,"loadoutHash",CombatSnapshotIO.hash(CombatActorLoadout.capture(player)),"damageHash",CombatSnapshotIO.hash(CombatDamageState.projection(CombatDamageState.capture(player))),"hunger",CombatImpactActorState.primitiveObject(player.getHungerManager()));
    }
    /** Only packet-driven kinematics. Never health, effects, equipment, RNG or damage history. */
    static void applyPosition(ServerPlayerEntity player,Map<String,Object> input){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("PLAYER_CHAIN_WORKER_REQUIRED");Map<String,Object> base=map(input.get("base"));if(!player.getUuid().toString().equals(base.get("uuid")))throw new IllegalStateException("PLAYER_CHAIN_IDENTITY");List<?> p=(List<?>)base.get("position"),r=(List<?>)base.get("rotation"),box=(List<?>)base.get("box");player.refreshPositionAndAngles(n(p,0),n(p,1),n(p,2),(float)n(r,0),(float)n(r,1));player.setBoundingBox(new Box(n(box,0),n(box,1),n(box,2),n(box,3),n(box,4),n(box,5)));player.setOnGround((Boolean)base.get("onGround"));player.fallDistance=((Number)base.get("fallDistance")).floatValue();player.headYaw=((Number)base.get("headYaw")).floatValue();player.bodyYaw=((Number)base.get("bodyYaw")).floatValue();
    }
    static void applyHunger(ServerPlayerEntity player,Map<String,Object> expected)throws Exception{CombatImpactActorState.restorePrimitiveObject(player.getHungerManager(),map(expected.get("hunger")));}
    static ServerPlayerEntity player(ServerWorld world,Map<String,Object> state){Entity e=world.getEntity(UUID.fromString((String)state.get("uuid")));if(!(e instanceof ServerPlayerEntity p))throw new IllegalStateException("PLAYER_CHAIN_BINDING");return p;}
    static void compare(String boundary,Map<String,Object> expected,ServerPlayerEntity player){Map<String,Object> actual=capture(player);if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("PLAYER_CHAIN_STATE_MISMATCH boundary="+boundary+" tick="+player.world.getTime()+" diff="+CombatArrowStepReplay.differences(expected,actual));}
    static void compareHash(String boundary,String expected,ServerPlayerEntity player){Map<String,Object> actual=capture(player);if(!expected.equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("PLAYER_CHAIN_STATE_MISMATCH boundary="+boundary+" tick="+player.world.getTime()+" health="+player.getHealth()+" absorption="+player.getAbsorptionAmount()+" hurtTime="+player.hurtTime+" timeUntilRegen="+player.timeUntilRegen+" expectedHash="+expected+" actualHash="+CombatSnapshotIO.hash(actual));}
    private static double n(List<?> v,int i){return ((Number)v.get(i)).doubleValue();}
}
