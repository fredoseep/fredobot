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
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Actual projectile only. Shared Fusion risk, dynamic supports and server placement acknowledgements.
 * Ghast fireballs are reflected by GhastFireballReturn, never blocked here.
 */
public final class ArrowBlockGuard implements AutoCloseable {
    private record Choice(ProjectileFusion.Track track,List<BlockPos> placements,double intercept,double hit,int coverage){}
    private record Watch(ProjectileFusion.Track track,List<BlockPos> blocks,int age){}
    private static ArrowBlockGuard active;
    private final GhastFireballReturn returnFireball=new GhastFireballReturn();
    private final World world;
    private final UUID shooter;
    private BlockPos pending,base;
    private final Map<UUID,Watch> watching=new LinkedHashMap<>();
    private int terrainRevision;
    private final Set<BlockPos> unconfirmed=new LinkedHashSet<>();
    private Choice choice;
    private int requestAge,requestVersion,receiptVersion,requests,confirmed,receipts,lastAge=-1;
    private boolean receiptSolid,closed,intercepted;
    private String failure="NONE",phase="WAIT_PROJECTILE";
    private final Map<String,Integer> rejected=new LinkedHashMap<>();
    public ArrowBlockGuard(World world,UUID shooter){this.world=world;this.shooter=shooter;active=this;}
    public void observeEnemy(Entity enemy){} // Retained API; speculative shooter aim no longer places blocks.
    public boolean bypassing(){return false;}
    public int terrainRevision(){return terrainRevision;}
    /** Unacknowledged local placement must not make a live arrow look safely blocked. */
    public Map<BlockPos,BlockState> unconfirmedBlocks(){Map<BlockPos,BlockState> edits=new LinkedHashMap<>();for(BlockPos p:unconfirmed)edits.put(p,Blocks.AIR.getDefaultState());return Map.copyOf(edits);}
    public static void blockUpdate(World world,BlockPos pos,BlockState state){
        ArrowBlockGuard g=active;
        if(g==null || g.closed || g.world!=world)return;
        if(g.unconfirmed.remove(pos))g.terrainRevision++;
        if(g.pending==null || !g.pending.equals(pos))return;
        g.receiptVersion++;g.receipts++;g.receiptSolid=state.getBlock()==Blocks.COBBLESTONE;
    }
    public ArrowEvasionExperiment.Control update(MinecraftClient c,double tx,double tz,Consumer<Map<String,Object>> log){
        if(closed || c.world!=world || c.player==null)return null;
        return update(c,ProjectileFusion.playerPath(c),log);
    }
    /** Proposed native movement comes from the same action the combat controller will apply.
     * Placement never owns movement; ACK and projectile contact are observed independently. */
    public ArrowEvasionExperiment.Control update(MinecraftClient c,List<Box> playerPath,Consumer<Map<String,Object>> log){
        if(closed || c.world!=world || c.player==null || lastAge==c.player.age)return null;lastAge=c.player.age;
        try{returnFireball.update(c,log);step(c,playerPath,log);}catch(RuntimeException e){cancel(c,log,"EXCEPTION "+e);}return null;
    }
    private void watchContacts(MinecraftClient c,Consumer<Map<String,Object>> log){
        var iterator=watching.entrySet().iterator();
        while(iterator.hasNext()){
            Watch w=iterator.next().getValue();Entity p=w.track().entity();
            if(!ProjectileFusion.flying(p)){
                Vec3d at=new Vec3d(p.getX(),p.getY(),p.getZ());
                if(w.blocks().stream().anyMatch(b->DynamicBlockPlacement.box(b).expand(.2).contains(at))){
                    intercepted=true;event(log,"NATIVE_PROJECTILE_STOPPED_AT_COVER",Map.of("projectile",p.getUuid().toString(),"position",List.of(at.x,at.y,at.z)));
                }
                iterator.remove();
            }else if(c.player.age-w.age()>40)iterator.remove();
        }
    }
    private void step(MinecraftClient c,List<Box> path,Consumer<Map<String,Object>> log){
        watchContacts(c,log);
        if(pending!=null){
            if(receiptVersion>requestVersion){
                if(!receiptSolid || c.world.getBlockState(pending).getBlock()!=Blocks.COBBLESTONE){cancel(c,log,"SERVER_REJECTED_OR_REVERTED");return;}
                confirmed++;terrainRevision++;event(log,"PLACEMENT_CONFIRMED",Map.of("position",pos(pending),"ackDelay",c.player.age-requestAge));
                UUID id=choice.track().entity().getUuid();Watch prior=watching.get(id);List<BlockPos> blocks=new ArrayList<>(prior==null?List.of():prior.blocks());blocks.add(pending);
                watching.put(id,new Watch(choice.track(),List.copyOf(blocks),c.player.age));
                pending=null;choice=null;phase="WAIT_PROJECTILE";
                // A completed support is real terrain now: reassess every arrow instead of
                // blindly continuing the old chain or waiting for one projectile to expire.
                ProjectileFusion.invalidateTerrain();
            }else if(c.player.age-requestAge>=8){cancel(c,log,"SERVER_ACK_TIMEOUT");return;}
            else return; // Only placement is pending. The movement controller keeps evading.
        }
        choice=choose(c,path);if(choice==null)return;
        phase="PLACING";
        event(log,"INTERCEPTION_PLANNED",Map.of("projectile",choice.track().entity().getUuid().toString(),"type",choice.track().entity().getType().toString(),"interceptTick",choice.intercept(),"playerHitTick",choice.hit(),"coverage",choice.coverage(),"placements",choice.placements().stream().map(ArrowBlockGuard::pos).toList()));
        if(!place(c,choice.placements().get(0),log))cancel(c,log,"NO_VALID_SUPPORT_OR_REACH");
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
                if(player.stream().limit(3).anyMatch(b->b.intersects(DynamicBlockPlacement.box(destination)))){reject("NEXT_MOVEMENT_OCCUPIES_BLOCK");continue;}
                double intercept=intercept(track,destination);
                if(intercept<1.25 || intercept>=hit)continue;
                Vec3d impact=impact(track,destination);
                if(impact==null)continue;
                boolean unsafe=false;
                for(int t=0;t<Math.min(player.size(),(int)Math.ceil(intercept)+3);t++)
                    if(ProjectileFusion.splashDanger(track,impact,player.get(t))){unsafe=true;break;}
                if(unsafe){reject("SPLASH_TOO_CLOSE");continue;}
                if(DynamicBlockPlacement.face(c,destination)!=null){choices.add(new Choice(track,List.of(destination),intercept,hit,coverage(c,destination,player)));continue;}
                if(available<2 || intercept<3.5)continue;
                for(Direction direction:Direction.values()){
                    BlockPos support=destination.offset(direction);
                    if(!DynamicBlockPlacement.free(c,support) || DynamicBlockPlacement.face(c,support)==null || player.stream().limit(3).anyMatch(b->b.intersects(DynamicBlockPlacement.box(support))))continue;
                    boolean usable=FusionWorld.in(c.world,Map.of(support,Blocks.COBBLESTONE.getDefaultState()),()->DynamicBlockPlacement.face(c,destination)!=null);
                    if(usable){choices.add(new Choice(track,List.of(support,destination),intercept,hit,coverage(c,destination,player)));break;}
                }
            }
        }
        // Urgent player impact first; among ties prefer covering more arrows, then early/cheap placement.
        return choices.stream().min(Comparator.comparingDouble(Choice::hit).thenComparing(Comparator.comparingInt(Choice::coverage).reversed()).thenComparingDouble(Choice::intercept).thenComparingInt(p->p.placements().size())).orElse(null);
    }
    private static int coverage(MinecraftClient c,BlockPos block,List<Box> player){
        int count=0;
        for(var track:ProjectileFusion.tracks(c)){
            if(track.entity() instanceof FireballEntity)continue;
            double hit=ProjectileFusion.hit(track,player),at=intercept(track,block);
            if(Double.isFinite(hit) && at>1.25 && at<hit)count++;
        }
        return count;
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
        terrainRevision++;unconfirmed.add(destination);pending=destination;requestAge=c.player.age;requestVersion=receiptVersion;requests++;base=destination;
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
    private void reject(String reason){rejected.merge(reason,1,Integer::sum);}
    private void cancel(MinecraftClient c,Consumer<Map<String,Object>> log,String reason){failure=reason;event(log,"GUARD_FAILED",Map.of("reason",reason,"phase",phase));terrainRevision++;pending=null;choice=null;phase="WAIT_PROJECTILE";ProjectileFusion.invalidateTerrain();}
    private static List<Integer> pos(BlockPos p){return List.of(p.getX(),p.getY(),p.getZ());}
    private static void event(Consumer<Map<String,Object>> log,String kind,Map<String,Object> data){Map<String,Object> row=new LinkedHashMap<>(data);row.put("kind",kind);log.accept(row);}
    public Map<String,Object> summary(){return Map.of("phase",phase,"requests",requests,"confirmed",confirmed,"serverReceipts",receipts,"nativeIntercept",intercepted,"failure",failure,"base",base==null?List.of():pos(base),"rejected",Map.copyOf(rejected),"unconfirmed",unconfirmed.size(),"watching",watching.size());}
    @Override public void close(){closed=true;watching.clear();unconfirmed.clear();if(active==this)active=null;}
}
