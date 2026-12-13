package com.fredoseep.combat.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.util.math.Vec3d;

/** Read-only diagnostics for one sampled branch. The live decision never consumes this timeline. */
final class CombatDodgeArrowTimeline {
    private static final class Arrow {
        Map<String,Object> firstVisible=Map.of(),firstForecast=Map.of(),firstCorrection=Map.of();
        final List<Map<String,Object>> hits=new ArrayList<>();
        Long firstArrowTick,lastArrowTick;
    }
    private final Map<UUID,Arrow> arrows=new HashMap<>();

    void observe(long tick,CombatReactiveDodge.Decision decision,float yaw,boolean sprinting){
        for(UUID id:decision.visibleArrows()){
            var arrow=arrows.computeIfAbsent(id,key->new Arrow());
            boolean firstVisible=arrow.firstVisible.isEmpty();
            boolean firstForecast=decision.forecastRun() && arrow.firstForecast.isEmpty();
            boolean firstCorrection=decision.forecastRun() && !decision.input().equals(decision.reference())
                    && arrow.firstCorrection.isEmpty();
            if(firstVisible || firstForecast || firstCorrection){
                var row=Map.<String,Object>of("tick",tick,"input",vec(decision.input()),"referenceInput",vec(decision.reference()),
                        "yaw",yaw,"sprinting",sprinting,"visibleArrowCount",decision.arrows());
                if(firstVisible)arrow.firstVisible=row;
                if(firstForecast)arrow.firstForecast=row;
                if(firstCorrection)arrow.firstCorrection=row;
            }
        }
    }

    void arrowTick(UUID id,long tick,double healthLoss,double absorptionLoss){
        var arrow=arrows.computeIfAbsent(id,key->new Arrow());
        if(arrow.firstArrowTick==null)arrow.firstArrowTick=tick;
        arrow.lastArrowTick=tick;
        if(healthLoss>0 || absorptionLoss>0)
            arrow.hits.add(Map.of("tick",tick,"healthLoss",healthLoss,"absorptionLoss",absorptionLoss));
    }

    List<Map<String,Object>> report(List<Map<String,Object>> launches){
        return launches.stream().map(launch->{
            String id=(String)launch.get("arrow");
            var arrow=arrows.getOrDefault(UUID.fromString(id),new Arrow());
            return Map.<String,Object>of("arrow",id,"shooter",launch.get("owner"),"launchTick",launch.get("tick"),
                    "firstVisibleDecision",arrow.firstVisible,"firstForecastDecision",arrow.firstForecast,
                    "firstCorrectionDecision",arrow.firstCorrection,"arrowTickWindow",arrow.firstArrowTick==null?Map.of():
                            Map.of("first",arrow.firstArrowTick,"last",arrow.lastArrowTick),
                    "acceptedHits",List.copyOf(arrow.hits));
        }).toList();
    }

    private static List<Double> vec(Vec3d v){return List.of(v.x,v.y,v.z);}
}
