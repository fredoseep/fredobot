package com.fredoseep.combat;

import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;

/** Checks the actual collision shape and visible support face, including walls/ceilings. */
public final class DynamicBlockPlacement {
    private DynamicBlockPlacement(){}
    public static Box box(BlockPos p){return new Box(p.getX(),p.getY(),p.getZ(),p.getX()+1,p.getY()+1,p.getZ()+1);}
    public static boolean free(MinecraftClient c,BlockPos p){
        return c.world.getBlockState(p).getBlock()==Blocks.AIR && !box(p).intersects(c.player.getBoundingBox())
                && c.world.getEntities(c.player,box(p),e->e.isAlive() && !(e instanceof ProjectileEntity)).isEmpty();
    }
    public static BlockHitResult face(MinecraftClient c,BlockPos destination){
        Vec3d eye=c.player.getCameraPosVec(1);
        BlockHitResult best=null;double closest=Double.POSITIVE_INFINITY;
        for(Direction outward:Direction.values()){
            BlockPos support=destination.offset(outward.getOpposite());
            if(c.world.getBlockState(support).getCollisionShape(c.world,support).isEmpty())continue;
            // Probe several points so a partly occluded face is still usable.
            for(double a:new double[]{.5,.25,.75})for(double b:new double[]{.5,.25,.75}){
                double x=support.getX()+.5,y=support.getY()+.5,z=support.getZ()+.5;
                switch(outward){
                    case UP -> {y=support.getY()+1;x=support.getX()+a;z=support.getZ()+b;}
                    case DOWN -> {y=support.getY();x=support.getX()+a;z=support.getZ()+b;}
                    case EAST -> {x=support.getX()+1;y=support.getY()+a;z=support.getZ()+b;}
                    case WEST -> {x=support.getX();y=support.getY()+a;z=support.getZ()+b;}
                    case SOUTH -> {z=support.getZ()+1;x=support.getX()+a;y=support.getY()+b;}
                    case NORTH -> {z=support.getZ();x=support.getX()+a;y=support.getY()+b;}
                }
                Vec3d point=new Vec3d(x,y,z);double distance=eye.squaredDistanceTo(point);
                if(distance>4.25*4.25 || distance>=closest)continue;
                Vec3d end=point.add(-outward.getOffsetX()*.01,-outward.getOffsetY()*.01,-outward.getOffsetZ()*.01);
                BlockHitResult hit=c.world.rayTrace(new RayTraceContext(eye,end,RayTraceContext.ShapeType.COLLIDER,RayTraceContext.FluidHandling.NONE,c.player));
                if(hit.getType()==HitResult.Type.BLOCK && hit.getBlockPos().equals(support) && hit.getSide()==outward){best=hit;closest=distance;}
            }
        }
        return best;
    }
}
