package com.fredoseep.combat.sandbox;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.util.math.Vec3d;

/** Phase choices for the bounded search in the isolated two-shooter fixture. */
record CombatDodgeBranch(Opening opening, Evasion evasion, Recovery recovery) {
    enum Opening { ORBIT, WIDE_ORBIT }
    enum Evasion { FORECAST, KEEP_TANGENT }
    enum Recovery { COUNTER, KEEP_ORBIT, WITHDRAW }
    enum Phase { OPENING, INCOMING, WAIT_CLEAR, RECOVERY }

    static List<CombatDodgeBranch> plans(){
        return Arrays.stream(Opening.values()).flatMap(opening->
                Arrays.stream(Evasion.values()).flatMap(evasion->
                        Arrays.stream(Recovery.values()).map(recovery->new CombatDodgeBranch(opening,evasion,recovery)))).toList();
    }

    String id(){return "BRANCH_"+opening+"_"+evasion+"_"+recovery;}

    Map<String,String> report(){
        return Map.of("opening",opening.name(),"evasion",evasion.name(),"recovery",recovery.name());
    }

    Vec3d orbit(double range,boolean openingTicks){
        if(opening==Opening.ORBIT)return CombatOrbitPolicy.orbit(range,1,openingTicks);
        // Orbit further out before release, retaining a strong tangential component.
        double radial=Math.max(-.55,Math.min(.28,(range-9.0)*.27));
        return new Vec3d(Math.sqrt(1-radial*radial),0,radial);
    }

    Vec3d recover(double range,Vec3d orbit){
        return switch(recovery){
            case COUNTER->range>3?new Vec3d(0,0,1):Vec3d.ZERO;
            case KEEP_ORBIT->orbit;
            case WITHDRAW->range<9.0?new Vec3d(.60,0,-.80):orbit;
        };
    }
}
