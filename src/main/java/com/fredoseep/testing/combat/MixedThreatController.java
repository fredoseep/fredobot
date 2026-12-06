package com.fredoseep.testing.combat;

import com.fredoseep.mixin.MotionClientAccess;
import com.fredoseep.combat.MobPrediction;
import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.motion.sim.FusionWorld;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Multi-enemy test controller. Client input only; all active threats influence a shared rollout.
 * It never requires attack line of sight and does not implement cover-camping tactics. */
public final class MixedThreatController implements AutoCloseable {
    public record Enemy(UUID id,int entityId,String group,double x,double y,double z,float health,boolean attacking){}
    private final MinecraftClient client;
    private final ClientPlayerEntity player;
    private final Input saved;
    private final boolean autoJump,unified,navigation;
    private final Consumer<Map<String,Object>> log;
    private final Set<UUID> knownOwners=new LinkedHashSet<>();
    private final Map<UUID,Enemy> previous=new LinkedHashMap<>();
    private final ArrowEvasionExperiment predictor=new ArrowEvasionExperiment(Set.of());
    private ContactFollowServo servo=new ContactFollowServo(true);
    private ContactJumpFollow jump=new ContactJumpFollow(ContactJumpFollow.Mode.IMMEDIATE);
    private final OwnedInput input=new OwnedInput();
    private final ArrowBlockGuard guard;
    private Enemy focus;
    private long observedTick=-1;
    private int validUntil=-1,switches,maxThreats,lastInputAge=-1,lastGuardRevision=-1;
    private boolean enabled,closed;
    private List<Enemy> active=List.of();
    private Set<UUID> loggedActive=Set.of();
    public MixedThreatController(MinecraftClient client,boolean unified,Consumer<Map<String,Object>> log){this(client,unified,log,false);}
    public MixedThreatController(MinecraftClient client,boolean unified,Consumer<Map<String,Object>> log,boolean navigation){
        this.client=client;this.player=client.player;this.unified=unified;this.navigation=navigation;this.log=log;saved=player.input;autoJump=client.options.autoJump;
        if(navigation)predictor.navigationBounds();
        guard=unified?new ArrowBlockGuard(client.world,null):null;
        player.input=input;client.options.autoJump=false;
    }
    public static boolean ranged(Enemy e){return e.group().equals("skeleton");}
    public UUID focusId(){return focus==null?null:focus.id();}
    public List<Enemy> active(){return active;}
    public void observe(long tick,List<Enemy> enemies,boolean enabled){
        if(closed || tick<=observedTick)return;
        active=enemies.stream().filter(e->e.attacking() && e.health()>0).toList();maxThreats=Math.max(maxThreats,active.size());this.enabled=enabled;
        Enemy next;
        if(!unified && focus!=null && active.stream().anyMatch(e->e.id().equals(focus.id())))next=active.stream().filter(e->e.id().equals(focus.id())).findFirst().orElse(null);
        else next=active.stream().min(Comparator.comparingDouble((Enemy e)->priority(e,player.getX(),player.getZ()))).orElse(null);
        if(unified && focus!=null && next!=null){
            Enemy incumbent=active.stream().filter(e->e.id().equals(focus.id())).findFirst().orElse(null);
            if(incumbent!=null && priority(next,player.getX(),player.getZ())+.75>=priority(incumbent,player.getX(),player.getZ()))next=incumbent;
        }
        if(next!=null && (focus==null || !next.id().equals(focus.id()))){
            if(focus!=null)switches++;servo=new ContactFollowServo(true);jump=new ContactJumpFollow(ContactJumpFollow.Mode.IMMEDIATE);
            log.accept(Map.of("kind","focus_changed","tick",tick,"target",next.id().toString(),"group",next.group(),"activeThreats",active.size()));
        }
        focus=next;
        List<Enemy> considered=unified?active:focus==null?List.of():List.of(focus);
        considered.forEach(e->knownOwners.add(e.id()));
        List<ArrowEvasionExperiment.Melee> melee=new ArrayList<>();
        for(Enemy e:considered)if(!ranged(e)){
            Enemy old=previous.get(e.id());double vx=0,vz=0;
            if(old!=null && observedTick>=0){vx=(e.x()-old.x())/(tick-observedTick);vz=(e.z()-old.z())/(tick-observedTick);double speed=Math.hypot(vx,vz);if(speed>.6){vx*=.6/speed;vz*=.6/speed;}}
            melee.add(new ArrowEvasionExperiment.Melee(e.id(),e.x(),e.y(),e.z(),vx,vz));
        }
        // Retain owners of already-fired arrows even when that mob dies or changes target.
        Set<UUID> activeIds=new LinkedHashSet<>();active.forEach(e->activeIds.add(e.id()));
        if(!activeIds.equals(loggedActive)){
            log.accept(Map.of("kind","threat_set","tick",tick,"unified",unified,"active",activeIds.stream().map(UUID::toString).toList(),"considered",considered.stream().map(e->e.id().toString()).toList()));
            loggedActive=Set.copyOf(activeIds);
        }
        if(navigation){
            List<MobPrediction.Enemy> bows=new ArrayList<>();
            for(Enemy e:considered)if(ranged(e)){
                var entity=client.world.getEntityById(e.entityId());
                if(entity instanceof MobEntity mob && mob.isUsingItem() && mob.getItemUseTime()>=14){
                    var box=entity.getBoundingBox();var v=entity.getVelocity();
                    bows.add(new MobPrediction.Enemy(e.id(),MobPrediction.Kind.ARCHER,entity.getX(),entity.getY(),entity.getZ(),v.x,v.z,box.maxX-box.minX,box.maxY-box.minY,.12,Math.max(0,20-mob.getItemUseTime()),true));
                }
            }
            predictor.setBowThreats(bows);
        }
        predictor.setThreats(knownOwners,melee);previous.clear();enemies.forEach(e->previous.put(e.id(),e));observedTick=tick;validUntil=player.age+4;
        if(focus!=null){servo.observe(tick,player.age,focus.x(),focus.z());jump.observe(tick,focus.health(),focus.y()-player.getY(),Math.hypot(focus.x()-player.getX(),focus.z()-player.getZ()));}
    }
    private static double priority(Enemy e,double x,double z){
        double d=Math.hypot(e.x()-x,e.z()-z);
        return !ranged(e) && d<3.5?d-20:ranged(e)?d:d+10;
    }
    public Enemy attackTarget(){
        List<Enemy> choices=unified?active:focus==null?List.of():List.of(focus);
        return choices.stream().filter(e->distance(e)<=3.25).min(Comparator.comparingDouble(e->{
            double d=distance(e);return !ranged(e) && d<2.4?d-30:e.health()<=9?d-20:focus!=null && e.id().equals(focus.id())?d-5:d;
        })).orElse(null);
    }
    private double distance(Enemy e){return Math.sqrt(sq(e.x()-player.getX())+sq(e.y()-player.getY())+sq(e.z()-player.getZ()));}
    public void attackSent(Enemy enemy,long tick){
        if(focus!=null && focus.id().equals(enemy.id())){servo.attackSent(tick);if(ranged(enemy))jump.attackSent(tick,player.age,enemy.health());}
    }
    private void preparePrediction(){
        if(guard==null)return;
        if(lastGuardRevision!=guard.terrainRevision()){predictor.invalidateTerrain();lastGuardRevision=guard.terrainRevision();}
        // Player movement uses the local collision shape; ballistics ignore unconfirmed
        // cover until the server ACK. Keep these two views separate.
        FusionWorld.in(client.world,guard.unconfirmedBlocks(),()->{ProjectileFusion.invalidateTerrain();ProjectileFusion.tracks(client);return null;});
    }
    private final class OwnedInput extends Input {
        @Override public void tick(boolean slow){
            if(player.age==lastInputAge)return;lastInputAge=player.age;
            movementForward=movementSideways=0;pressingForward=pressingBack=pressingLeft=pressingRight=jumping=sneaking=false;
            player.setSprinting(false);client.options.keySprint.setPressed(false);((MotionClientAccess)(Object)player).fredobot$setSprintWindow(0);
            if(closed || !enabled || player.age>validUntil )return;
            double tx=focus!=null && ranged(focus)?focus.x():player.getX(),tz=focus!=null && ranged(focus)?focus.z():player.getZ();
            ContactFollowServo.Command base=focus!=null && ranged(focus)?servo.command(player.age,player.getX(),player.getZ(),player.getVelocity().x,player.getVelocity().z,player.isOnGround()):new ContactFollowServo.Command(0,0);
            predictor.observePursuit(base.x(),base.z());
            ArrowEvasionExperiment.Control control;
            try{
                preparePrediction();control=predictor.update(client,tx,tz,log);
                if(control==null)control=new ArrowEvasionExperiment.Control(base.x(),base.z(),focus!=null && jump.input(player.age,player.isOnGround(),true,true));
                if(guard!=null){
                    int before=guard.terrainRevision();guard.update(client,ArrowEvasionExperiment.movementPath(client,control),log);
                    if(guard.terrainRevision()!=before){
                        preparePrediction();var revised=predictor.update(client,tx,tz,log);
                        if(revised!=null)control=revised;
                        // A changed block may obstruct even an otherwise threat-free pursuit.
                        ArrowEvasionExperiment.movementPath(client,control);
                    }
                }
            }catch(IllegalArgumentException invalid){log.accept(Map.of("kind","COMBAT_MOVEMENT_REJECTED","age",player.age,"reason",invalid.toString()));return;}
            double dx=control.x(),dz=control.z(),yaw=Math.toRadians(player.yaw);
            movementForward=(float)(-dx*Math.sin(yaw)+dz*Math.cos(yaw));movementSideways=(float)(dx*Math.cos(yaw)+dz*Math.sin(yaw));
            pressingForward=movementForward>.01;pressingBack=movementForward<-.01;pressingLeft=movementSideways>.01;pressingRight=movementSideways<-.01;
            jumping=control.jump();
            if(slow){movementForward*=.3f;movementSideways*=.3f;}
        }
    }
    private static double sq(double v){return v*v;}
    public Map<String,Object> summary(){return Map.of("unified",unified,"focusSwitches",switches,"maxActiveThreats",maxThreats,"knownOwners",knownOwners.stream().map(UUID::toString).toList(),"prediction",predictor.summary(),"guard",guard==null?Map.of():guard.summary());}
    @Override public void close(){if(closed)return;closed=true;if(guard!=null)guard.close();if(player.input==input)player.input=saved;client.options.autoJump=autoJump;}
}
