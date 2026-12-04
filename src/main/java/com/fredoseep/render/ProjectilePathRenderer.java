package com.fredoseep.render;

import com.fredoseep.combat.ProjectileFusion;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Matrix4f;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/** Actual projectile AABBs translated through the predicted motion, without trajectory connector lines. */
public final class ProjectilePathRenderer {
    public static float BOX_LINE_WIDTH=2;
    private static World renderedWorld;
    private static int renderedAge=-10,drawnPaths;
    private ProjectilePathRenderer(){}
    /** Preserve native size AND the offset between the entity position and its collision box. */
    public static Box ghostBox(Entity entity,Vec3d position){
        return entity.getBoundingBox().offset(position.x-entity.getX(),position.y-entity.getY(),position.z-entity.getZ());
    }
    public static String hudStatus(MinecraftClient c){
        if(c.player==null || c.world==null)return null;
        var paths=ProjectileFusion.visible(c);if(paths.isEmpty())return null;
        long red=paths.stream().filter(ProjectileFusion.Prediction::dangerous).count();
        int drawn=renderedWorld==c.world && c.player.age-renderedAge<=2?drawnPaths:0;
        return "弹道箱 "+ProjectileFusion.HORIZON+"t：红 "+red+" / 绿 "+(paths.size()-red)+" / 已绘制 "+drawn;
    }
    public static void render(MatrixStack matrices,Camera camera){
        MinecraftClient c=MinecraftClient.getInstance();drawnPaths=0;
        var paths=ProjectileFusion.visible(c);if(paths.isEmpty())return;
        Vec3d eye=camera.getPos();Matrix4f matrix=matrices.peek().getModel();
        RenderSystem.pushMatrix();RenderSystem.enableBlend();RenderSystem.defaultBlendFunc();RenderSystem.disableTexture();RenderSystem.disableDepthTest();RenderSystem.lineWidth(BOX_LINE_WIDTH);
        try{
            Tessellator t=Tessellator.getInstance();BufferBuilder b=t.getBuffer();
            b.begin(7,VertexFormats.POSITION_COLOR);
            for(var path:paths){
                var points=path.points();float r=path.dangerous()?1:.05f,g=path.dangerous()?.05f:1;
                for(int n=0;n<points.size();n++){
                    float alpha=.12f*(1-.8f*n/Math.max(1,points.size()-1));
                    fill(b,matrix,eye,ghostBox(path.track().entity(),points.get(n)),r,g,alpha);
                }
            }
            t.draw();b.begin(1,VertexFormats.POSITION_COLOR);
            for(var path:paths){
                var points=path.points();if(points.isEmpty())continue;
                float r=path.dangerous()?1:.05f,g=path.dangerous()?.05f:1;
                for(int n=0;n<points.size();n++){
                    Box box=ghostBox(path.track().entity(),points.get(n));float alpha=.95f-.65f*n/Math.max(1,points.size()-1);
                    // Reuse exactly the same collision-box outline helper as the Fusion path renderer.
                    MotionPathRenderer.box(b,matrix,eye,box.minX,box.minY,box.minZ,box.maxX-box.minX,box.maxY-box.minY,box.maxZ-box.minZ,r,g,.05f,alpha);
                }
                drawnPaths++;
            }
            t.draw();renderedWorld=c.world;renderedAge=c.player.age;
        }finally{RenderSystem.lineWidth(1);RenderSystem.enableDepthTest();RenderSystem.enableTexture();RenderSystem.disableBlend();RenderSystem.popMatrix();}
    }
    private static void fill(BufferBuilder b,Matrix4f m,Vec3d eye,Box box,float r,float g,float alpha){
        double x=box.minX,y=box.minY,z=box.minZ,X=box.maxX,Y=box.maxY,Z=box.maxZ;
        quad(b,m,eye,r,g,alpha,x,y,z,X,y,z,X,Y,z,x,Y,z);
        quad(b,m,eye,r,g,alpha,X,y,Z,x,y,Z,x,Y,Z,X,Y,Z);
        quad(b,m,eye,r,g,alpha,x,y,Z,x,y,z,x,Y,z,x,Y,Z);
        quad(b,m,eye,r,g,alpha,X,y,z,X,y,Z,X,Y,Z,X,Y,z);
        quad(b,m,eye,r,g,alpha,x,y,z,x,y,Z,X,y,Z,X,y,z);
        quad(b,m,eye,r,g,alpha,x,Y,Z,x,Y,z,X,Y,z,X,Y,Z);
    }
    private static void quad(BufferBuilder b,Matrix4f m,Vec3d eye,float r,float g,float alpha,double... p){
        for(int n=p.length-3;n>=0;n-=3)b.vertex(m,(float)(p[n]-eye.x),(float)(p[n+1]-eye.y),(float)(p[n+2]-eye.z)).color(r,g,.05f,alpha).next();
    }
}
