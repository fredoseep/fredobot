package com.fredoseep.combat.sandbox;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.world.ServerWorld;

/** Deterministic future arrow allocation for an explicitly owned prediction only. */
public final class CombatScriptedArrowBirths implements AutoCloseable {
    private static final ThreadLocal<CombatScriptedArrowBirths> ACTIVE=new ThreadLocal<>();
    private final ServerWorld world;
    private final Set<UUID> shooters;
    private final long seed;
    private final Long sampleSeed;
    private final Map<UUID,Integer> shooterOrdinals=new HashMap<>();
    private int births;

    CombatScriptedArrowBirths(ServerWorld world,Set<UUID> shooters,long seed,Long sampleSeed){
        if(!Boolean.getBoolean("fredobot.shadow.native") || ACTIVE.get()!=null)throw new IllegalStateException("SCRIPTED_BIRTH_SCOPE");
        this.world=world;this.shooters=Set.copyOf(shooters);this.seed=seed;this.sampleSeed=sampleSeed;ACTIVE.set(this);
    }
    public static void born(ArrowEntity arrow,LivingEntity shooter){
        if(!Boolean.getBoolean("fredobot.shadow.native"))return;
        CombatScriptedArrowBirths scope=ACTIVE.get();
        if(scope==null || arrow.world!=scope.world || shooter.world!=scope.world || !scope.shooters.contains(shooter.getUuid()))return;
        int ordinal=++scope.births;
        if(ordinal>8)throw new IllegalStateException("SCRIPTED_BIRTH_LIMIT");
        long seed=scope.seed+0x9e3779b97f4a7c15L*ordinal;
        arrow.setUuid(UUID.nameUUIDFromBytes(("fredobot/scripted-arrow/1/"+seed+"/"+shooter.getUuid()).getBytes(StandardCharsets.UTF_8)));
        long rngSeed=scope.sampleSeed==null?seed:sampleArrowSeed(scope.sampleSeed,shooter.getUuid(),
                scope.shooterOrdinals.merge(shooter.getUuid(),1,Integer::sum));
        CombatArrowLaunchCapture.generator(arrow).setSeed(rngSeed);
    }
    static long sampleArrowSeed(long sample,UUID owner,int ordinal){
        long mixed=sample ^ owner.getMostSignificantBits() ^ Long.rotateLeft(owner.getLeastSignificantBits(),23)
                ^ (0x9e3779b97f4a7c15L*ordinal);
        mixed=(mixed^(mixed>>>30))*0xbf58476d1ce4e5b9L;
        mixed=(mixed^(mixed>>>27))*0x94d049bb133111ebL;
        return mixed^(mixed>>>31);
    }

    int count(){return births;}
    @Override public void close(){
        if(ACTIVE.get()!=this)throw new IllegalStateException("SCRIPTED_BIRTH_SCOPE_ORDER");
        ACTIVE.remove();
    }
}
