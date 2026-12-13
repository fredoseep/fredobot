package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.CombatReactiveDodge;
import com.fredoseep.motion.sim.FusionWorld;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.ToDoubleBiFunction;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShapeContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;

/** Emergency cover for the live test. Read the frozen shot; place only through normal interaction. */
final class LiveArrowCover {
    private static final int HORIZON=8;
    private static final double HIT_MARGIN=(double).3F, MIN_GAP=.15;
    record Plan(List<BlockPos> blocks,BlockPos intercept,double blockTick,double bodyTick){}
    record Placement(List<BlockPos> sent,String result){}
    private record Segment(int tick,Vec3d from,Vec3d to,double end){}

    private LiveArrowCover(){}

    static int material(MinecraftClient c){
        for(int i=0;i<9;i++)
            if(c.player.inventory.getStack(i).getItem()==Items.COBBLESTONE
                    && !c.player.inventory.getStack(i).isEmpty())return i;
        return -1;
    }

    static Plan plan(MinecraftClient c,CombatReactiveDodge.Shot shot,Box serverBox,Vec3d movement){
        int slot=material(c);
        if(slot<0 || c.interactionManager==null)return null;
        var p=c.player;
        double yaw=Math.toRadians(p.yaw),sin=Math.sin(yaw),cos=Math.cos(yaw);
        double speed=p.getMovementSpeed()/Math.max(1,movement.length());
        Vec3d accel=new Vec3d((movement.x*cos-movement.z*sin)*speed,0,(movement.z*cos+movement.x*sin)*speed);
        var boxes=bodyForecast(p.getBoundingBox(),serverBox,p.getVelocity(),accel);
        double reach=c.interactionManager.getReachDistance();
        return choose(shot,boxes,p.inventory.getStack(slot).getCount(),
                (from,to)->{
                    var hit=c.world.rayTrace(new RayTraceContext(from,to,RayTraceContext.ShapeType.COLLIDER,
                            RayTraceContext.FluidHandling.NONE,p));
                    return hit.getType()==HitResult.Type.BLOCK?fraction(from,to,hit.getPos()):Double.POSITIVE_INFINITY;
                },
                (block,support)->{
                    if(p.getCameraPosVec(1).squaredDistanceTo(Vec3d.ofCenter(block))>(reach+1)*(reach+1)
                            || !free(c,block))return false;
                    if(support==null)return face(c,block)!=null;
                    if(!free(c,support) || face(c,support)==null)return false;
                    return FusionWorld.in(c.world,Map.of(support,Blocks.COBBLESTONE.getDefaultState()),()->face(c,block)!=null);
                });
    }

    // Both client/server poses and one movement-packet tick of slack, matching liveCorrection.
    static List<List<Box>> bodyForecast(Box client,Box server,Vec3d velocity,Vec3d accel){
        List<List<Box>> byTick=new ArrayList<>();
        for(int t=0;t<HORIZON;t++)byTick.add(new ArrayList<>());
        for(Box start:List.of(client,server))for(int lag=0;lag<=1;lag++){
            Box box=start;
            Vec3d v=new Vec3d(velocity.x,0,velocity.z);
            for(int t=0;t<HORIZON;t++){
                byTick.get(t).add(box);
                if(t>=lag){
                    v=v.add(accel);
                    box=box.offset(v);
                    v=v.multiply(.546);
                    byTick.get(t).add(box);
                }
            }
        }
        return byTick;
    }

    // Separating timing/geometry from world queries lets the native smoke test cover the short rescue window.
    static Plan choose(CombatReactiveDodge.Shot shot,List<List<Box>> body,int material,
                       ToDoubleBiFunction<Vec3d,Vec3d> terrain,BiPredicate<BlockPos,BlockPos> placeable){
        if(material<=0)return null;
        List<Segment> path=new ArrayList<>();
        Vec3d from=shot.position(),velocity=shot.velocity();
        double danger=Double.POSITIVE_INFINITY;
        for(int tick=0;tick<Math.min(body.size(),HORIZON);tick++){
            Vec3d to=from.add(velocity);
            double obstruction=terrain.applyAsDouble(from,to);
            path.add(new Segment(tick,from,to,Math.min(1,obstruction)));
            for(Box box:body.get(tick)){
                double hit=entry(box.expand(HIT_MARGIN),from,to);
                if(hit<obstruction)danger=Math.min(danger,tick+hit);
            }
            if(Double.isFinite(danger) || obstruction<=1)break;
            from=to;
            velocity=velocity.multiply(.99F).add(0,shot.gravity()?-.05F:0,0);
        }
        if(!Double.isFinite(danger))return null;
        // Enumerate crossed cells, then compute exact entry time; sampling can miss a corner hit.
        Map<BlockPos,Double> cells=new LinkedHashMap<>();
        for(Segment s:path){
            Vec3d end=s.from().add(s.to().subtract(s.from()).multiply(s.end()));
            for(int x=(int)Math.floor(Math.min(s.from().x,end.x));x<=(int)Math.floor(Math.max(s.from().x,end.x));x++)
                for(int y=(int)Math.floor(Math.min(s.from().y,end.y));y<=(int)Math.floor(Math.max(s.from().y,end.y));y++)
                    for(int z=(int)Math.floor(Math.min(s.from().z,end.z));z<=(int)Math.floor(Math.max(s.from().z,end.z));z++){
                        BlockPos pos=new BlockPos(x,y,z);
                        double f=entry(new Box(pos),s.from(),s.to());
                        if(f<=s.end() && s.tick()+f+MIN_GAP<danger)cells.putIfAbsent(pos,s.tick()+f);
                    }
        }
        List<Plan> choices=new ArrayList<>();
        for(var candidate:cells.entrySet()){
            BlockPos pos=candidate.getKey();
            double at=candidate.getValue();
            if(occupied(body,pos,at) || at<.75)continue;
            if(placeable.test(pos,null))choices.add(new Plan(List.of(pos),pos,at,danger));
            else if(material>=2 && at>=1.5){
                BlockPos below=pos.down();
                if(!occupied(body,below,at) && placeable.test(pos,below))
                    choices.add(new Plan(List.of(below,pos),pos,at,danger));
            }
        }
        return choices.stream().min(Comparator.comparingInt((Plan p)->p.blocks().size())
                .thenComparingDouble(Plan::blockTick)).orElse(null);
    }

