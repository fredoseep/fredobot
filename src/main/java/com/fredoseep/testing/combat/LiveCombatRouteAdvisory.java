package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.CombatNativeLaunch;
import com.fredoseep.combat.sandbox.CombatShadowWorker;
import com.fredoseep.combat.sandbox.CombatSnapshotCapture;
import com.fredoseep.combat.sandbox.CombatSnapshotIO;
import com.fredoseep.excutor.BotEngine;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.LiteralText;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Files;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** A manual, read-only route probe in the current single-player world. Never applies a plan. */
public final class LiveCombatRouteAdvisory {
    private static LiveCombatRouteAdvisory active;
    private final ClientWorld world;
    private final UUID player;
    private final Vec3d goal;
    private final UUID fixtureBlocker;
    private final Supplier<CompletableFuture<Map<String,Object>>> fixtureCapture;
    private final Consumer<String> phase;
    private final CompletableFuture<Map<String,Object>> completion=new CompletableFuture<>();
    private final long started=System.nanoTime();
    private GameMenuScreen pause;
    private long pauseStarted;
    private CompletableFuture<Map<String,Object>> capture,reply;
    private Map<String,Object> snapshot;
    private CombatPassageFixturePlanner planner;
    private CombatShadowWorker worker;
    private Map<String,Object> request;

    private LiveCombatRouteAdvisory(MinecraftClient client,Vec3d goal,
                                    Supplier<CompletableFuture<Map<String,Object>>> fixtureCapture,Consumer<String> phase,UUID fixtureBlocker){
        world=client.world;player=client.player.getUuid();this.goal=goal;
        this.fixtureCapture=fixtureCapture;this.phase=phase;this.fixtureBlocker=fixtureBlocker;
    }

    public static boolean isActive(){return active!=null;}

    public static void start(MinecraftClient client,Vec3d goal){
        begin(client,goal,null,ignored->{},null);
    }

    static CompletableFuture<Map<String,Object>> startFixture(MinecraftClient client,Vec3d goal,
                Supplier<CompletableFuture<Map<String,Object>>> capture,Consumer<String> phase){
        return startFixture(client,goal,capture,phase,null);
    }

    static CompletableFuture<Map<String,Object>> startFixture(MinecraftClient client,Vec3d goal,
                Supplier<CompletableFuture<Map<String,Object>>> capture,Consumer<String> phase,UUID blocker){
        return begin(client,goal,capture,phase,blocker).completion;
    }

    private static LiveCombatRouteAdvisory begin(MinecraftClient client,Vec3d goal,
                Supplier<CompletableFuture<Map<String,Object>>> capture,Consumer<String> phase,UUID fixtureBlocker){
        if(BotEngine.getInstance().isRunning())throw new IllegalArgumentException("请先停止机器人");
        if(active!=null)throw new IllegalArgumentException("已有路线旁路评估运行中");
        if(client.world==null || client.player==null || client.getServer()==null || client.getServer().isRemote())
            throw new IllegalArgumentException("仅支持未开放至局域网的单机存档");
        if(!Double.isFinite(goal.x) || !Double.isFinite(goal.y) || !Double.isFinite(goal.z)
                || Math.abs(goal.y-client.player.getY())>.12
                || goal.distanceTo(client.player.getPos())<2 || goal.distanceTo(client.player.getPos())>8)
            throw new IllegalArgumentException("目标须为同高度、距离 2–8 格的脚底坐标");
        active=new LiveCombatRouteAdvisory(client,goal,capture,phase,fixtureBlocker);
        say(client,"准备暂停并采集路线快照");
        return active;
    }

    public static void tick(MinecraftClient client){
        var job=active;
        if(job==null)return;
        try{job.advance(client);}
        catch(Exception failure){
            Throwable cause=failure;
            while(cause.getCause()!=null && cause instanceof java.util.concurrent.CompletionException)cause=cause.getCause();
            job.completion.completeExceptionally(cause);
            say(client,"评估未完成："+cause);
            job.finish(client);
        }
    }

    public static boolean stop(MinecraftClient client){
        if(active==null)return false;
        active.finish(client);
        say(client,"已停止评估");
        return true;
    }

