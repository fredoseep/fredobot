package com.fredoseep.testing.combat;

import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.combat.sandbox.CombatOrbitPolicy;
import com.fredoseep.motion.MotionInput;
import com.fredoseep.motion.sim.FusionWorld;
import com.fredoseep.motion.sim.GroundAgent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** A short, read-only native motion rollout for the live combat fixture. */
final class LiveCombatFusion {
    static final int WINDOW=6;
    record Choice(Vec3d worldInput,int side,int rejected,String mode){}
    private record Move(double side,double forward,int orbitSide,boolean sprint,String mode){}
    private LiveCombatFusion(){}

    static Choice orbit(MinecraftClient c,LivingEntity target,int preferred,boolean opening){
        return select(c,target,List.of(new Move(0,0,preferred,true,"ORBIT"),
                new Move(0,0,-preferred,true,"ORBIT_REVERSED"),
                new Move(0,-1,0,true,"LEAVE_EDGE"),new Move(0,0,0,false,"BRAKE")),opening);
    }

    static Choice counter(MinecraftClient c,LivingEntity target,boolean canDash,boolean canStrike){
        // Check both the current body and its braking envelope before swinging.
        var brake=new Move(0,0,0,false,"BRAKE");
        return select(c,target,!canStrike && canDash?List.of(
                new Move(0,1,0,true,"DASH"),
                new Move(.55,Math.sqrt(1-.55*.55),0,true,"DASH_LEFT"),
                new Move(-.55,Math.sqrt(1-.55*.55),0,true,"DASH_RIGHT"),brake)
                :List.of(brake,new Move(1,0,0,true,"HOLD_LEFT"),new Move(-1,0,0,true,"HOLD_RIGHT")),false);
    }

    private static Choice select(MinecraftClient c,LivingEntity target,List<Move> candidates,boolean opening){
        return FusionWorld.in(c.world,Map.of(),()->{
            int rejected=0;
            // Populate projectile observations once outside the detached movement loop.
            ProjectileFusion.tracks(c);
            for(var move:candidates){
                try{
                    GroundAgent ghost=GroundAgent.forCombatPrediction(c,c.player);
                    List<Box> boxes=new ArrayList<>();
                    boxes.add(ghost.getBoundingBox());
                    Vec3d first=Vec3d.ZERO;
                    for(int step=0;step<WINDOW;step++){
                        Vec3d direction=direction(ghost.getPos(),target.getPos(),move,opening && step==0);
                        if(step==0)first=direction;
                        boolean moving=direction.lengthSquared()>1e-8;
                        float yaw=moving?(float)Math.toDegrees(Math.atan2(-direction.x,direction.z)):ghost.yaw;
                        ghost.setSprinting(move.sprint());
                        Vec3d start=ghost.getPos();
                        ghost.step(new MotionInput(moving,false,false,false,false,false,move.sprint(),yaw,0));
                        Box box=ghost.getBoundingBox();
                        if(ghost.horizontalCollision() || !safeFootprint(c,ghost,box)
                                || (moving && step>=2 && ghost.getPos().squaredDistanceTo(start)<.0016))
                            throw new IllegalArgumentException("BLOCKED_OR_UNSAFE_FLOOR");
                        boxes.add(box);
                    }
                    var risk=ProjectileFusion.risk(c,boxes);
                    if(risk.hits()>0 && risk.first()<=WINDOW)
                        throw new IllegalArgumentException("PROJECTILE_BOX_OVERLAP");
                    return new Choice(first,move.orbitSide(),rejected,move.mode());
                }catch(IllegalArgumentException rejectedMove){rejected++;}
            }
            return new Choice(Vec3d.ZERO,0,rejected,"NO_SAFE_PATH");
        });
    }

    private static Vec3d direction(Vec3d player,Vec3d target,Move move,boolean opening){
        double x=target.x-player.x,z=target.z-player.z;
        Vec3d input=move.orbitSide()!=0?CombatOrbitPolicy.orbit(Math.hypot(x,z),move.orbitSide(),opening):
                new Vec3d(move.side(),0,move.forward());
        return CombatOrbitPolicy.toward(x,z,input.x,input.z);
    }

    private static boolean safeFootprint(MinecraftClient c,GroundAgent ghost,Box box){
        if(ghost.isInLava() || ghost.isTouchingWater() || !ghost.isOnGround())return false;
        for(double x:new double[]{box.minX+.07,(box.minX+box.maxX)*.5,box.maxX-.07})
            for(double z:new double[]{box.minZ+.07,(box.minZ+box.maxZ)*.5,box.maxZ-.07}){
                if(c.world.getBlockCollisions(ghost,new Box(x-.015,box.minY-.16,z-.015,x+.015,box.minY-.005,z+.015))
                        .noneMatch(shape->!shape.isEmpty()))return false;
                for(double y:new double[]{box.minY-.05,box.minY+.05,box.maxY-.05}){
                    BlockPos pos=new BlockPos(x,y,z);
                    Block block=c.world.getBlockState(pos).getBlock();
                    if(!c.world.getFluidState(pos).isEmpty() || isHazard(block))return false;
                }
            }
        return true;
    }

    private static boolean isHazard(Block block){
        return block==Blocks.LAVA || block==Blocks.FIRE || block==Blocks.SOUL_FIRE || block==Blocks.MAGMA_BLOCK
                || block==Blocks.CACTUS || block==Blocks.SWEET_BERRY_BUSH || block==Blocks.WITHER_ROSE
                || block==Blocks.CAMPFIRE || block==Blocks.SOUL_CAMPFIRE || block==Blocks.COBWEB;
    }
}