    private static boolean occupied(List<List<Box>> body,BlockPos pos,double at){
        Box full=new Box(pos).expand(.03);
        int limit=Math.min(body.size(),(int)Math.ceil(at)+2);
        for(int t=0;t<limit;t++)for(Box b:body.get(t))if(b.intersects(full))return true;
        return false;
    }

    private static double entry(Box box,Vec3d from,Vec3d to){
        if(box.contains(from))return 0;
        return box.rayTrace(from,to).map(hit->fraction(from,to,hit)).orElse(Double.POSITIVE_INFINITY);
    }

    private static double fraction(Vec3d from,Vec3d to,Vec3d hit){
        Vec3d delta=to.subtract(from);
        return Math.max(0,Math.min(1,hit.subtract(from).dotProduct(delta)/Math.max(1e-12,delta.lengthSquared())));
    }

    private static boolean free(MinecraftClient c,BlockPos pos){
        return c.world.getBlockState(pos).isAir()
                && c.world.canPlace(Blocks.COBBLESTONE.getDefaultState(),pos,ShapeContext.of(c.player));
    }

    private static BlockHitResult face(MinecraftClient c,BlockPos pos){
        Vec3d eye=c.player.getCameraPosVec(1);
        double reach=c.interactionManager.getReachDistance();
        for(Direction direction:Direction.values()){
            BlockPos support=pos.offset(direction);
            Direction side=direction.getOpposite();
            if(!c.world.getBlockState(support).isSideSolidFullSquare(c.world,support,side))continue;
            Vec3d center=Vec3d.ofCenter(support).add(side.getOffsetX()*.5,side.getOffsetY()*.5,side.getOffsetZ()*.5);
            if(eye.squaredDistanceTo(center)>reach*reach)continue;
            Vec3d into=center.add(-side.getOffsetX()*.001,-side.getOffsetY()*.001,-side.getOffsetZ()*.001);
            BlockHitResult hit=c.world.rayTrace(new RayTraceContext(eye,into,RayTraceContext.ShapeType.COLLIDER,
                    RayTraceContext.FluidHandling.NONE,c.player));
            if(hit.getType()==HitResult.Type.BLOCK && hit.getBlockPos().equals(support) && hit.getSide()==side
                    && hit.getBlockPos().offset(hit.getSide()).equals(pos))return hit;
        }
        return null;
    }

    static Placement place(MinecraftClient c,Plan plan){
        int slot=material(c);
        if(slot<0 || c.interactionManager==null || c.getNetworkHandler()==null)
            return new Placement(List.of(),"NO_MATERIAL_OR_INTERACTION");
        int original=c.player.inventory.selectedSlot;
        List<BlockPos> sent=new ArrayList<>();
        String result="SENT";
        try{
            c.player.inventory.selectedSlot=slot;
            c.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
            for(BlockPos pos:plan.blocks()){
                BlockHitResult hit=free(c,pos)?face(c,pos):null;
                if(hit==null){result="SUPPORT_OR_REACH_CHANGED";break;}
                var accepted=c.interactionManager.interactBlock(c.player,c.world,Hand.MAIN_HAND,hit);
                sent.add(pos); // Sent is not acknowledgement; even a local rejection may send a packet.
                if(!accepted.isAccepted()){result="LOCAL_"+accepted;break;}
                // The second normal interaction needs the locally predicted first placement.
                if(sent.size()<plan.blocks().size() && !c.world.getBlockState(pos).isOf(Blocks.COBBLESTONE)){
                    result="SUPPORT_NOT_PREDICTED";
                    break;
                }
            }
        }finally{
            c.player.inventory.selectedSlot=original;
            c.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(original));
        }
        return new Placement(List.copyOf(sent),result);
    }
}
