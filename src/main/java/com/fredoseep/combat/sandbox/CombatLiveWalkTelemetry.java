package com.fredoseep.combat.sandbox;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;

/** A single bounded, read-only stream from the fixture's server player. */
public final class CombatLiveWalkTelemetry implements AutoCloseable {
    public record Frame(long tick,Vec3d position,double vitality,float health,boolean alive) {}
    private static volatile CombatLiveWalkTelemetry active;
    private final MinecraftServer server;
    private final UUID player;
    private final ArrayBlockingQueue<Frame> frames=new ArrayBlockingQueue<>(128);
    private volatile boolean overflow;

    public CombatLiveWalkTelemetry(MinecraftServer server,UUID player){
        this.server=server;
        this.player=player;
        if(active!=null)throw new IllegalStateException("LIVE_ROUTE_TELEMETRY_ALREADY_ACTIVE");
        active=this;
    }

    public static void observe(ServerPlayerEntity player){
        var session=active;
        if(session==null || player.getServer()!=session.server || !player.getUuid().equals(session.player)
                || !player.world.getRegistryKey().equals(World.OVERWORLD))return;
        if(!session.frames.offer(new Frame(player.world.getTime(),player.getPos(),player.getHealth()+player.getAbsorptionAmount(),
                player.getHealth(),player.isAlive())))session.overflow=true;
    }

    public Frame poll(){return frames.poll();}
    public boolean overflowed(){return overflow;}
    @Override public void close(){if(active==this)active=null;}
}
