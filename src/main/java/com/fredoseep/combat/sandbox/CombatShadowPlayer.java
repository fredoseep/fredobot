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
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import java.util.UUID;
import java.util.Map;
import java.util.function.Consumer;

/** Only in the worker. A real ServerPlayerEntity with an unconnected, outbound-discarding
 * protocol adapter. No login, channel, event loop, network tick or incoming packets. */
public final class CombatShadowPlayer {
    private CombatShadowPlayer(){}
    private record PacketTap(ServerPlayerEntity player,Consumer<Packet<?>> sink){}
    private static final ThreadLocal<PacketTap> OUTBOUND=new ThreadLocal<>();
    public static AutoCloseable observePackets(ServerPlayerEntity player,Consumer<Packet<?>> sink){if(!Boolean.getBoolean("fredobot.shadow.native") || OUTBOUND.get()!=null || !channelAbsent(player))throw new IllegalStateException("SHADOW_PACKET_TAP_OWNERSHIP");PacketTap tap=new PacketTap(player,sink);OUTBOUND.set(tap);return ()->{if(OUTBOUND.get()!=tap)throw new IllegalStateException("SHADOW_PACKET_TAP_ORDER");OUTBOUND.remove();};}
    private static void outbound(ServerPlayerEntity player,Packet<?> packet){PacketTap tap=OUTBOUND.get();if(tap!=null && tap.player==player)tap.sink.accept(packet);}

    public static ServerPlayerEntity create(ServerWorld world,UUID uuid,GameMode mode){
        return create(world,uuid,mode,false);
    }
    /** Dry client travel contract only. Server collision/impact actors retain vanilla behavior. */
    public static ServerPlayerEntity createTravel(ServerWorld world,UUID uuid,GameMode mode){
        return create(world,uuid,mode,true);
    }
    private static ServerPlayerEntity create(ServerWorld world,UUID uuid,GameMode mode,boolean clientTravel){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("SHADOW_PLAYER_REQUIRES_WORKER");
        GameProfile profile=new GameProfile(uuid,"ShadowPlayer");
        ServerPlayerInteractionManager manager=new ServerPlayerInteractionManager(world);
        ServerPlayerEntity player=clientTravel?new TravelPlayer(world,profile,manager):new ServerPlayerEntity(world.getServer(),world,profile,manager);
        ClientConnection connection=new ClientConnection(NetworkSide.SERVERBOUND);
        player.networkHandler=new Sink(world,connection,player);player.interactionManager.setGameModeIfNotPresent(mode);
        if(!channelAbsent(player))throw new IllegalStateException("SHADOW_PLAYER_CHANNEL_PRESENT");return player;
    }
    public static boolean channelAbsent(ServerPlayerEntity player){
        // Yarn 1.16.1 hasChannel() is misleading: bytecode returns channel == null.
        return player.networkHandler.connection.hasChannel() && !player.networkHandler.connection.isOpen();
    }
    /** A temporary player used by an isolated method/continuation contract. No login. */
    public static Registration register(ServerWorld world,ServerPlayerEntity player)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || player.world!=world || !channelAbsent(player))throw new IllegalStateException("IMPACT_PLAYER_OWNERSHIP");
        return new Registration(world,player);
    }
    public static final class Registration implements AutoCloseable {
        private final ServerWorld world;private final ServerPlayerEntity player;private final Map<UUID,ServerPlayerEntity> index;private boolean closed;
        Registration(ServerWorld world,ServerPlayerEntity player)throws Exception{
            this.world=world;this.player=player;index=CombatActorIndex.playerIndex(world.getServer().getPlayerManager());
            if(index.containsKey(player.getUuid()) || world.getEntity(player.getUuid())!=null)throw new IllegalStateException("IMPACT_PLAYER_COLLISION");
            try{world.getServer().getPlayerManager().getPlayerList().add(player);index.put(player.getUuid(),player);world.onPlayerConnected(player);}
            catch(Exception | Error error){close();throw error;}
        }
        @Override public void close(){if(closed)return;closed=true;try{world.removePlayer(player);}finally{world.getServer().getPlayerManager().getPlayerList().remove(player);index.remove(player.getUuid(),player);}if(world.getEntity(player.getUuid())!=null || world.getPlayers().contains(player) || world.getServer().getPlayerManager().getPlayer(player.getUuid())!=null)throw new IllegalStateException("IMPACT_PLAYER_CLEANUP");}
    }
    /** ServerPlayerEntity.fall is empty because packet handling calls handleFall separately.
     * Client travel must execute the inherited Player/Living/Entity falling path during move.
     * handleFall invokes PlayerEntity.fall via invokespecial, so this does not recurse.
     * This adapter owns its worker entity and never changes the source server or Mixins.
     */
    private static final class TravelPlayer extends ServerPlayerEntity {
        TravelPlayer(ServerWorld world,GameProfile profile,ServerPlayerInteractionManager manager){super(world.getServer(),world,profile,manager);}
        @Override protected void fall(double heightDifference,boolean onGround,BlockState state,BlockPos pos){
            handleFall(heightDifference,onGround);
        }
    }
    private static final class Sink extends ServerPlayNetworkHandler {
        Sink(ServerWorld world,ClientConnection connection,ServerPlayerEntity player){super(world.getServer(),connection,player);}
        @Override public void sendPacket(Packet<?> packet){outbound(player,packet);}
        @Override public void sendPacket(Packet<?> packet,GenericFutureListener<? extends Future<? super Void>> listener){
            if(listener!=null)throw new IllegalStateException("SHADOW_PACKET_COMPLETION_UNSUPPORTED");outbound(player,packet);
        }
    }
}
