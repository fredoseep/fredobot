package com.fredoseep.testing.combat;

import com.fredoseep.combat.DynamicBlockPlacement;
import com.fredoseep.combat.GhastFireballReturn;
import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.motion.sim.FusionWorld;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Actual projectile only. Shared Fusion risk, dynamic supports and server placement acknowledgements.
 * Ghast fireballs are reflected by GhastFireballReturn, never blocked here.
 */
public final class ArrowBlockGuard implements AutoCloseable {
    private record Choice(ProjectileFusion.Track track,List<BlockPos> placements,double intercept,double hit){}
    private static ArrowBlockGuard active;
    private final GhastFireballReturn returnFireball=new GhastFireballReturn();
    private final World world;
    private final UUID shooter;
    private BlockPos pending,base;
    private Choice choice;
    private int index,requestAge,requestVersion,receiptVersion,requests,confirmed,receipts,lastAge=-1,waitAge;
    private boolean receiptSolid,closed,intercepted,movingBypass;
    private double forwardX,forwardZ;
    private int bypassAge,corner;
    private List<Vec3d> corners=List.of();
    private String failure="NONE",phase="WAIT_PROJECTILE";
    private final Map<String,Integer> rejected=new LinkedHashMap<>();
    public ArrowBlockGuard(World world,UUID shooter){this.world=world;this.shooter=shooter;active=this;}
    public void observeEnemy(Entity enemy){} // Retained API; speculative shooter aim no longer places blocks.
    public boolean bypassing(){return movingBypass;}
    public static void blockUpdate(World world,BlockPos pos,BlockState state){
        ArrowBlockGuard g=active;
        if(g==null || g.closed || g.world!=world || g.pending==null || !g.pending.equals(pos))return;
        g.receiptVersion++;g.receipts++;g.receiptSolid=state.getBlock()==Blocks.COBBLESTONE;
    }
    public ArrowEvasionExperiment.Control update(MinecraftClient c,double tx,double tz,Consumer<Map<String,Object>> log){
        if(closed || c.world!=world || c.player==null)return null;
        if(lastAge==c.player.age)return pending==null?null:held();lastAge=c.player.age;
        try{returnFireball.update(c,log);return step(c,log);}catch(RuntimeException e){cancel(c,log,"EXCEPTION "+e);return null;}
    }
    private ArrowEvasionExperiment.Control step(MinecraftClient c,Consumer<Map<String,Object>> log){
        if(pending!=null){
            if(receiptVersion>requestVersion){
                if(!receiptSolid || c.world.getBlockState(pending).getBlock()!=Blocks.COBBLESTONE){cancel(c,log,"SERVER_REJECTED_OR_REVERTED");return null;}
                confirmed++;event(log,"PLACEMENT_CONFIRMED",Map.of("position",pos(pending),"ackDelay",c.player.age-requestAge));pending=null;index++;
                if(index>=choice.placements().size()){phase="WAIT_HIT";waitAge=c.player.age;beginBypass(c,log);return bypass(c,log);}
            }else if(c.player.age-requestAge>=8){cancel(c,log,"SERVER_ACK_TIMEOUT");return null;}
            else return held();
        }
        if(phase.equals("WAIT_HIT")){
            Entity p=choice.track().entity();
            if(!ProjectileFusion.flying(p)){
                Vec3d at=new Vec3d(p.getX(),p.getY(),p.getZ());
                boolean near=choice.placements().stream().anyMatch(b->DynamicBlockPlacement.box(b).expand(.2).contains(at));
                if(near){intercepted=true;event(log,"NATIVE_PROJECTILE_STOPPED_AT_COVER",Map.of("projectile",p.getUuid().toString(),"position",List.of(at.x,at.y,at.z)));}
                choice=null;phase="WAIT_PROJECTILE";
            }else if(c.player.age-waitAge>20){choice=null;phase="WAIT_PROJECTILE";}
            // Keep moving around the placed volume while tracking the native collision.
            return movingBypass?bypass(c,log):null;
        }
        if(movingBypass)return bypass(c,log);
        List<Box> path=ProjectileFusion.playerPath(c);
        if(choice!=null){
            ProjectileFusion.Track fresh=ProjectileFusion.tracks(c).stream().filter(t->t.entity()==choice.track().entity()).findFirst().orElse(null);
            if(fresh==null || !Double.isFinite(ProjectileFusion.hit(fresh,path))){choice=null;phase="WAIT_PROJECTILE";beginBypass(c,log);return movingBypass?bypass(c,log):null;}
            double arrival=intercept(fresh,choice.placements().get(choice.placements().size()-1));
            if(arrival<1.25){cancel(c,log,"INTERCEPTION_DEADLINE_PASSED");return null;}
        }else{
            choice=choose(c,path);
            if(choice==null)return null;
            index=0;phase="PLACING";
            Vec3d v=choice.track().entity().getVelocity();double length=Math.hypot(v.x,v.z);
            forwardX=length<1e-6?0:-v.x/length;forwardZ=length<1e-6?1:-v.z/length;
            event(log,"INTERCEPTION_PLANNED",Map.of("projectile",choice.track().entity().getUuid().toString(),"type",choice.track().entity().getType().toString(),"interceptTick",choice.intercept(),"playerHitTick",choice.hit(),"placements",choice.placements().stream().map(ArrowBlockGuard::pos).toList()));
        }
        BlockPos destination=choice.placements().get(index);
        if(!place(c,destination,log)){cancel(c,log,"NO_VALID_SUPPORT_OR_REACH");return null;}
        return held();
    }
    private Choice choose(MinecraftClient c,List<Box> player){
        int slot=material(c);if(slot<0)return null;
        int available=c.player.inventory.getStack(slot).getCount();List<Choice> choices=new ArrayList<>();
        for(ProjectileFusion.Track track:ProjectileFusion.tracks(c)){
            if(track.entity() instanceof FireballEntity)continue; // Reflect, never build for ghast fireballs.
            double hit=ProjectileFusion.hit(track,player);if(!Double.isFinite(hit))continue;
            LinkedHashSet<BlockPos> candidates=new LinkedHashSet<>();
            for(var s:track.segments()){
                if(s.tick()>hit)break;
                int samples=Math.max(1,(int)Math.ceil(Math.sqrt(s.from().squaredDistanceTo(s.to()))*4));
                for(int n=0;n<=samples;n++){
                    double f=(double)n/samples;Vec3d p=s.from().add(s.to().subtract(s.from()).multiply(f));
                    BlockPos b=new BlockPos(p.x,p.y,p.z);
                    if(c.player.getCameraPosVec(1).squaredDistanceTo(Vec3d.ofCenter(b))<=25)candidates.add(b);
                }
            }
            for(BlockPos destination:candidates){
                if(!DynamicBlockPlacement.free(c,destination))continue;
                double intercept=intercept(track,destination);
                if(intercept<1.25 || intercept>=hit)continue;
                Vec3d impact=impact(track,destination);
                if(impact==null)continue;
                boolean unsafe=false;
                for(int t=0;t<Math.min(player.size(),(int)Math.ceil(intercept)+3);t++)
                    if(ProjectileFusion.splashDanger(track,impact,player.get(t))){unsafe=true;break;}
                if(unsafe){reject("SPLASH_TOO_CLOSE");continue;}
                if(DynamicBlockPlacement.face(c,destination)!=null){choices.add(new Choice(track,List.of(destination),intercept,hit));continue;}
                if(available<2 || intercept<3.5)continue;
                for(Direction direction:Direction.values()){
                    BlockPos support=destination.offset(direction);
                    if(!DynamicBlockPlacement.free(c,support) || DynamicBlockPlacement.face(c,support)==null)continue;
                    boolean usable=FusionWorld.in(c.world,Map.of(support,Blocks.COBBLESTONE.getDefaultState()),()->DynamicBlockPlacement.face(c,destination)!=null);
                    if(usable){choices.add(new Choice(track,List.of(support,destination),intercept,hit));break;}
                }
            }
        }
        // Urgent player impact first, then earliest feasible intercept and fewer blocks.
        return choices.stream().min(Comparator.comparingDouble(Choice::hit).thenComparingDouble(Choice::intercept).thenComparingInt(p->p.placements().size())).orElse(null);
    }
    private static double intercept(ProjectileFusion.Track track,BlockPos pos){
        double time=Double.POSITIVE_INFINITY;
        for(var s:track.segments()){
            double f=ProjectileFusion.intersection(s.from(),s.to(),DynamicBlockPlacement.box(pos));
            if(Double.isFinite(f))time=Math.min(time,s.tick()+f*s.endFraction());
        }
        return time;
    }
    private static Vec3d impact(ProjectileFusion.Track track,BlockPos pos){
        for(var s:track.segments()){
            double f=ProjectileFusion.intersection(s.from(),s.to(),DynamicBlockPlacement.box(pos));
            if(Double.isFinite(f))return s.from().add(s.to().subtract(s.from()).multiply(f));
        }
        return null;
    }
    private static int material(MinecraftClient c){for(int s=0;s<9;s++)if(c.player.inventory.getStack(s).getItem()==Items.COBBLESTONE && c.player.inventory.getStack(s).getCount()>0)return s;return -1;}
    private boolean place(MinecraftClient c,BlockPos destination,Consumer<Map<String,Object>> log){
        if(!DynamicBlockPlacement.free(c,destination))return false;
        var hit=DynamicBlockPlacement.face(c,destination);int material=material(c);if(hit==null || material<0)return false;
        boolean sneaking=c.player.isSneaking();
        int old=c.player.inventory.selectedSlot;float yaw=c.player.yaw,pitch=c.player.pitch;Vec3d point=hit.getPos(),eye=c.player.getCameraPosVec(1);
        double dx=point.x-eye.x,dz=point.z-eye.z,dy=point.y-eye.y;
        float aimYaw=(float)Math.toDegrees(Math.atan2(-dx,dz)),aimPitch=(float)-Math.toDegrees(Math.atan2(dy,Math.hypot(dx,dz)));
        pending=destination;requestAge=c.player.age;requestVersion=receiptVersion;requests++;base=destination;
        try{
            if(!sneaking){c.player.setSneaking(true);c.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(c.player,ClientCommandC2SPacket.Mode.PRESS_SHIFT_KEY));}
            c.player.inventory.selectedSlot=material;c.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(material));
            c.player.yaw=aimYaw;c.player.pitch=aimPitch;c.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(aimYaw,aimPitch,c.player.isOnGround()));
            var result=c.interactionManager.interactBlock(c.player,c.world,Hand.MAIN_HAND,hit);
            event(log,"PLACEMENT_SENT",Map.of("position",pos(destination),"support",pos(hit.getBlockPos()),"face",hit.getSide().name(),"result",String.valueOf(result),"request",requests));
        }finally{
            if(!sneaking){c.player.setSneaking(false);c.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(c.player,ClientCommandC2SPacket.Mode.RELEASE_SHIFT_KEY));}
            c.player.inventory.selectedSlot=old;c.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(old));c.player.yaw=yaw;c.player.pitch=pitch;
            c.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(yaw,pitch,c.player.isOnGround()));
        }
        return true;
    }
    private void beginBypass(MinecraftClient c,Consumer<Map<String,Object>> log){
        double tx=c.player.getX()+forwardX*8,tz=c.player.getZ()+forwardZ*8;
        if(base==null || c.world.getBlockState(base).getBlock()!=Blocks.COBBLESTONE){movingBypass=false;return;}
        double sideX=-forwardZ,sideZ=forwardX;List<Vec3d> best=null;double bestScore=Double.POSITIVE_INFINITY;
        for(int sign:new int[]{-1,1}){
            Vec3d first=new Vec3d(base.getX()+.5+sideX*sign*1.1-forwardX*1.05,c.player.getY(),base.getZ()+.5+sideZ*sign*1.1-forwardZ*1.05);
            Vec3d second=new Vec3d(base.getX()+.5+sideX*sign*1.1+forwardX*1.05,c.player.getY(),base.getZ()+.5+sideZ*sign*1.1+forwardZ*1.05);
            if(!clearWalk(c,new Vec3d(c.player.getX(),c.player.getY(),c.player.getZ()),first) || !clearWalk(c,first,second))continue;
            double score=Math.hypot(first.x-c.player.getX(),first.z-c.player.getZ())+Math.hypot(second.x-tx,second.z-tz);
            if(score<bestScore){bestScore=score;best=List.of(first,second);}
        }
        if(best==null){movingBypass=false;failure="NO_CLEAR_BYPASS";event(log,"BYPASS_FAILED",Map.of("base",pos(base)));return;}
        corners=best;corner=0;bypassAge=c.player.age;movingBypass=true;event(log,"BYPASS_STARTED",Map.of("waypoints",corners.stream().map(p->List.of(p.x,p.y,p.z)).toList()));
    }
    private ArrowEvasionExperiment.Control bypass(MinecraftClient c,Consumer<Map<String,Object>> log){
        if(c.player.age-bypassAge>50){movingBypass=false;failure="BYPASS_TIMEOUT";event(log,"BYPASS_FAILED",Map.of("reason",failure));return null;}
        if(corner>=corners.size()){movingBypass=false;event(log,"CHASE_RESUMED",Map.of());return null;}
        Vec3d point=corners.get(corner);double dx=point.x-c.player.getX(),dz=point.z-c.player.getZ(),d=Math.hypot(dx,dz);
        if(d<.18){corner++;return held();}
        return new ArrowEvasionExperiment.Control(dx/d*Math.min(1,d/.35),dz/d*Math.min(1,d/.35),false);
    }
    private static boolean clearWalk(MinecraftClient c,Vec3d from,Vec3d to){
        int steps=Math.max(1,(int)Math.ceil(Math.hypot(to.x-from.x,to.z-from.z)/.1));
        for(int n=0;n<=steps;n++){
            double t=(double)n/steps,x=from.x+(to.x-from.x)*t,z=from.z+(to.z-from.z)*t;
            for(int bx=(int)Math.floor(x-.31);bx<=(int)Math.floor(x+.31);bx++)for(int bz=(int)Math.floor(z-.31);bz<=(int)Math.floor(z+.31);bz++)for(int by=(int)Math.floor(from.y);by<Math.ceil(from.y+1.8);by++)
                if(c.world.getBlockState(new BlockPos(bx,by,bz)).getBlock()!=Blocks.AIR)return false;
        }
        return true;
    }
    private void reject(String reason){rejected.merge(reason,1,Integer::sum);}
    private void cancel(MinecraftClient c,Consumer<Map<String,Object>> log,String reason){failure=reason;event(log,"GUARD_FAILED",Map.of("reason",reason,"phase",phase));pending=null;choice=null;phase="WAIT_PROJECTILE";if(base!=null && c.world.getBlockState(base).getBlock()==Blocks.COBBLESTONE)beginBypass(c,log);}
    private static ArrowEvasionExperiment.Control held(){return new ArrowEvasionExperiment.Control(0,0,false);}
    private static List<Integer> pos(BlockPos p){return List.of(p.getX(),p.getY(),p.getZ());}
    private static void event(Consumer<Map<String,Object>> log,String kind,Map<String,Object> data){Map<String,Object> row=new LinkedHashMap<>(data);row.put("kind",kind);log.accept(row);}
    public Map<String,Object> summary(){return Map.of("phase",phase,"requests",requests,"confirmed",confirmed,"serverReceipts",receipts,"nativeIntercept",intercepted,"failure",failure,"base",base==null?List.of():pos(base),"rejected",Map.copyOf(rejected));}
    @Override public void close(){closed=true;if(active==this)active=null;}
}
