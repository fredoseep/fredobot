package com.fredoseep.testing.combat;

import com.fredoseep.testing.CreativeTestContext;
import com.fredoseep.testing.CreativeWorldScenario;
import com.fredoseep.testing.TestBatch;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** First mixed-threat test. Server tasks create fixtures and return read-only observations only.
 * Decisions run on client; ordinary attack/input APIs; no artificial combat damage or velocity. */
public final class MixedThreatScenario implements CreativeWorldScenario {
    public record Spawn(String group,double x,double z,boolean aggressive){
        public Spawn(String group,double x,double z){this(group,x,z,true);}
    }
    public record Trial(String layout,int repeat,boolean unified,boolean attack,List<Spawn> spawns){}
    private record Snapshot(long tick,double px,double py,double pz,float health,float cooldown,boolean axe,List<MixedThreatController.Enemy> enemies){}
    private enum Phase { ARRIVE,FLOOR,SETUP,PREPARE,FIGHT,DONE }
    public static List<Trial> trials(){
        Map<String,List<Spawn>> layouts=new LinkedHashMap<>();
        layouts.put("two_melee",List.of(new Spawn("zombie",0,6),new Spawn("zombie",0,-6)));
        layouts.put("two_archers",List.of(new Spawn("skeleton",-3,7),new Spawn("skeleton",3,7)));
        layouts.put("mixed_sides",List.of(new Spawn("zombie",-4,1),new Spawn("skeleton",3,7)));
        layouts.put("crossfire",List.of(new Spawn("skeleton",0,8),new Spawn("skeleton",7,0),new Spawn("zombie",-4,-1)));
        layouts.put("three_melee",List.of(new Spawn("zombie",0,6),new Spawn("zombie",-5,-3),new Spawn("zombie",5,-3)));
        layouts.put("passive_near",List.of(new Spawn("zombie",0,5),new Spawn("skeleton",4,7),new Spawn("zombie",0,1.8,false)));
        List<Trial> out=new ArrayList<>();
        for(int repeat=1;repeat<=2;repeat++)for(var entry:layouts.entrySet())for(boolean unified:repeat==1?new boolean[]{false,true}:new boolean[]{true,false})
            out.add(new Trial(entry.getKey(),repeat,unified,true,entry.getValue()));
        out.add(new Trial("single_control",0,true,true,List.of(new Spawn("zombie",0,4))));
        out.add(new Trial("no_attack_control",0,true,false,List.of(new Spawn("zombie",0,4),new Spawn("zombie",0,-4))));
        out.add(new Trial("passive_control",0,true,true,List.of(new Spawn("skeleton",0,3,false))));return List.copyOf(out);
    }
    private final List<Trial> trials=trials();
    private final List<Map<String,Object>> results=new ArrayList<>(),samples=new ArrayList<>(),attacks=new ArrayList<>();
    private volatile List<UUID> ids=List.of();
    private volatile Snapshot reply;
    private volatile boolean querying,closed;
    private volatile String error;
    private Map<UUID,MobEntity> retained=new LinkedHashMap<>(); // server thread only; replaced between cases
    private AutoCloseable attackProbe;
    private List<Map<String,Object>> probeEvents=List.of();
    private RangedArrowProbe arrows;
    private ClientArrowTimingProbe clock;
    private MixedThreatController controller;
    private Phase phase;
    private int index,enteredAge,waitAge;
    private long firstTick=-1,lastTick=-1,lastAttack=-1,quietSince=-1;
    private UUID pending;
    private float pendingHealth;
    private boolean confirmed;
    private double previousHealth=1000,damage;
    @Override public String name(){return "mixed_threats";}
    private Trial trial(){return trials.get(index);}
    private void enter(CreativeTestContext c,Phase next){phase=next;enteredAge=c.client.player.age;c.phase("MIXED THREATS "+(index+1)+"/"+trials.size()+" "+trial().layout()+" "+(trial().unified()?"unified":"focus")+" "+next);}
    @Override public void start(CreativeTestContext c){
        if(c.client.getServer()==null){c.complete(TestBatch.Outcome.ERROR,"SINGLEPLAYER_REQUIRED",Map.of());return;}
        c.event("mixed_threat_plan",Map.of("cases",trials.size(),"comparison","focus-one vs all currently aggressive enemies and their arrows","attack","full cooldown >=.99; distance <=3.25; ordinary attackEntity; no visibility gate; ranged nonlethal pull and follow jump","movement","GroundAgent player + real arrow trajectories; approximate melee pursuit/contact proxy; only ranged enemies are actively approached","scope","flat dry arena; zombies and skeletons; no new block placement or cover-camping; passive NoAI mobs excluded; server observations are read-only and not future simulation"));
        c.command("/tp @s 0.5 4.0 0.5 0 0");enter(c,Phase.ARRIVE);
    }
    private boolean chunks(MinecraftClient c){for(int x=-1;x<=0;x++)for(int z=-1;z<=0;z++)if(c.world.getChunkManager().getChunk(x,z,ChunkStatus.FULL,false)==null)return false;return true;}
    @Override public void tick(CreativeTestContext c){
        if(closed || c.done() || phase==Phase.DONE)return;
        if(error!=null){c.complete(TestBatch.Outcome.ERROR,"MIXED_OBSERVATION_ERROR",Map.of("error",error,"case",index+1));return;}
        if(c.phaseMillis()>30000){c.complete(TestBatch.Outcome.ERROR,"MIXED_PHASE_TIMEOUT",Map.of("case",index+1,"phase",phase.name()));return;}
        if(c.client.player.age-waitAge>=40){waitAge=c.client.player.age;c.event("mixed_wait",Map.of("case",index+1,"phase",phase.name(),"attacks",attacks.size(),"damage",damage));}
        switch(phase){
            case ARRIVE:
                if(!chunks(c.client) || Math.hypot(c.client.player.getX()-.5,c.client.player.getZ()-.5)>.1)return;
                c.command("/fill -12 3 -12 12 3 12 minecraft:stone");c.command("/time set midnight");c.command("/gamerule doDaylightCycle false");c.command("/gamerule doMobSpawning false");c.command("/gamerule naturalRegeneration false");c.command("/difficulty normal");c.command("/effect clear @s");c.command("/effect give @s minecraft:saturation 100000 0 true");c.command("/attribute @s minecraft:generic.max_health base set 1000");enter(c,Phase.FLOOR);return;
            case FLOOR:
                if(!chunks(c.client))return;
                for(int x=-12;x<=12;x++)for(int z=-12;z<=12;z++)if(c.client.world.getBlockState(new BlockPos(x,3,z)).getBlock()!=Blocks.STONE)return;
                c.command("/gamemode survival");setup(c);return;
            case SETUP:
                if(c.client.player.age-enteredAge<20 || c.client.player.inventory.getStack(1).getItem()!=Items.IRON_AXE)return;
                if(!querying)query(c);if(reply==null)return;Snapshot ready=take();
                if(ready.health()<999 || Math.abs(ready.py()-4)>.05 || Math.hypot(ready.px()-.5,ready.pz()-.5)>.05)return;
                for(int i=0;i<ready.enemies().size();i++){
                    var e=ready.enemies().get(i);Spawn spawn=trial().spawns().get(i);
                    if(c.client.world.getEntityById(e.entityId())==null || Math.abs(e.x()-.5-spawn.x())>.05 || Math.abs(e.z()-.5-spawn.z())>.05 || Math.abs(e.health()-20)>.05)return;
                }
                c.client.player.inventory.selectedSlot=1;c.client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(1));
                int caseNumber=index+1;
                controller=new MixedThreatController(c.client,trial().unified(),data->{Map<String,Object> row=new LinkedHashMap<>(data);row.put("case",caseNumber);c.event("mixed_movement",row);});
                enter(c,Phase.PREPARE);return;
            case PREPARE:
                if(c.client.player.age-enteredAge<35)return;release(c);enter(c,Phase.FIGHT);return;
            case FIGHT:fight(c);return;
            default:return;
        }
    }
    private void setup(CreativeTestContext c){
        stop();for(UUID id:ids)c.command("/kill "+id);c.command("/kill @e[type=minecraft:arrow]");c.command("/fill -12 4 -12 12 9 12 minecraft:air");
        List<UUID> next=new ArrayList<>();trial().spawns().forEach(s->next.add(UUID.randomUUID()));ids=List.copyOf(next);retained=new LinkedHashMap<>();
        samples.clear();attacks.clear();probeEvents=List.of();reply=null;querying=confirmed=false;error=null;pending=null;firstTick=lastTick=lastAttack=quietSince=-1;damage=0;previousHealth=1000;
        c.client.player.setVelocity(0,0,0);List<UUID> expected=ids;UUID player=c.client.player.getUuid();
        c.client.getServer().execute(()->{if(ids!=expected || closed)return;ServerPlayerEntity p=c.client.getServer().getPlayerManager().getPlayer(player);if(p!=null)p.setVelocity(0,0,0);});
        c.command("/tp @s 0.5 4.0 0.5 0 0");c.command("/clear @s");c.command("/effect give @s minecraft:instant_health 1 10 true");c.command("/replaceitem entity @s hotbar.1 minecraft:iron_axe");c.command("/replaceitem entity @s hotbar.2 minecraft:cobblestone 16");
        c.client.player.inventory.selectedSlot=1;c.client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(1));
        for(int i=0;i<ids.size();i++){
            Spawn spawn=trial().spawns().get(i);UUID id=ids.get(i);
            c.command("/summon minecraft:"+spawn.group()+" "+(.5+spawn.x())+" 4.0 "+(.5+spawn.z())+" {UUID:"+PacketCombatScenario.uuidNbt(id)+",NoAI:1b,Silent:1b,PersistenceRequired:1b,IsBaby:0b}");
            c.command("/data merge entity "+id+" {Health:20f,CanPickUpLoot:0b,ArmorItems:[{},{},{},{}],HandItems:"+(spawn.group().equals("skeleton")?"[{id:\"minecraft:bow\",Count:1b},{}]":"[{},{}]")+"}");
        }
        attackProbe=CriticalCombatScenario.beginObservation(player,ids,rows->probeEvents=rows);
        Set<UUID> observed=new LinkedHashSet<>();for(int i=0;i<ids.size();i++)if(trial().spawns().get(i).aggressive())observed.add(ids.get(i));
        arrows=new RangedArrowProbe(player,observed);int caseNumber=index+1;
        clock=new ClientArrowTimingProbe(c.client.world,observed,data->{Map<String,Object> row=new LinkedHashMap<>(data);row.put("case",caseNumber);c.event("mixed_arrow_timing",row);});
        c.event("mixed_setup",Map.of("case",index+1,"layout",trial().layout(),"unified",trial().unified(),"attack",trial().attack(),"ids",ids.stream().map(UUID::toString).toList(),"spawns",trial().spawns().stream().map(s->Map.of("group",s.group(),"x",.5+s.x(),"z",.5+s.z(),"aggressive",s.aggressive())).toList()));
        enter(c,Phase.SETUP);
    }
    private void release(CreativeTestContext c){
        List<UUID> expected=ids;List<Spawn> spawns=trial().spawns();UUID player=c.client.player.getUuid();
        c.client.getServer().execute(()->{if(closed || ids!=expected)return;ServerWorld w=c.client.getServer().getWorld(World.OVERWORLD);ServerPlayerEntity p=c.client.getServer().getPlayerManager().getPlayer(player);
            for(int i=0;i<expected.size();i++)if(spawns.get(i).aggressive()){
                Entity e=w.getEntity(expected.get(i));if(!(e instanceof MobEntity m) || p==null){error="release target missing";return;}m.setAiDisabled(false);m.setTarget(p);
            }
        });
    }
    private void query(CreativeTestContext c){
        querying=true;List<UUID> expected=ids;List<Spawn> spawns=trial().spawns();Map<UUID,MobEntity> references=retained;UUID player=c.client.player.getUuid();
        c.client.getServer().execute(()->{try{
            if(closed || ids!=expected)return;ServerWorld w=c.client.getServer().getWorld(World.OVERWORLD);ServerPlayerEntity p=c.client.getServer().getPlayerManager().getPlayer(player);
            if(p==null)throw new IllegalStateException("player missing");List<MixedThreatController.Enemy> out=new ArrayList<>();
            for(int i=0;i<expected.size();i++){
                UUID id=expected.get(i);Entity e=w.getEntity(id);MobEntity m;
                if(e instanceof MobEntity found){m=found;references.put(id,m);}
                else {m=references.get(id);if(m==null){querying=false;return;}if(m.getHealth()>0)throw new IllegalStateException("living target removed without observed death "+id);}
                out.add(new MixedThreatController.Enemy(id,m.getEntityId(),spawns.get(i).group(),m.getX(),m.getY(),m.getZ(),m.getHealth(),m.getTarget()==p && !m.isAiDisabled()));
            }
            Snapshot value=new Snapshot(w.getTime(),p.getX(),p.getY(),p.getZ(),p.getHealth(),p.getAttackCooldownProgress(.5f),p.getMainHandStack().getItem()==Items.IRON_AXE,List.copyOf(out));
            if(!closed && ids==expected)reply=value;
        }catch(Exception e){if(!closed && ids==expected)error=e.toString();}});
    }
    private Snapshot take(){Snapshot s=reply;reply=null;querying=false;return s;}
    private void fight(CreativeTestContext c){
        if(!querying)query(c);if(reply==null)return;Snapshot s=take();if(s.tick()<=lastTick)return;lastTick=s.tick();
        if(!confirmed){
            for(int i=0;i<s.enemies().size();i++)if(trial().spawns().get(i).aggressive() && !s.enemies().get(i).attacking() && s.enemies().get(i).health()>0)return;
            confirmed=true;firstTick=s.tick();
        }
        controller.observe(s.tick(),s.enemies(),trial().attack());damage+=Math.max(0,previousHealth-s.health());previousHealth=s.health();
        List<MixedThreatController.Enemy> active=controller.active();
        samples.add(Map.of("tick",s.tick(),"player",List.of(s.px(),s.py(),s.pz()),"health",s.health(),"cooldown",s.cooldown(),"active",active.stream().map(e->e.id().toString()).toList(),"enemies",s.enemies().stream().map(e->Map.of("id",e.id().toString(),"group",e.group(),"health",e.health(),"attacking",e.attacking(),"position",List.of(e.x(),e.y(),e.z()))).toList()));
        if(active.isEmpty()){if(quietSince<0)quietSince=s.tick();}else quietSince=-1;
        if(quietSince>=0 && s.tick()-quietSince>=20 || s.tick()-firstTick>=(trial().attack()?400:120)){finish(c,s);return;}
        if(pending!=null){
            var target=s.enemies().stream().filter(e->e.id().equals(pending)).findFirst().orElseThrow();
            if(s.tick()>lastAttack && (target.health()<pendingHealth || s.cooldown()<.99))pending=null;
            else if(s.tick()-lastAttack>20){c.complete(TestBatch.Outcome.ERROR,"MIXED_ATTACK_ACK_TIMEOUT",Map.of("case",index+1));return;}
        }
        if(!trial().attack() || pending!=null || !s.axe() || s.cooldown()<.99)return;
        var target=controller.attackTarget();if(target==null)return;
        Entity entity=c.client.world.getEntityById(target.entityId());if(entity==null)return;
        double dx=target.x()-s.px(),dz=target.z()-s.pz(),horizontal=Math.hypot(dx,dz);boolean pull=MixedThreatController.ranged(target) && target.health()>9 && horizontal>.8;
        float yaw=(float)Math.toDegrees(Math.atan2(-dx,dz))+(pull?180:0);c.client.player.yaw=yaw;c.client.player.pitch=0;
        c.client.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(yaw,0,c.client.player.isOnGround()));
        c.client.player.setSprinting(pull);c.client.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(c.client.player,pull?ClientCommandC2SPacket.Mode.START_SPRINTING:ClientCommandC2SPacket.Mode.STOP_SPRINTING));
        c.client.interactionManager.attackEntity(c.client.player,entity);c.client.player.swingHand(Hand.MAIN_HAND);
        c.client.player.setSprinting(false);c.client.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(c.client.player,ClientCommandC2SPacket.Mode.STOP_SPRINTING));
        controller.attackSent(target,s.tick());pending=target.id();pendingHealth=target.health();lastAttack=s.tick();
        Map<String,Object> row=Map.of("case",index+1,"tick",s.tick(),"target",target.id().toString(),"group",target.group(),"distance",Math.sqrt(dx*dx+dz*dz+sq(target.y()-s.py())),"cooldown",s.cooldown(),"pull",pull,"activeThreats",active.size(),"healthBefore",target.health(),"visibilityGate",false);
        attacks.add(row);c.event("mixed_attack",row);
    }
    private void finish(CreativeTestContext c,Snapshot s){
        Map<String,Object> movement=controller.summary(),timing=clock.summary();List<Map<String,Object>> shots=arrows.snapshot();stop();
        Set<UUID> passive=new LinkedHashSet<>();for(int i=0;i<ids.size();i++)if(!trial().spawns().get(i).aggressive())passive.add(ids.get(i));
        long passiveAttacks=attacks.stream().filter(a->passive.contains(UUID.fromString((String)a.get("target")))).count();
        long passiveProbeHits=probeEvents.stream().filter(e->"ATTACK_HEAD".equals(e.get("signal")) && passive.contains(UUID.fromString((String)e.get("target")))).count();
        long hostileCount=trial().spawns().stream().filter(Spawn::aggressive).count(),killed=s.enemies().stream().filter(e->!passive.contains(e.id()) && e.health()<=0).count();
        Map<String,Object> row=new LinkedHashMap<>();row.put("case",index+1);row.put("layout",trial().layout());row.put("repeat",trial().repeat());row.put("unified",trial().unified());row.put("attackEnabled",trial().attack());row.put("damage",damage);row.put("killed",killed);row.put("hostileCount",hostileCount);row.put("allKilled",killed==hostileCount);row.put("activeRemaining",s.enemies().stream().filter(e->e.attacking() && e.health()>0).count());row.put("ticks",s.tick()-firstTick);row.put("passiveAttacks",passiveAttacks);row.put("passiveProbeHits",passiveProbeHits);row.put("attacks",List.copyOf(attacks));row.put("samples",List.copyOf(samples));row.put("movement",movement);row.put("arrowShots",shots);row.put("nativeArrowTiming",timing);row.put("probeEvents",probeEvents);
        results.add(row);c.event("mixed_case_result",row);index++;
        if(index<trials.size()){setup(c);return;}
        phase=Phase.DONE;for(UUID id:ids)c.command("/kill "+id);c.command("/kill @e[type=minecraft:arrow]");c.command("/gamemode creative");
        for(String layout:List.of("two_melee","two_archers","mixed_sides","crossfire","three_melee","passive_near"))for(boolean unified:List.of(false,true)){
            var rows=results.stream().filter(r->r.get("layout").equals(layout) && r.get("unified").equals(unified)).toList();
            c.event("mixed_summary",Map.of("layout",layout,"unified",unified,"runs",rows.size(),"damage",rows.stream().mapToDouble(r->((Number)r.get("damage")).doubleValue()).sum(),"kills",rows.stream().mapToLong(r->((Number)r.get("killed")).longValue()).sum(),"meanTicks",rows.stream().mapToDouble(r->((Number)r.get("ticks")).doubleValue()).average().orElse(0)));
        }
        boolean ignored=results.stream().allMatch(r->((Number)r.get("passiveAttacks")).longValue()==0 && ((Number)r.get("passiveProbeHits")).longValue()==0);
        boolean multiple=results.stream().filter(r->r.get("unified").equals(true)).anyMatch(r->((Number)((Map<?,?>)r.get("movement")).get("maxActiveThreats")).intValue()>=3);
        boolean controls=results.stream().anyMatch(r->r.get("layout").equals("no_attack_control") && ((List<?>)r.get("attacks")).isEmpty() && ((Number)r.get("damage")).doubleValue()>0)
                && results.stream().anyMatch(r->r.get("layout").equals("single_control") && r.get("allKilled").equals(true));
        boolean nativeTicks=results.stream().anyMatch(r->((Number)((Map<?,?>)r.get("nativeArrowTiming")).get("tickPairs")).longValue()>0);
        boolean attackHooks=results.stream().allMatch(r->{List<?> sent=(List<?>)r.get("attacks");List<?> probe=(List<?>)r.get("probeEvents");return probe.stream().filter(p->"ATTACK_HEAD".equals(((Map<?,?>)p).get("signal"))).count()==sent.size() && probe.stream().filter(p->"ATTACK_RETURN".equals(((Map<?,?>)p).get("signal"))).count()==sent.size();});
        boolean multiShooters=results.stream().filter(r->r.get("unified").equals(true)).anyMatch(r->((List<?>)((Map<?,?>)((Map<?,?>)r.get("movement")).get("prediction")).get("seenOwners")).size()>=2);
        boolean meleePrediction=results.stream().filter(r->r.get("unified").equals(true)).anyMatch(r->((Number)((Map<?,?>)((Map<?,?>)r.get("movement")).get("prediction")).get("maxMelee")).intValue()>=2);
        boolean measured=ignored&&multiple&&controls&&nativeTicks&&attackHooks&&multiShooters&&meleePrediction;
        c.complete(measured?TestBatch.Outcome.PASS:TestBatch.Outcome.ERROR,measured?"MIXED_MEASUREMENT_COMPLETE":"MIXED_MEASUREMENT_CONTROLS_FAILED",Map.of("cases",results.size(),"passiveIgnored",ignored,"multipleThreats",multiple,"controls",controls,"nativeArrowTicks",nativeTicks,"attackHooks",attackHooks,"multiShooters",multiShooters,"meleePrediction",meleePrediction,"meaning","measurement PASS is not zero damage or superiority; inspect per-layout summaries"));
    }
    private static double sq(double v){return v*v;}
    private void stop(){
        if(controller!=null){controller.close();controller=null;}
        if(attackProbe!=null){try{attackProbe.close();}catch(Exception e){error=e.toString();}attackProbe=null;}
        if(arrows!=null){arrows.close();arrows=null;}if(clock!=null){clock.close();clock=null;}
    }
    @Override public void close(CreativeTestContext c){closed=true;stop();}
}
