package com.fredoseep.combat.sandbox;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.NetworkSide;
import net.minecraft.network.Packet;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.network.ServerPlayerInteractionManager;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.GameMode;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import java.util.UUID;

/** Only in the worker. A real ServerPlayerEntity with an unconnected, outbound-discarding
 * protocol adapter. No login, channel, event loop, network tick or incoming packets. */
public final class CombatShadowPlayer {
    private CombatShadowPlayer(){}
    public static ServerPlayerEntity create(ServerWorld world,UUID uuid,GameMode mode){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("SHADOW_PLAYER_REQUIRES_WORKER");
        ServerPlayerEntity player=new ServerPlayerEntity(world.getServer(),world,new GameProfile(uuid,"ShadowPlayer"),new ServerPlayerInteractionManager(world));
        ClientConnection connection=new ClientConnection(NetworkSide.SERVERBOUND);
        player.networkHandler=new Sink(world,connection,player);player.interactionManager.setGameModeIfNotPresent(mode);
        if(!channelAbsent(player))throw new IllegalStateException("SHADOW_PLAYER_CHANNEL_PRESENT");return player;
    }
    public static boolean channelAbsent(ServerPlayerEntity player){
        // Yarn 1.16.1 hasChannel() is misleading: bytecode returns channel == null.
        return player.networkHandler.connection.hasChannel() && !player.networkHandler.connection.isOpen();
    }
    private static final class Sink extends ServerPlayNetworkHandler {
        Sink(ServerWorld world,ClientConnection connection,ServerPlayerEntity player){super(world.getServer(),connection,player);}
        @Override public void sendPacket(Packet<?> packet){}
        @Override public void sendPacket(Packet<?> packet,GenericFutureListener<? extends Future<? super Void>> listener){
            if(listener!=null)throw new IllegalStateException("SHADOW_PACKET_COMPLETION_UNSUPPORTED");
        }
    }
}
