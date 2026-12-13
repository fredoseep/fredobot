package com.fredoseep.combat.sandbox;

import com.fredoseep.testing.combat.LiveReverseKnockbackAim;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;

/** One native, packet-driven counter in the isolated scripted server. */
final class CombatOrbitCounter {
    private boolean equipped,attempted;
    private double minRange=Double.POSITIVE_INFINITY;
    private String status="WAITING_FOR_RELEASE";
    private Map<String,Object> strike=Map.of();

    void prepare(ServerPlayerEntity player){
        if(equipped)return;
        int slot=axeSlot(player);
        if(slot<0){status="NO_STONE_AXE";return;}
        if(player.inventory.selectedSlot!=slot)
            player.networkHandler.onUpdateSelectedSlot(new UpdateSelectedSlotC2SPacket(slot));
        equipped=true;
    }

    void step(ServerPlayerEntity player,List<SkeletonEntity> mobs,UUID focus,boolean observedRelease,
              int incoming,long tick){
        if(attempted)return;
        prepare(player);
        if(!equipped)return;
        if(!observedRelease){status="WAITING_FOR_RELEASE";return;}
        if(incoming>0){status="INCOMING_ARROW";return;}
        SkeletonEntity target=mobs.stream().filter(mob->mob.isAlive() && mob.getUuid().equals(focus))
                .findFirst().orElse(null);
        if(target==null){status="NO_LIVE_TARGET";return;}
        double range=Math.hypot(player.getX()-target.getX(),player.getZ()-target.getZ());
        minRange=Math.min(minRange,range);
        if(range<=.8 || range>2.75+target.getWidth()*.5 || Math.abs(player.getY()-target.getY())>.45
                || !player.canSee(target)){
            status="OUTSIDE_ATTACK_WINDOW";return;
        }
        if(player.getMainHandStack().getItem()!=Items.STONE_AXE){status="WRONG_HELD_ITEM";return;}
        float cooldown=player.getAttackCooldownProgress(.5f);
        if(cooldown<.99f){status="WEAPON_COOLDOWN";return;}

        var aim=LiveReverseKnockbackAim.choose(player.getPos(),target.getPos(),target.getVelocity(),
                target.getAttributeValue(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE),player.yaw+180);
        float normalYaw=player.yaw,pitch=player.pitch,before=target.getHealth();
        attempted=true;
        try{
            player.networkHandler.onPlayerMove(new PlayerMoveC2SPacket.LookOnly(aim.yaw(),pitch,player.isOnGround()));
            player.networkHandler.onClientCommand(new ClientCommandC2SPacket(player,ClientCommandC2SPacket.Mode.START_SPRINTING));
            player.networkHandler.onPlayerInteractEntity(new PlayerInteractEntityC2SPacket(target,player.isSneaking()));
        }finally{
            player.networkHandler.onClientCommand(new ClientCommandC2SPacket(player,ClientCommandC2SPacket.Mode.STOP_SPRINTING));
            player.networkHandler.onPlayerMove(new PlayerMoveC2SPacket.LookOnly(normalYaw,pitch,player.isOnGround()));
        }
        double damage=Math.max(0,before-target.getHealth());
        status=damage>0?"HIT_CONFIRMED":"HIT_NOT_CONFIRMED";
        var actual=LiveReverseKnockbackAim.measure(aim.axis(),target.getVelocity());
        strike=Map.ofEntries(Map.entry("tick",tick),Map.entry("target",target.getUuid().toString()),
                Map.entry("range",range),Map.entry("cooldown",cooldown),Map.entry("actualDamage",damage),
                Map.entry("attackYaw",aim.yaw()),Map.entry("aimLimited",aim.limited()),
                Map.entry("toward",actual.toward()),Map.entry("sideways",actual.sideways()),
                Map.entry("angleDegrees",actual.angleDegrees()),Map.entry("velocityAfter",vec(target.getVelocity())));
    }

    private static int axeSlot(ServerPlayerEntity player){
        for(int i=0;i<9;i++)if(player.inventory.getStack(i).getItem()==Items.STONE_AXE)return i;
        return -1;
    }
    Map<String,Object> report(){return Map.of("status",status,"strike",strike,"nearestClearRange",Double.isFinite(minRange)?minRange:-1d);}
    private static List<Double> vec(Vec3d value){return List.of(value.x,value.y,value.z);}
}
