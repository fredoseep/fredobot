package com.fredoseep.testing.combat;

import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.testing.CreativeTestContext;
import com.fredoseep.testing.CreativeWorldScenario;
import com.fredoseep.testing.TestBatch;
import net.minecraft.client.input.Input;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Automatic flat-world live projectile validation. Commands create fixtures only.
 * Prediction/defence reads client observations; never uses server future state.
 */
public final class ProjectileFusionScenario implements CreativeWorldScenario {
    private record Trial(String type,String variant){}
    private final List<Trial> trials=new ArrayList<>();
    private final Set<String> seen=new LinkedHashSet<>();
    private final List<Map<String,Object>> results=new ArrayList<>();
    private int index,phase,enteredAge,lastAge=-1,samples;
    private UUID id;
    private Input saved,owned;
    private ArrowBlockGuard guard;
    private ArrowEvasionExperiment evade;
    private boolean autoJump,observed,sentReturn,reflected;
    private int red,green,expectedNativeAge;
    private Vec3d expected,incoming;
    private double error,maxError;
    private float initialHealth;
    @Override public String name(){return "projectile_fusion";}
    @Override public void start(CreativeTestContext c){
        for(String type:List.of("arrow","trident","small_fireball","fireball","dragon_fireball"))
            for(String variant:List.of("baseline","defend","miss","side_support"))trials.add(new Trial(type,variant));
        c.command("/gamerule doMobSpawning false");c.command("/difficulty normal");c.command("/gamerule naturalRegeneration false");
        c.command("/attribute @s minecraft:generic.max_health base set 40");
        c.command("/gamerule mobGriefing false");c.phase("PROJECTILE_FUSION_SETUP");setup(c);
    }
    private Trial trial(){return trials.get(index);}
    private void setup(CreativeTestContext c){
        release(c);observed=sentReturn=reflected=false;red=green=samples=0;error=maxError=0;expected=null;incoming=null;id=UUID.randomUUID();
        c.command("/gamemode creative");c.command("/kill @e[type=!minecraft:player]");
        c.command("/fill -12 3 -12 12 3 12 minecraft:stone");c.command("/fill -12 4 -12 12 10 12 minecraft:air");
        c.command("/tp @s 0.5 4.0 0.5 0 0");c.command("/clear @s");c.command("/replaceitem entity @s hotbar.1 minecraft:iron_axe");
        c.command("/replaceitem entity @s hotbar.2 minecraft:cobblestone 32");c.command("/effect give @s minecraft:instant_health 1 10 true");
        if(trial().variant().equals("side_support"))c.command("/setblock 1 5 3 minecraft:stone");
        enteredAge=c.client.player.age;phase=0;c.phase("PROJECTILE "+(index+1)+"/"+trials.size()+" "+trial().type()+" "+trial().variant());
    }
    @Override public void tick(CreativeTestContext c){
        if(c.done() || c.client.player==null || c.client.world==null)return;
        int age=c.client.player.age;if(lastAge==age)return;lastAge=age;
        if(phase==0){
            if(age-enteredAge<25)return;
            c.command("/gamemode survival");enteredAge=age;phase=1;return;
        }
        if(phase==1){
            if(age-enteredAge<5)return;
            initialHealth=c.client.player.getHealth();saved=c.client.player.input;autoJump=c.client.options.autoJump;c.client.options.autoJump=false;
            boolean defend=!trial().variant().equals("baseline");guard=defend?new ArrowBlockGuard(c.client.world,null):null;evade=new ArrowEvasionExperiment(Set.of());
            owned=new Input(){@Override public void tick(boolean slow){
                movementForward=movementSideways=0;pressingForward=pressingBack=pressingLeft=pressingRight=jumping=sneaking=false;
                c.client.player.setSprinting(false);
                if(!defend)return;
                ArrowEvasionExperiment.Control control=guard.update(c.client,.5,8.5,row->event(c,row));
                // Let the ghast shot enter melee range: this measures reflection, not arrow-style evasion.
                if(!trial().type().equals("fireball") && (control==null || guard.bypassing())){
                    ArrowEvasionExperiment.Control avoid=evade.update(c.client,.5,8.5,row->event(c,row));if(avoid!=null)control=avoid;
                }
                if(control==null)return;double yaw=Math.toRadians(c.client.player.yaw);
                movementForward=(float)(-control.x()*Math.sin(yaw)+control.z()*Math.cos(yaw));movementSideways=(float)(control.x()*Math.cos(yaw)+control.z()*Math.sin(yaw));
                pressingForward=movementForward>.01;pressingBack=movementForward<-.01;pressingLeft=movementSideways>.01;pressingRight=movementSideways<-.01;jumping=control.jump();
            }};
            c.client.player.input=owned;
            String x=trial().variant().equals("miss")?"6.5":"0.5";
            boolean fire=trial().type().contains("fireball");
            String nbt="{UUID:"+PacketCombatScenario.uuidNbt(id)+",Motion:[0d,0d,-0.8d]"+(fire?",power:[0d,0d,-0.1d]":"")+"}";
            c.command("/summon minecraft:"+trial().type()+" "+x+" 5.5 8.5 "+nbt);
            enteredAge=age;phase=2;return;
        }
        Entity entity=c.client.world.getEntities(c.client.player,c.client.player.getBoundingBox().expand(64),e->id.equals(e.getUuid())).stream().findFirst().orElse(null);
        if(entity!=null){
            observed=true;seen.add(trial().type());
            if(expected!=null && entity.age==expectedNativeAge+1){
                double e=Math.sqrt(expected.squaredDistanceTo(new Vec3d(entity.getX(),entity.getY(),entity.getZ())));samples++;error+=e;maxError=Math.max(maxError,e);
                c.event("projectile_native_sample",Map.of("case",index,"type",trial().type(),"age",entity.age,"error",e,"returnPending",sentReturn));
            }
            if(sentReturn && entity instanceof FireballEntity && incoming!=null){Vec3d v=entity.getVelocity();if(v.x*incoming.x+v.y*incoming.y+v.z*incoming.z<0)reflected=true;}
        }
        expected=null;
        ProjectileFusion.tick(c.client);
        for(var p:ProjectileFusion.visible(c.client))if(p.track().entity().getUuid().equals(id)){
            if(p.dangerous())red++;else green++;
            if(!p.track().segments().isEmpty()){
                var first=p.track().segments().get(0);
                if(!first.terminal()){expected=first.to();expectedNativeAge=p.track().entity().age;}
            }
        }
        if(age-enteredAge<65)return;
        Map<String,Object> result=new LinkedHashMap<>();result.put("case",index);result.put("type",trial().type());result.put("variant",trial().variant());result.put("observed",observed);
        result.put("damage",Math.max(0,initialHealth-c.client.player.getHealth()));result.put("redFrames",red);result.put("greenFrames",green);result.put("nativeSamples",samples);
        result.put("meanPositionError",samples==0?-1:error/samples);result.put("maxPositionError",maxError);result.put("returnSent",sentReturn);result.put("nativeReflected",reflected);result.put("guard",guard==null?Map.of():guard.summary());
        results.add(Map.copyOf(result));c.event("projectile_case_result",result);release(c);
        if(++index<trials.size()){setup(c);return;}
        boolean allObserved=results.stream().allMatch(row->Boolean.TRUE.equals(row.get("observed")));
        boolean returned=results.stream().anyMatch(row->Boolean.TRUE.equals(row.get("nativeReflected")));
        c.complete(allObserved && seen.size()==5 && returned?TestBatch.Outcome.PASS:TestBatch.Outcome.ERROR,"PROJECTILE_MEASUREMENT_COMPLETE",Map.of("types",List.copyOf(seen),"cases",results.size(),"allObserved",allObserved,"nativeGhastReturn",returned,"meaning","PASS validates observation/return only; compare damage and native residuals per case"));
    }
    private void event(CreativeTestContext c,Map<String,Object> row){
        if("GHAST_RETURN_ATTACK_SENT".equals(row.get("kind"))){sentReturn=true;Object v=row.get("incoming");if(v instanceof List<?> list)incoming=new Vec3d(((Number)list.get(0)).doubleValue(),((Number)list.get(1)).doubleValue(),((Number)list.get(2)).doubleValue());}
        c.event("projectile_controller",row);
    }
    private void release(CreativeTestContext c){
        if(guard!=null){guard.close();guard=null;}
        if(c.client.player!=null && saved!=null && c.client.player.input==owned)c.client.player.input=saved;
        if(saved!=null)c.client.options.autoJump=autoJump;saved=owned=null;
    }
    @Override public void close(CreativeTestContext c){release(c);}
}
