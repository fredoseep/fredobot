package com.fredoseep.combat;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;

/** Read-only flat-ground geometry used by route and short combat hypotheses on the client thread. */
public final class ClientThreatGeometry implements MobPrediction.Geometry {
    private final MinecraftClient client;
    public ClientThreatGeometry(MinecraftClient client){this.client=client;}
    @Override public boolean bodyFree(double x,double y,double z,double width,double height){
        for(int bx=(int)Math.floor(x-width/2);bx<=Math.floor(x+width/2);bx++)for(int by=(int)Math.floor(y);by<Math.ceil(y+height);by++)for(int bz=(int)Math.floor(z-width/2);bz<=Math.floor(z+width/2);bz++){
            BlockPos p=new BlockPos(bx,by,bz);if(!client.world.getBlockState(p).getCollisionShape(client.world,p).isEmpty())return false;
        }
        BlockPos floor=new BlockPos(x,y-.01,z);return !client.world.getBlockState(floor).getCollisionShape(client.world,floor).isEmpty();
    }
    @Override public double blockFraction(double x,double y,double z,double xx,double yy,double zz){
        Vec3d from=new Vec3d(x,y,z),to=new Vec3d(xx,yy,zz);var hit=client.world.rayTrace(new RayTraceContext(from,to,RayTraceContext.ShapeType.COLLIDER,RayTraceContext.FluidHandling.NONE,client.player));
        return hit.getType()==HitResult.Type.MISS?Double.POSITIVE_INFINITY:Math.sqrt(from.squaredDistanceTo(hit.getPos())/Math.max(1e-12,from.squaredDistanceTo(to)));
    }
}
