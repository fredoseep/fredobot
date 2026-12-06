package com.fredoseep.testing.combat;

import com.fredoseep.combat.MobAvoidance;
import com.fredoseep.motion.LocalGroundSearch;
import com.fredoseep.testing.CreativeTestContext;
import com.fredoseep.testing.CreativeWorldScenario;
import com.fredoseep.testing.TestBatch;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Native flat-ground end-to-end trials: detour, blocked corridor, archers, ambush and exemption switches.
 * Server tasks only create fixtures / observe current aggression. No server AI is advanced for prediction.
 */
public final class ThreatNavigationScenario implements CreativeWorldScenario {
    private record Trial(String layout){}
    private record Observation(long tick,float health,String requestedPhase,List<MixedThreatController.Enemy> enemies,List<UUID> missing){}
    private final List<Trial> trials=List.of(new Trial("open_melee"),new Trial("blocked_corridor"),new Trial("archers"),new Trial("ambush"),new Trial("archers"),new Trial("archers"),new Trial("global_off"),new Trial("entity_exempt"));
    private final List<Map<String,Object>> results=new ArrayList<>();
    private volatile List<UUID> ids=List.of();
    private volatile Observation reply;
    private volatile String error;
    private volatile boolean closed;
    private Map<UUID,MobEntity> retained=new LinkedHashMap<>(); // server thread only
    private boolean querying,released,ambushReleased,seenAggression;
    private int index,phase,enteredAge,lastAge=-1,startAge,lastSpawnAttempt,spawnRetries;
    private long lastTick=-1;
    private float previousHealth=40;
    private double damage,maxSide;
    private boolean savedEnabled;
    private ThreatNavigationExperiment controller;
    private AutoCloseable attackObservation;
    private List<Map<String,Object>> nativeAttacks=List.of();
    @Override public String name(){return "threat_navigation";}
    private String layout(){return trials.get(index).layout();}
    @Override public void start(CreativeTestContext c){
        savedEnabled=MobAvoidance.isEnabled();c.command("/gamerule doMobSpawning false");c.command("/difficulty normal");c.command("/gamerule naturalRegeneration false");c.command("/time set midnight");c.command("/gamerule doDaylightCycle false");
        c.command("/attribute @s minecraft:generic.max_health base set 40");
        c.event("threat_navigation_plan",Map.of("cases",trials.size(),"prediction","native Fusion player + approximate pursuit/bow reactions; no future server AI","scope","experimental dry flat ground; no terrain edits; original goal retained across combat"));setup(c);
    }
    private void setup(CreativeTestContext c){
        stop();for(UUID id:ids){MobAvoidance.setExempt(id,false);c.command("/kill "+id);}c.command("/kill @e[type=minecraft:arrow]");
        MobAvoidance.setEnabled(!layout().equals("global_off"));ids=layout().equals("archers")?List.of(UUID.randomUUID(),UUID.randomUUID()):List.of(UUID.randomUUID());retained=new LinkedHashMap<>();reply=null;querying=released=ambushReleased=seenAggression=false;error=null;lastTick=-1;damage=maxSide=0;previousHealth=40;
        c.command("/gamemode creative");c.command("/fill -16 3 -4 16 3 16 minecraft:stone");c.command("/fill -16 4 -4 16 9 16 minecraft:air");c.command("/tp @s 0.5 4.0 0.5 0 0");
        c.command("/effect clear @s");c.command("/effect give @s minecraft:instant_health 1 10 true");c.command("/replaceitem entity @s hotbar.1 minecraft:iron_axe");c.command("/replaceitem entity @s hotbar.2 minecraft:cobblestone 32");
        if(layout().equals("blocked_corridor")){
            c.command("/fill -16 4 -4 -1 8 16 minecraft:stone");c.command("/fill 1 4 -4 16 8 16 minecraft:stone");
            c.command("/fill 0 4 -4 0 8 -4 minecraft:stone");c.command("/fill 0 4 16 0 8 16 minecraft:stone");
        }
        for(UUID id:ids)spawnFixture(c,id);
        if(layout().equals("entity_exempt"))MobAvoidance.setExempt(ids.get(0),true);
        nativeAttacks=List.of();attackObservation=CriticalCombatScenario.beginObservation(c.client.player.getUuid(),ids,rows->nativeAttacks=rows);
        enteredAge=c.client.player.age;lastSpawnAttempt=enteredAge;spawnRetries=0;phase=0;c.phase("THREAT NAV "+(index+1)+"/"+trials.size()+" "+layout()+" PREPARE");
    }
    private void spawnFixture(CreativeTestContext c,UUID id){
        if(layout().equals("archers"))spawn(c,id,"skeleton",id.equals(ids.get(0))?-5.5:6.5,id.equals(ids.get(0))?6.5:8.5);
        else spawn(c,id,"zombie",layout().equals("ambush")?2.0:layout().equals("global_off") || layout().equals("entity_exempt")?2.5:.5,layout().equals("ambush")?9.5:6.5);
    }
    private void spawn(CreativeTestContext c,UUID id,String type,double x,double z){
        c.command("/summon minecraft:"+type+" "+x+" 4.0 "+z+" {UUID:"+PacketCombatScenario.uuidNbt(id)+",NoAI:1b,Health:20f,PersistenceRequired:1b"+(type.equals("skeleton")?",HandItems:[{id:\"minecraft:bow\",Count:1b},{}]":"")+"}");
    }
    private void release(CreativeTestContext c){
        var expected=ids;UUID player=c.client.player.getUuid();c.client.getServer().execute(()->{
            if(closed || ids!=expected)return;ServerWorld w=c.client.getServer().getWorld(World.OVERWORLD);ServerPlayerEntity p=c.client.getServer().getPlayerManager().getPlayer(player);
            for(UUID id:expected){Entity e=w.getEntity(id);if(e instanceof MobEntity m && p!=null){m.setAiDisabled(false);m.setTarget(p);}else error="missing fixture "+id;}
        });
    }
    private void query(CreativeTestContext c){
        querying=true;boolean preparing=phase==0;String requestedPhase=controller==null?"PREPARE":controller.phase();var expected=ids;var references=retained;UUID player=c.client.player.getUuid();String group=layout().equals("archers")?"skeleton":"zombie";
        c.client.getServer().execute(()->{try{
            if(closed || ids!=expected)return;ServerWorld w=c.client.getServer().getWorld(World.OVERWORLD);ServerPlayerEntity p=c.client.getServer().getPlayerManager().getPlayer(player);
            if(p==null)throw new IllegalStateException("missing player");List<MixedThreatController.Enemy> out=new ArrayList<>();List<UUID> missing=new ArrayList<>();
            for(UUID id:expected){Entity e=w.getEntity(id);MobEntity m=e instanceof MobEntity found?found:references.get(id);
                if(m==null){if(preparing){missing.add(id);continue;}throw new IllegalStateException("fixture never observed after setup acknowledgement "+id);}references.put(id,m);
                if(e==null && m.getHealth()>0)throw new IllegalStateException("living fixture removed");
                out.add(new MixedThreatController.Enemy(id,m.getEntityId(),group,m.getX(),m.getY(),m.getZ(),m.getHealth(),m.getTarget()==p && !m.isAiDisabled()));
            }
            if(!closed && ids==expected)reply=new Observation(w.getTime(),p.getHealth(),requestedPhase,List.copyOf(out),List.copyOf(missing));
        }catch(Exception e){if(!closed && ids==expected)error=e.toString();}});
    }
    @Override public void tick(CreativeTestContext c){
        if(closed || c.done())return;
        if(error!=null){c.complete(TestBatch.Outcome.ERROR,"THREAT_OBSERVATION_ERROR",Map.of("error",error));return;}
        ThreatNavigationExperiment.pump(c.client);
        if(c.client.isPaused())return;
        int age=c.client.player.age;if(age==lastAge)return;lastAge=age;
        if(phase==0){
            if(age-enteredAge>200){c.complete(TestBatch.Outcome.ERROR,"THREAT_FIXTURE_SETUP_TIMEOUT",Map.of("layout",layout(),"expectedIds",ids.stream().map(Object::toString).toList(),"spawnRetries",spawnRetries));return;}
            if(age-enteredAge<30 || c.client.player.inventory.getStack(1).getItem()!=Items.IRON_AXE)return;
        }
        if(!querying)query(c);if(reply==null)return;
        var observed=reply;reply=null;querying=false;if(observed.tick()<=lastTick)return;lastTick=observed.tick();
        if(phase==0){
            if(!observed.missing().isEmpty()){
                if(age-lastSpawnAttempt>=20 && spawnRetries<5){
                    lastSpawnAttempt=age;spawnRetries++;
                    c.event("threat_fixture_retry",Map.of("case",index+1,"layout",layout(),"retry",spawnRetries,"missingIds",observed.missing().stream().map(Object::toString).toList(),"serverTick",observed.tick()));
                    for(UUID id:observed.missing())spawnFixture(c,id);
                }
                return;
            }
            c.event("threat_fixture_ready",Map.of("case",index+1,"layout",layout(),"count",observed.enemies().size(),"spawnRetries",spawnRetries,"serverTick",observed.tick()));
            previousHealth=observed.health();
            c.command("/gamemode survival");c.client.player.inventory.selectedSlot=1;c.client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(1));
            if(!layout().equals("ambush")){release(c);released=true;}
            phase=1;enteredAge=age;return;
        }
        seenAggression|=observed.enemies().stream().anyMatch(MixedThreatController.Enemy::attacking);
        double loss=Math.max(0,previousHealth-observed.health());
        if(loss>0){Map<String,Object> dump=new LinkedHashMap<>(controller==null?Map.of():controller.damageDump());dump.put("case",index+1);dump.put("layout",layout());dump.put("phaseWhenQueried",observed.requestedPhase());dump.put("loss",loss);dump.put("health",observed.health());dump.put("serverTick",observed.tick());c.event("threat_damage",dump);}
        damage+=loss;previousHealth=observed.health();
        if(phase==1){
            if(age-enteredAge>200){c.complete(TestBatch.Outcome.ERROR,"THREAT_AGGRESSION_TIMEOUT",Map.of("layout",layout()));return;}
            if(age-enteredAge<8 || released && observed.enemies().stream().noneMatch(MixedThreatController.Enemy::attacking))return;
            controller=new ThreatNavigationExperiment(c.client,new LocalGroundSearch.Goal(.5,4,12.5),row->{Map<String,Object> tagged=new LinkedHashMap<>(row);tagged.put("case",index+1);tagged.put("layout",layout());c.event("threat_navigation",tagged);});controller.observe(observed.tick(),observed.enemies());phase=2;startAge=age;c.phase("THREAT NAV "+layout()+" RUN");return;
        }
        controller.observe(observed.tick(),observed.enemies());controller.fightTick();maxSide=Math.max(maxSide,Math.abs(c.client.player.getX()-.5));
        if(layout().equals("ambush") && !ambushReleased && age-startAge>=20){release(c);ambushReleased=true;c.event("threat_ambush_release",Map.of("age",age,"player",List.of(c.client.player.getX(),c.client.player.getY(),c.client.player.getZ())));}
        if(controller.done() || age-startAge>800 || !c.client.player.isAlive()){
            Map<String,Object> row=new LinkedHashMap<>(controller.summary());row.put("case",index+1);row.put("layout",layout());row.put("damage",damage);row.put("maxSideDistance",maxSide);row.put("ticks",age-startAge);row.put("arrived",controller.phase().equals("DONE"));row.put("observedAggression",seenAggression);row.put("enabled",MobAvoidance.isEnabled());row.put("entityExempt",layout().equals("entity_exempt"));
            stopAttackObservation();row.put("serverAttackEvents",nativeAttacks);row.put("serverAttackHeads",nativeAttacks.stream().filter(e->"ATTACK_HEAD".equals(e.get("signal"))).count());row.put("serverCritSignals",nativeAttacks.stream().filter(e->"CRIT_PARTICLES".equals(e.get("signal"))).count());row.put("serverProbeComplete",((Number)row.get("serverAttackHeads")).longValue()==((Number)row.get("attacks")).longValue());
            results.add(Map.copyOf(row));c.event("threat_navigation_result",row);stop();
            if(++index<trials.size()){setup(c);return;}
            boolean arrived=results.stream().allMatch(r->Boolean.TRUE.equals(r.get("arrived")));
            boolean aggression=results.stream().allMatch(r->Boolean.TRUE.equals(r.get("observedAggression")));
            boolean detour=results.stream().anyMatch(r->r.get("layout").equals("open_melee") && ((Number)r.get("maxSideDistance")).doubleValue()>.8);
            boolean corridor=results.stream().anyMatch(r->r.get("layout").equals("blocked_corridor") && ((Number)r.get("engagements")).intValue()>0 && ((Number)r.get("attacks")).intValue()>0);
            boolean ambush=results.stream().anyMatch(r->r.get("layout").equals("ambush") && ((Number)r.get("replans")).intValue()+((Number)r.get("engagements")).intValue()>0);
            boolean exempt=results.stream().filter(r->r.get("layout").equals("global_off") || r.get("layout").equals("entity_exempt")).allMatch(r->((Number)r.get("engagements")).intValue()==0 && ((Number)r.get("attacks")).intValue()==0);
            boolean functional=arrived && aggression && detour && corridor && ambush && exempt;
            double protectedDamage=results.stream().filter(r->Boolean.TRUE.equals(r.get("enabled")) && !Boolean.TRUE.equals(r.get("entityExempt"))).mapToDouble(r->((Number)r.get("damage")).doubleValue()).sum();
            double rangedDamage=results.stream().filter(r->r.get("layout").equals("archers")).mapToDouble(r->((Number)r.get("damage")).doubleValue()).sum();
            Map<String,Object> summary=new LinkedHashMap<>();summary.put("cases",results.size());summary.put("allArrived",arrived);summary.put("observedAggression",aggression);summary.put("detour",detour);summary.put("corridorEngagement",corridor);summary.put("ambushReaction",ambush);summary.put("policyControls",exempt);summary.put("functionalPass",functional);summary.put("protectedDamage",protectedDamage);summary.put("rangedDamage",rangedDamage);summary.put("zeroProtectedDamage",protectedDamage==0);summary.put("meaning","PASS requires completed controls and zero damage in enabled non-exempt cases; MISMATCH retains functioning-but-hit results");
            c.complete(!functional?TestBatch.Outcome.ERROR:protectedDamage==0?TestBatch.Outcome.PASS:TestBatch.Outcome.MISMATCH,"THREAT_NAVIGATION_COMPLETE",summary);
        }
    }
    private void stopAttackObservation(){if(attackObservation!=null){try{attackObservation.close();}catch(Exception error){throw new IllegalStateException("Closing attack observer",error);}finally{attackObservation=null;}}}
    private void stop(){stopAttackObservation();if(controller!=null){controller.close();controller=null;}}
    @Override public void close(CreativeTestContext c){closed=true;stop();for(UUID id:ids)MobAvoidance.setExempt(id,false);MobAvoidance.setEnabled(savedEnabled);}
}