    private void advance(MinecraftClient client)throws Exception{
        if(BotEngine.getInstance().isRunning() || client.world!=world || client.player==null || !player.equals(client.player.getUuid())){
            finish(client);return;
        }
        if(reply!=null){
            if(fixtureCapture!=null && client.currentScreen!=pause){finish(client);return;}
            if(!reply.isDone())return;
            var report=map(reply.join().get("objectiveRouteReport"));
            var dir=client.runDirectory.toPath().resolve("logs/fredobot-sandbox");
            Files.createDirectories(dir);
            var file=dir.resolve("route-shadow-latest.json");
            var context=map(snapshot.get("routeAdvisory"));
            boolean advanced=position(context.get("position")).squaredDistanceTo(client.player.getPos())>.04;
            var output=Map.<String,Object>of("mode","ADVISORY_ONLY","snapshotTick",snapshot.get("worldTick"),
                    "snapshotContext",context,"playerMovedSinceCapture",advanced,"request",request,
                    "search",planner.metrics(),"report",report);
            Files.write(file,CombatSnapshotIO.bytes(output));
            say(client,"快照 tick "+snapshot.get("worldTick")+"："
                    +("ROUTE_SELECTED".equals(report.get("status"))?report.get("selectedRoute")+" / "+report.get("selectedPush"):"未选出路线")
                    +"；仅建议，未执行。报告："+file.getFileName());
            completion.complete(output);
            finish(client);return;
        }
        if(System.nanoTime()-started>60_000_000_000L)throw new IllegalStateException("ADVISORY_PAUSED_PLANNING_LIMIT");
        if(pause==null){
            if(client.currentScreen!=null)return;
            pause=new GameMenuScreen(false);pauseStarted=System.nanoTime();client.openScreen(pause);return;
        }
        if(client.currentScreen!=pause){finish(client);return;}
        if(!client.isPaused() || System.nanoTime()-pauseStarted<250_000_000L)return;
        if(capture==null){
            capture=fixtureCapture==null?CombatSnapshotCapture.requestRouteAdvisory(client.getServer(),player):fixtureCapture.get();
            return;
        }
        if(!capture.isDone())return;
        if(planner==null){
            snapshot=capture.join();
            Vec3d start=position(map(snapshot.get("routeAdvisory")).get("position"));
            if(start.squaredDistanceTo(client.player.getPos())>.01 || Math.abs(goal.y-start.y)>.12)
                throw new IllegalStateException("ADVISORY_PLAYER_STATE_CHANGED_BEFORE_PLANNING");
            var blocker=fixtureBlocker==null?blocker(snapshot,start,goal):
                    ((List<?>)snapshot.get("actors")).stream().map(LiveCombatRouteAdvisory::map)
                    .filter(row->fixtureBlocker.toString().equals(row.get("uuid")))
                    .findFirst().map(row->CombatPassageFixturePlanner.bodyAt(position(row.get("position"))))
                    .orElseThrow(()->new IllegalStateException("ADVISORY_REPLAN_BLOCKER_MISSING"));
            if(fixtureBlocker!=null){
                var horizontal=new Vec3d(goal.x-start.x,0,goal.z-start.z);
                double along=blocker.getCenter().subtract(start).dotProduct(horizontal.normalize());
                if(along<=0 || along>=horizontal.length())
                    throw new IllegalStateException("ADVISORY_REPLAN_BLOCKER_BEYOND_SEGMENT");
            }
            planner=new CombatPassageFixturePlanner(client,start,goal,blocker,false);
            phase.accept("路线旁路：生成候选路线");
        }
        if(!planner.tick())return;
        var query=planner.request();
        request=query.encode();
        worker=CombatShadowWorker.forDodgeSweep(client.runDirectory.toPath(),CombatNativeLaunch.capture());
        reply=worker.objectiveRoutes(snapshot,query);
        phase.accept("路线旁路：后台回放 "+query.routes().size()+" 条候选路线");
        if(fixtureCapture==null){
            releasePause(client);
            say(client,"已恢复游戏，后台评估 "+query.routes().size()+" 条候选路线");
        }
    }

    private static Box blocker(Map<String,Object> snapshot,Vec3d start,Vec3d goal){
        Vec3d heading=goal.subtract(start);
        double length=Math.hypot(heading.x,heading.z), dx=heading.x/length,dz=heading.z/length;
        return ((List<?>)snapshot.get("actors")).stream().map(LiveCombatRouteAdvisory::map)
                .filter(a->"minecraft:skeleton".equals(a.get("type"))).map(a->position(a.get("position")))
                .filter(p->{double x=p.x-start.x,z=p.z-start.z,t=x*dx+z*dz;
                    return t>1.45 && t<length-.7 && Math.abs(x*dz-z*dx)<.85 && Math.abs(p.y-start.y)<.8;})
                .min(Comparator.comparingDouble(start::squaredDistanceTo)).map(CombatPassageFixturePlanner::bodyAt).orElse(null);
    }

    private void releasePause(MinecraftClient client){
        if(pause!=null && client.currentScreen==pause)client.openScreen(null);
        pause=null;
    }
    private void finish(MinecraftClient client){
        if(planner!=null)planner.close();
        if(capture!=null && !capture.isDone())capture.cancel(false);
        if(worker!=null)worker.close();
        completion.cancel(false);
        releasePause(client);
        if(active==this)active=null;
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> map(Object value){return (Map<String,Object>)value;}
    private static Vec3d position(Object value){
        var v=(List<?>)value;
        return new Vec3d(((Number)v.get(0)).doubleValue(),((Number)v.get(1)).doubleValue(),((Number)v.get(2)).doubleValue());
    }
    private static void say(MinecraftClient client,String message){
        if(client.player!=null)client.inGameHud.getChatHud().addMessage(new LiteralText("[Fredo 路线旁路] "+message));
    }
}
