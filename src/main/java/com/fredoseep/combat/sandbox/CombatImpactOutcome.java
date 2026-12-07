package com.fredoseep.combat.sandbox;

import java.util.List;
import java.util.Map;

/** JDK-only readable outcome derived from the independently hash-checked states. */
public final class CombatImpactOutcome {
    private CombatImpactOutcome(){}
    public static Map<String,Object> row(Map<String,Object> sample){
        Map<String,Object> before=map(sample.get("before")),after=map(sample.get("after")),b=map(before.get("target")),a=map(after.get("target"));
        float healthBefore=f32(b.get("health")),healthAfter=f32(a.get("health")),absorptionBefore=f32(b.get("absorption")),absorptionAfter=f32(a.get("absorption"));
        Map<String,Object> outcome=Map.ofEntries(Map.entry("healthBefore",healthBefore),Map.entry("healthAfter",healthAfter),Map.entry("healthLost",healthBefore-healthAfter),Map.entry("absorptionLost",absorptionBefore-absorptionAfter),Map.entry("critical",map(before.get("arrow")).get("critical")),Map.entry("knockbackChanged",!CombatSnapshotIO.hash(map(b.get("velocity"))).equals(CombatSnapshotIO.hash(map(a.get("velocity"))))),Map.entry("velocityAfter",a.get("velocity")),Map.entry("hurtTimeAfter",field(map(a.get("scalars")),"hurtTime")),Map.entry("damageRecordsAfter",((List<?>)map(a.get("damage")).get("records")).size()),Map.entry("arrowRemoved",field(map(map(after.get("arrow")).get("scalars")),"removed")));
        String name=(String)sample.get("case");boolean accepted=healthAfter<healthBefore || absorptionAfter<absorptionBefore;
        if(!List.of("normal","critical","armor","absorption","invulnerable","punch","hurt_resistant","player_armor_absorption").contains(name))throw new IllegalStateException("IMPACT_CASE_UNKNOWN");
        if(name.equals("invulnerable") || name.equals("hurt_resistant")){if(accepted || !Boolean.FALSE.equals(outcome.get("arrowRemoved")))throw new IllegalStateException("IMPACT_REJECT_BRANCH_NOT_EXERCISED "+name);}
        else if(!accepted || !Boolean.TRUE.equals(outcome.get("arrowRemoved")))throw new IllegalStateException("IMPACT_ACCEPT_BRANCH_NOT_EXERCISED "+name);
        if(!Boolean.valueOf(name.equals("critical")).equals(outcome.get("critical")))throw new IllegalStateException("IMPACT_CRITICAL_PROFILE");
        if(name.equals("absorption") && !(absorptionAfter<absorptionBefore))throw new IllegalStateException("IMPACT_ABSORPTION_NOT_EXERCISED");
        if(name.equals("armor") && Boolean.TRUE.equals(map(map(map(b.get("loadout")).get("equipment")).get("CHEST")).get("empty")))throw new IllegalStateException("IMPACT_ARMOR_NOT_EQUIPPED");
        if(name.equals("player_armor_absorption") && (!(absorptionAfter<absorptionBefore) || !(healthAfter<healthBefore) || !"PLAYER".equals(b.get("kind"))))throw new IllegalStateException("IMPACT_PLAYER_BRANCH_NOT_EXERCISED");
        return Map.of("case",name,"worldTick",sample.get("worldTick"),"beforeHash",CombatSnapshotIO.hash(before),"afterHash",CombatSnapshotIO.hash(after),"contextHash",CombatSnapshotIO.hash(map(sample.get("terrain"))),"outcome",outcome);
    }
    private static Object field(Map<String,Object> fields,String name){return fields.entrySet().stream().filter(e->e.getKey().endsWith("#"+name)).findFirst().orElseThrow(()->new IllegalStateException("IMPACT_OUTCOME_FIELD "+name)).getValue();}
    private static float f32(Object value){return Float.intBitsToFloat(Integer.parseUnsignedInt((String)map(value).get("floatBits"),16));}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object value){if(!(value instanceof Map<?,?>))throw new IllegalStateException("IMPACT_OUTCOME_DATA");return (Map<String,Object>)value;}
}
