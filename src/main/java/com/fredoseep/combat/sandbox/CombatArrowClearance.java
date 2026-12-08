package com.fredoseep.combat.sandbox;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Geometric probe only: arrow centre segment against the victim box used by ProjectileUtil. */
final class CombatArrowClearance {
    private static final double MARGIN=(double)0.3F;
    private CombatArrowClearance(){}

    static Map<String,Object> sample(long tick,List<Double> start,List<Double> velocity,List<Double> box,boolean hit){
        double[] origin=new double[3],delta=new double[3],min=new double[3],max=new double[3];
        double[] cuts=new double[8];
        int size=2;cuts[1]=1;
        for(int i=0;i<3;i++){
            origin[i]=start.get(i);delta[i]=velocity.get(i);
            min[i]=box.get(i)-MARGIN;max[i]=box.get(i+3)+MARGIN;
            if(delta[i]!=0){
                double lo=(min[i]-origin[i])/delta[i],hi=(max[i]-origin[i])/delta[i];
                if(lo>0 && lo<1)cuts[size++]=lo;
                if(hi>0 && hi<1)cuts[size++]=hi;
            }
        }
        Arrays.sort(cuts,0,size);
        double best=Double.POSITIVE_INFINITY,bestT=0;
        // Each face crossing partitions the squared distance into quadratics.
        for(int j=1;j<size;j++){
            double a=cuts[j-1],b=cuts[j],mid=(a+b)*.5,slope=0,constant=0;
            for(int i=0;i<3;i++){
                double x=origin[i]+delta[i]*mid;
                double face=x<min[i]?min[i]:x>max[i]?max[i]:Double.NaN;
                if(!Double.isNaN(face)){slope+=delta[i]*delta[i];constant+=(origin[i]-face)*delta[i];}
            }
            double t=slope==0?a:Math.max(a,Math.min(b,-constant/slope));
            double dist=0;
            for(int i=0;i<3;i++){
                double x=origin[i]+delta[i]*t;
                double d=Math.max(0,Math.max(min[i]-x,x-max[i]));
                dist+=d*d;
            }
            if(dist<best){best=dist;bestT=t;}
        }
        return Map.of("tick",tick,"start",start,"velocity",velocity,"playerBox",box,"closestFraction",bestT,
                "expandedBoxClearance",Math.sqrt(best),"acceptedDamage",hit);
    }
}
