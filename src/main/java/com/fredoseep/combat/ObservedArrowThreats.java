package com.fredoseep.combat;

import com.fredoseep.testing.combat.ArrowTrajectory;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.util.math.Vec3d;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Immutable dry-arrow observations. Both current and one-tick-ahead phases protect against tick skew.
 * No server future-state read, live entity ticking or world mutation.
 */
public final class ObservedArrowThreats {
    private ObservedArrowThreats(){}
    public record RouteCapture(List<MobPrediction.Shot> shots, Map<UUID, List<RouteArrowSample>> phases,
                               List<UUID> carried, List<UUID> alternate, List<UUID> serverAligned) {}

    public record PausedArrows(int playerAge, Vec3d playerPosition, Map<UUID,RouteArrowSample> arrows) {
        public boolean stillApplies(int age, Vec3d position) {
            return playerAge==age && playerPosition.squaredDistanceTo(position)<1e-8;
        }
    }

    public static RouteArrowSample sample(PersistentProjectileEntity arrow, int playerAge) {
        UUID id=arrow.getUuid();
        UUID owner=arrow.getOwner()==null?id:arrow.getOwner().getUuid();
        return new RouteArrowSample(id,owner,arrow.getPos(),arrow.getVelocity(),!arrow.hasNoGravity(),arrow.age,playerAge);
    }

    /** Read on the integrated-server thread. Only capture arrows already observed by the route. */
    public static CompletableFuture<PausedArrows> requestPausedArrows(MinecraftClient c, RouteArrowSample trigger) {
        var server=c.getServer();
        if(server==null || server.isRemote() || !c.isPaused())
            return CompletableFuture.completedFuture(null);
        var player=c.player;
        var id=player.getUuid();
        var dimension=c.world.getRegistryKey();
        var position=player.getPos();
        var pose=player.getPose();
        boolean grounded=player.isOnGround();
        int age=player.age;
        List<UUID> known=new ArrayList<>();
        for(var track:ProjectileFusion.tracks(c)){
            if(track.entity() instanceof PersistentProjectileEntity arrow && !arrow.isTouchingWater())
                known.add(arrow.getUuid());
        }
        if(trigger!=null && !known.contains(trigger.id()))known.add(trigger.id());
        if(known.isEmpty())return CompletableFuture.completedFuture(null);
        return server.submit(()->{
            var peer=server.getPlayerManager().getPlayer(id);
            if(peer==null || !peer.world.getRegistryKey().equals(dimension) || peer.getPose()!=pose
                    || peer.isOnGround()!=grounded || peer.getPos().squaredDistanceTo(position)>.03*.03
                    || peer.world.getPlayers().size()!=1)return null;
            var level=peer.getServerWorld();
            var shots=new LinkedHashMap<UUID,RouteArrowSample>();
            for(var arrowId:known){
                if(!(level.getEntity(arrowId) instanceof PersistentProjectileEntity arrow)
                        || !arrow.isAlive() || arrow.isTouchingWater()
                        || ProjectileFusion.arrowInGround(arrow)
                        || arrow.getVelocity().lengthSquared()<1e-6)continue;
                var shot=sample(arrow,age);
                if(!id.equals(shot.owner()))shots.put(arrowId,shot);
            }
            return new PausedArrows(age,position,Map.copyOf(shots));
        });
    }

    public static RouteCapture captureForRoute(MinecraftClient c, RouteArrowSample trigger, PausedArrows paused) {
        UUID playerId=c.player.getUuid();
        Map<UUID,RouteArrowSample> live=new LinkedHashMap<>();
        for(var track:ProjectileFusion.tracks(c)){
            if(!(track.entity() instanceof PersistentProjectileEntity arrow) || arrow.isTouchingWater()
                    || !ProjectileFusion.flying(arrow))continue;
            var sample=sample(arrow,c.player.age);
            if(!playerId.equals(sample.owner()))live.put(sample.id(),sample);
        }
        var byArrow=new LinkedHashMap<UUID,List<RouteArrowSample>>();
        var carried=new ArrayList<UUID>();
        var alternate=new ArrayList<UUID>();
        if(trigger!=null && !playerId.equals(trigger.owner())){
            int elapsed=c.player.age-trigger.playerAge();
            if(elapsed>=0 && elapsed<=3){
                var baseline=trigger.advance(elapsed);
                var fresh=live.remove(trigger.id());
                var handoff=baseline.reconcile(fresh);
                if(handoff==RouteArrowSample.Handoff.CARRY){
                    carried.add(trigger.id());
                    byArrow.put(trigger.id(),phaseWindow(baseline));
                }else if(handoff==RouteArrowSample.Handoff.KEEP_BOTH){
                    // A full-speed disagreement can be a real new trajectory. Keep both.
                    alternate.add(trigger.id());
                    var variants=new ArrayList<>(phaseWindow(fresh));
                    variants.addAll(phaseWindow(baseline));
                    byArrow.put(trigger.id(),List.copyOf(variants));
                }else byArrow.put(trigger.id(),phaseWindow(fresh));
            }
        }
        live.forEach((id,sample)->byArrow.put(id,phaseWindow(sample)));
        var serverAligned=new ArrayList<UUID>();
        if(paused!=null && c.isPaused() && paused.stillApplies(c.player.age,c.player.getPos())){
            byArrow.replaceAll((id,phases)->{
                var serverSample=paused.arrows().get(id);
                if(serverSample==null || carried.contains(id) || alternate.contains(id)
                        || !confirmsPhase(serverSample,phases))return phases;
                serverAligned.add(id);
                return List.of(serverSample);
            });
        }
        var shots=new ArrayList<MobPrediction.Shot>();
        byArrow.values().forEach(phases->phases.forEach(s->shots.add(shot(s))));
        return new RouteCapture(List.copyOf(shots),Map.copyOf(byArrow),List.copyOf(carried),List.copyOf(alternate),List.copyOf(serverAligned));
    }

    static boolean confirmsPhase(RouteArrowSample sample, List<RouteArrowSample> phases) {
        return phases.stream().anyMatch(phase->phase.owner().equals(sample.owner())
                && phase.matches(sample,.035,.012));
    }

    private static List<RouteArrowSample> phaseWindow(RouteArrowSample s){
        return s.arrowAge()>0?List.of(s,s.next(),s.previous()):List.of(s,s.next());
    }

    private static MobPrediction.Shot shot(RouteArrowSample s){
        Vec3d p=s.position(),v=s.velocity();
        var flight=new ArrowTrajectory.Flight(new ArrowTrajectory.Point(p.x,p.y,p.z),
                new ArrowTrajectory.Point(v.x,v.y,v.z),s.gravity());
        return new MobPrediction.Shot(s.owner(),flight,0,true,s.arrowAge());
    }

    public static List<MobPrediction.Shot> capture(MinecraftClient c){
        List<MobPrediction.Shot> out=new ArrayList<>();
        for(var track:ProjectileFusion.tracks(c)){
            if(!(track.entity() instanceof PersistentProjectileEntity arrow) || arrow.isTouchingWater() || !ProjectileFusion.flying(arrow))continue;
            var shot=shot(sample(arrow,c.player.age));
            out.add(shot);
            if(!track.segments().isEmpty() && !track.segments().get(0).terminal())
                out.add(new MobPrediction.Shot(shot.owner(),shot.flight().next(),0,true,shot.sourceAge()+1));
        }
        return List.copyOf(out);
    }
}
