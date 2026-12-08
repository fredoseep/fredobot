package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.map;
import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.read;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/** Read-only pre-tick inputs. A geometric intersection isn't proof of an entity hit. */
final class CombatArrowDamageProbe {
    private static final Field LAST_DAMAGE=lastDamageField();
    private static final String LAST_DAMAGE_KEY=CombatRuntimeGraph.key(LAST_DAMAGE);
    private static final String DAMAGE_KEY=PersistentProjectileEntity.class.getName()+"#damage";

    private CombatArrowDamageProbe(){}

    static Double baseDamage(Map<String,Object> arrowState){
        if(!(arrowState.get("scalars") instanceof Map<?,?> scalars) || !scalars.containsKey(DAMAGE_KEY))return null;
        return CombatArrowStepState.f64(scalars.get(DAMAGE_KEY));
    }

    record Before(double baseDamage,boolean critical,int timeUntilRegen,float lastDamageTaken,float health,float absorption){
        Map<String,Object> report(double speed,float healthAfter,float absorptionAfter){
            Map<String,Object> out=new LinkedHashMap<>(Map.of("baseDamage",baseDamage,"critical",critical,
                    "timeUntilRegen",timeUntilRegen,"lastDamageTaken",lastDamageTaken,
                    "healthBefore",health,"healthAfter",healthAfter,"absorptionBefore",absorption,"absorptionAfter",absorptionAfter));
            if(!critical){
                int raw=MathHelper.ceil(MathHelper.clamp((double)(float)speed*baseDamage,0,Integer.MAX_VALUE));
                out.put("uncriticalRawDamageAtPreTickSpeed",raw);
                out.put("wouldFailHurtCooldownThreshold",timeUntilRegen>10 && raw<=lastDamageTaken);
            }
            return Map.copyOf(out);
        }
    }

    static Before before(PersistentProjectileEntity arrow,ServerPlayerEntity player){
        return new Before(arrow.getDamage(),arrow.isCritical(),player.timeUntilRegen,
                (float)read(LAST_DAMAGE,player),player.getHealth(),player.getAbsorptionAmount());
    }

    static Map<String,Object> fromTrace(Map<String,Object> call,Map<String,Object> arrow,List<Double> velocity){
        Double damage=baseDamage(arrow);
        if(damage==null || !(call.get("playerCombatBefore") instanceof Map<?,?> combat)
                || !(combat.get("scalars") instanceof Map<?,?> scalars) || !scalars.containsKey(LAST_DAMAGE_KEY))return Map.of();
        var cooldown=scalars.entrySet().stream()
                .filter(e->((String)e.getKey()).endsWith("#timeUntilRegen")).findFirst().map(Map.Entry::getValue).orElse(null);
        if(!(cooldown instanceof Number ticks))return Map.of();
        var before=map(call.get("playerBefore"));
        var after=map(call.get("playerAfter"));
        var probe=new Before(damage,Boolean.TRUE.equals(arrow.get("critical")),ticks.intValue(),f32(scalars.get(LAST_DAMAGE_KEY)),
                f32(before.get("health")),f32(before.get("absorption")));
        double speed=new Vec3d(velocity.get(0),velocity.get(1),velocity.get(2)).length();
        return probe.report(speed,f32(after.get("health")),f32(after.get("absorption")));
    }

    static List<Map<String,Object>> acceptedLosses(List<Map<String,Object>> samples){
        return samples.stream()
                .filter(sample->Boolean.TRUE.equals(sample.get("acceptedDamage")) && sample.get("damageProbe") instanceof Map<?,?>)
                .map(sample->{
                    var inputs=map(sample.get("damageProbe"));
                    return Map.<String,Object>of("tick",((Number)sample.get("tick")).longValue(),
                            "healthLoss",loss(inputs,"healthBefore","healthAfter"),
                            "absorptionLoss",loss(inputs,"absorptionBefore","absorptionAfter"));
                }).toList();
    }

    static String amountStatus(List<Long> actualHits,List<Map<String,Object>> actualLosses,
                               List<Long> otherHits,List<Map<String,Object>> otherLosses){
        if(!actualHits.equals(otherHits))return "HIT_TICKS_DIFFER";
        if(!actualHits.equals(lossTicks(actualLosses)) || !otherHits.equals(lossTicks(otherLosses)))return "SAMPLES_MISSING";
        for(int i=0;i<actualLosses.size();i++){
            var a=actualLosses.get(i);
            var b=otherLosses.get(i);
            if(Math.abs(number(a,"healthLoss")-number(b,"healthLoss"))>1e-5
                    || Math.abs(number(a,"absorptionLoss")-number(b,"absorptionLoss"))>1e-5)return "DIFFERS";
        }
        return actualHits.isEmpty()?"NO_DAMAGE_EVENTS":"MATCHED";
    }

    private static List<Long> lossTicks(List<Map<String,Object>> events){
        return events.stream().map(event->((Number)event.get("tick")).longValue()).toList();
    }

    private static double loss(Map<String,Object> inputs,String before,String after){
        return number(inputs,before)-number(inputs,after);
    }

    private static double number(Map<String,Object> inputs,String key){return ((Number)inputs.get(key)).doubleValue();}

    private static float f32(Object value){return (float)CombatArrowStepState.scalar(value,float.class);}
    private static Field lastDamageField(){
        try{return LivingEntity.class.getDeclaredField("lastDamageTaken");}
        catch(NoSuchFieldException error){throw new IllegalStateException("ARROW_DAMAGE_PROBE_LAYOUT",error);}
    }
}
