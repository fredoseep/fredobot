package com.fredoseep.combat.sandbox;

import java.util.TreeMap;

import java.util.HashSet;

import java.util.Set;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns a separate JVM. All blocking process I/O runs off the Minecraft client/server thread.
 * A worker can validate multiple snapshots sequentially; timeout/failure closes it permanently. */
public final class CombatShadowWorker implements AutoCloseable {
    public static final int NATIVE_REQUEST_TIMEOUT_SECONDS=120;
    public static final int DODGE_REQUEST_TIMEOUT_SECONDS=600;
    private final Path runDirectory;
    private final Map<String,Object> nativeLaunch;
    private final boolean dodgeProcess;
    private final ExecutorService io=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"fredobot-shadow-io");t.setDaemon(true);return t;});
    private final AtomicBoolean busy=new AtomicBoolean();
    private Process process;
    private Path ownedWorldRoot;
    private Path replyFile;
    private volatile boolean closed;
    public CombatShadowWorker(Path runDirectory){this(runDirectory,null);}
    public CombatShadowWorker(Path runDirectory,Map<String,Object> nativeLaunch){this(runDirectory,nativeLaunch,false);}
    private CombatShadowWorker(Path runDirectory,Map<String,Object> nativeLaunch,boolean dodgeProcess){
        this.runDirectory=runDirectory.toAbsolutePath();this.nativeLaunch=nativeLaunch;this.dodgeProcess=dodgeProcess;
    }
    public static CombatShadowWorker forDodgeSweep(Path runDirectory,Map<String,Object> nativeLaunch){
        return new CombatShadowWorker(runDirectory,Objects.requireNonNull(nativeLaunch),true);
    }
    public CompletableFuture<Map<String,Object>> analyze(Map<String,Object> snapshot){
        return request(snapshot,false,null);
    }
    public CompletableFuture<Map<String,Object>> dodgeSweep(Map<String,Object> snapshot){
        if(!dodgeProcess)return CompletableFuture.failedFuture(new IOException("DODGE_SWEEP_REQUIRES_DEDICATED_WORKER"));
        return request(snapshot,true,null);
    }
    /** Accepts task coordinates and complete, ordered waypoint candidates from a path planner. */
    public CompletableFuture<Map<String,Object>> objectiveRoutes(Map<String,Object> snapshot,CombatObjectiveRoutes.Request routes){
        return request(snapshot,true,Objects.requireNonNull(routes).encode());
    }

    private CompletableFuture<Map<String,Object>> request(Map<String,Object> snapshot,boolean dodgeSweep,Map<String,Object> routes){
        if(dodgeSweep!=dodgeProcess)return CompletableFuture.failedFuture(new IOException("SHADOW_WRONG_WORKER_ROLE"));
        if(closed)return CompletableFuture.failedFuture(new IOException("SHADOW_CLOSED"));
        if(!busy.compareAndSet(false,true))return CompletableFuture.failedFuture(new IOException("SHADOW_BUSY"));
        String requestId=UUID.randomUUID().toString();long started=System.nanoTime();int timeoutSeconds=dodgeProcess?DODGE_REQUEST_TIMEOUT_SECONDS:nativeLaunch==null?8:NATIVE_REQUEST_TIMEOUT_SECONDS;
        CompletableFuture<Map<String,Object>> work;
        try{work=CompletableFuture.supplyAsync(()->{
            try{
                String hash=CombatSnapshotIO.hash(snapshot);
                if(routes!=null){
                    Files.deleteIfExists(runDirectory.resolve("logs/fredobot-sandbox").resolve(logName()));
                    Process worker=ensureStarted();
                    var reply=exchange(worker,snapshot,requestId,hash,null,routes);
                    verifyWorkerReply(reply,requestId,hash,worker.pid(),"SHADOW_OBJECTIVE_ROUTES_COMPLETE");
                    verifyObjectiveRoutes(reply,snapshot,routes);
                    recycleDodgeWorker(worker);
                    return reply;
                }
                if(dodgeSweep)return runDodgeBatches(snapshot,requestId,hash);
                Process worker=ensureStarted();
                var reply=exchange(worker,snapshot,requestId,hash,null,null);
                verify(reply,requestId,hash,snapshot,worker.pid());
                return reply;
            }catch(Exception error){if(nativeLaunch!=null && error instanceof IOException)throw new CompletionException(nativeIoFailure(requestId,error));throw new CompletionException(error);}
        },io);}catch(RuntimeException error){busy.set(false);return CompletableFuture.failedFuture(error);}
        return work.orTimeout(timeoutSeconds,TimeUnit.SECONDS).handle((result,error)->{
            if(error==null)return result;Throwable cause=error;while(cause instanceof CompletionException && cause.getCause()!=null)cause=cause.getCause();
            if(cause instanceof TimeoutException)throw new CompletionException(timeoutFailure(requestId,timeoutSeconds,started));
            throw new CompletionException(cause);
        }).whenComplete((result,error)->{if(error!=null)close();busy.set(false);});
    }
    private Map<String,Object> exchange(Process worker,Map<String,Object> snapshot,String id,String hash,Long seed,Map<String,Object> routes)throws Exception{
        Map<String,Object> request=new LinkedHashMap<>(Map.of("protocol",1,"operation","ANALYZE","id",id,"snapshot",snapshot,"expectedHash",hash));
        if(nativeLaunch!=null)request.put("nativeLaunch",nativeLaunch);
        if(seed!=null){
            request.put("dodgeSweepOnly",true);
            request.put("dodgeSweepSeed",seed);
        }
        if(routes!=null)request.put("objectiveRoutes",routes);
        CombatSandboxWire.write(worker.getOutputStream(),request);
        return nativeLaunch==null?CombatSandboxWire.read(worker.getInputStream()):awaitNativeReply(worker);
    }

    private Map<String,Object> runDodgeBatches(Map<String,Object> snapshot,String id,String hash)throws Exception{
        Path logs=runDirectory.resolve("logs/fredobot-sandbox");
        Files.createDirectories(logs);
        Files.deleteIfExists(logs.resolve(logName()));
        var reports=new ArrayList<Map<String,Object>>();
        var workerPids=new ArrayList<Long>();
        Map<String,Object> last=Map.of();
        for(long seed:CombatDodgeSweep.sampleSeeds()){
            Process worker=ensureStarted();
            last=exchange(worker,snapshot,id,hash,seed,null);
            verifyDodgeSweep(last,id,hash,snapshot,worker.pid(),seed);
            reports.add(castMap(last.get("dodgeSweepReport")));
            workerPids.add(worker.pid());
            recycleDodgeWorker(worker);
        }
        var sweep=CombatDodgeSweep.mergeSeedReports(reports);
        var reply=new LinkedHashMap<>(last);
        reply.put("workerPids",List.copyOf(workerPids));
        reply.put("dodgeSweepReport",sweep);
        reply.put("dodgeSweepReportHash",CombatSnapshotIO.hash(sweep));
        verifyDodgeSweepReport(reply,snapshot);
        return Map.copyOf(reply);
    }

    /** Wait for the current heap to disappear before starting the next one, off the game thread. */
    private void recycleDodgeWorker(Process worker)throws InterruptedException,IOException{
        worker.destroyForcibly();
        worker.waitFor();
        Path root;
        synchronized(this){
            if(closed)throw new IOException("SHADOW_CLOSED");
            root=ownedWorldRoot;
            process=null;
            ownedWorldRoot=null;
            replyFile=null;
        }
        if(root!=null)cleanOwnedWorldRoot(root);
    }

    /** Read at most 32 KiB, and never attribute a previous request's stage to this timeout. */
    private IOException timeoutFailure(String requestId,int budgetSeconds,long started){
        return new IOException("SHADOW_WORKER_TIMEOUT budgetSeconds="+budgetSeconds+" elapsedMs="+TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)+" "+requestPhase(requestId));
    }
    private String logName(){
        return dodgeProcess?"native-dodge-worker-latest.log":nativeLaunch==null?"worker-latest.log":"native-worker-latest.log";
    }
    private String requestPhase(String requestId){
        Path log=runDirectory.resolve("logs/fredobot-sandbox").resolve(logName());String last="NO_STAGE_FOR_CURRENT_REQUEST";
        try(RandomAccessFile file=new RandomAccessFile(log.toFile(),"r")){
            int count=(int)Math.min(file.length(),32768);byte[] bytes=new byte[count];file.seek(file.length()-count);file.readFully(bytes);
            for(String line:new String(bytes,StandardCharsets.UTF_8).split("\\R"))if(line.contains("[FredoShadowPhase]") && line.contains("id="+requestId+" "))last=line.substring(line.indexOf("[FredoShadowPhase]"));
        }catch(IOException unreadable){last+=" logRead="+unreadable.getClass().getSimpleName();}
        return "lastPhase={"+last+"} log="+log;
    }
    private synchronized Process ensureStarted()throws Exception{
        if(closed)throw new IOException("SHADOW_CLOSED");if(process!=null)return process;
        Path executable=Path.of(System.getProperty("java.home"),"bin","java");if(!Files.isRegularFile(executable))executable=executable.resolveSibling("java.exe");
        List<String> locations=new ArrayList<>();
        for(Class<?> type:List.of(CombatShadowMain.class,CombatSandboxWire.class,CombatSnapshotBindings.class,CombatSnapshotIO.class,CombatNativeBootstrap.class)){
            var source=type.getProtectionDomain().getCodeSource();if(source==null)throw new IOException("SHADOW_CODE_SOURCE_MISSING");
            String location=Path.of(source.getLocation().toURI()).toAbsolutePath().toString();if(!locations.contains(location))locations.add(location);
        }
        if(nativeLaunch!=null){
            if(!(nativeLaunch.get("classpath") instanceof List<?> extra))throw new IOException("NATIVE_CLASSPATH_MISSING");
            for(Object entry:extra){if(!(entry instanceof String path) || !Files.exists(Path.of(path)))throw new IOException("NATIVE_CLASSPATH_INVALID");if(!locations.contains(path))locations.add(path);}
        }
        Path logs=runDirectory.resolve("logs/fredobot-sandbox");Files.createDirectories(logs);
        List<String> command=new ArrayList<>(List.of(executable.toString(),dodgeProcess?"-Xmx1536m":nativeLaunch==null?"-Xmx256m":"-Xmx768m","-XX:+ExitOnOutOfMemoryError"));
        Path working=runDirectory;
        if(nativeLaunch!=null){
            working=runDirectory.resolve("fredobot-sandbox/native-runtime");Files.createDirectories(working);
            // Graal/JVMCI-compiled stream code crashed the owned child VM (SIGSEGV).
            // Change only this worker; do not modify the game's launch configuration.
            command.add("-XX:+UnlockExperimentalVMOptions");command.add("-XX:-UseJVMCICompiler");
            command.add("-XX:-CreateCoredumpOnCrash");
            Path fatalLog=logs.resolve(dodgeProcess?"dodge-jvm-error.log":"native-jvm-error.log");Files.deleteIfExists(fatalLog);
            command.add("-XX:ErrorFile="+fatalLog);

            Path worldRoots=working.resolve("worlds");Files.createDirectories(worldRoots);ownedWorldRoot=Files.createTempDirectory(worldRoots,"worker-");
            command.add("-Dfredobot.shadow.worldRoot="+ownedWorldRoot);
            replyFile=ownedWorldRoot.resolve("reply.frame");command.add("-Dfredobot.shadow.replyFile="+replyFile);
            command.add("--add-opens=java.base/java.util=ALL-UNNAMED");
            command.add(ReadOnlyPredicateComposition.VM_ARGUMENT);
            command.add("-Dfredobot.shadow.native=true");command.add("-Djava.awt.headless=true");
            if(!(nativeLaunch.get("properties") instanceof Map<?,?> properties))throw new IOException("NATIVE_PROPERTIES_MISSING");
            for(var entry:properties.entrySet()){
                if(!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value) || !List.of("fabric.development","fabric.remapClasspathFile","fabric.classPathGroups","fabric.gameJarPath","fabric.gameJarPath.client","fabric.gameJarPath.server").contains(key))throw new IOException("NATIVE_PROPERTY_NOT_ALLOWED");
                command.add("-D"+key+"="+value);
            }
        }
        command.addAll(List.of("-cp",String.join(File.pathSeparator,locations),nativeLaunch==null?CombatShadowMain.class.getName():CombatNativeBootstrap.class.getName()));
        ProcessBuilder builder=new ProcessBuilder(command);
        // Ignore inherited JVM injection options; native bootstrap will need an explicit launch manifest.
        builder.environment().remove("JAVA_TOOL_OPTIONS");builder.environment().remove("JDK_JAVA_OPTIONS");builder.environment().remove("_JAVA_OPTIONS");
        if(nativeLaunch!=null)builder.redirectErrorStream(true).redirectOutput(dodgeProcess
                ?ProcessBuilder.Redirect.appendTo(logs.resolve(logName()).toFile())
                :ProcessBuilder.Redirect.to(logs.resolve(logName()).toFile()));
        else builder.redirectError(logs.resolve("worker-latest.log").toFile());
        builder.directory(working.toFile());process=builder.start();return process;
    }
    private Map<String,Object> awaitNativeReply(Process worker)throws Exception{
        while(!Files.isRegularFile(replyFile)){
            if(!worker.isAlive())throw new IOException("SHADOW_WORKER_EXITED exitCode="+worker.exitValue());
            if(closed || Thread.currentThread().isInterrupted())throw new IOException("SHADOW_WORKER_CLOSED_WAITING_REPLY");
            Thread.sleep(10);
        }
        // The writer publishes only a complete bounded frame, then the parent consumes it once.
        try(var input=Files.newInputStream(replyFile)){Map<String,Object> reply=CombatSandboxWire.read(input);if(input.read()!=-1)throw new IOException("SHADOW_REPLY_TRAILING_BYTES");return reply;}
        finally{Files.deleteIfExists(replyFile);}
    }
    private IOException nativeIoFailure(String id,Exception cause){
        String exit=process==null?"NOT_STARTED":process.isAlive()?"RUNNING":Integer.toString(process.exitValue());
        String phase=requestPhase(id);
        Path log=runDirectory.resolve("logs/fredobot-sandbox").resolve(logName());String tail="";
        try(RandomAccessFile file=new RandomAccessFile(log.toFile(),"r")){int length=(int)Math.min(4096,file.length());byte[] bytes=new byte[length];file.seek(file.length()-length);file.readFully(bytes);tail=new String(bytes,StandardCharsets.UTF_8).replace('\n',' ').replace('\r',' ');}catch(IOException ignored){}
        return new IOException("SHADOW_NATIVE_IO_ERROR request="+id+" exitCode="+exit+" cause={"+cause+"} diagnostics={"+phase+"} logTail={"+tail+"}",cause);
    }
    private void verifyDodgeSweep(Map<String,Object> reply,String id,String hash,Map<String,Object> snapshot,long pid,long seed)throws IOException{
        verifyWorkerReply(reply,id,hash,pid,"SHADOW_DODGE_SWEEP_COMPLETE");
        verifyDodgeSweepReport(reply,snapshot,List.of(seed));
    }

    private void verifyWorkerReply(Map<String,Object> reply,String id,String hash,long pid,String status)throws IOException{
        if(!(reply.get("protocol") instanceof Number version) || version.intValue()!=1 || !id.equals(reply.get("id"))
                || !status.equals(reply.get("status")) || !hash.equals(reply.get("snapshotHash"))
                || !(reply.get("workerPid") instanceof Number workerPid) || workerPid.longValue()!=pid || pid==ProcessHandle.current().pid()
                || !CombatSnapshotIO.hash(castMap(nativeLaunch.get("expected"))).equals(reply.get("nativeFingerprintHash")))
            throw new IOException("SHADOW_WORKER_RESPONSE expected="+status+" "+reply.get("error"));
    }

    public static void verifyObjectiveRoutes(Map<String,Object> reply,Map<String,Object> snapshot,Map<String,Object> request)throws IOException{
        var report=castMap(reply.get("objectiveRouteReport"));
        var initial=castMap(castMap(snapshot.get("observedMobTrace")).get("initial"));
        if(!CombatObjectiveRoutes.SCHEMA.equals(report.get("schema")) || !"PASSAGE_ONLY".equals(report.get("attackPolicy"))
                || !Objects.equals(request.get("profile"),report.get("profile"))
                || !CombatSnapshotIO.hash(report).equals(reply.get("objectiveRouteReportHash"))
                || !CombatSnapshotIO.hash(initial).equals(report.get("initialHash"))
                || !CombatSnapshotIO.hash(request).equals(report.get("requestHash")))
            throw new IOException("OBJECTIVE_ROUTE_REPORT_IDENTITY");
        var cases=CombatObjectiveRoutes.trialCases(CombatObjectiveRoutes.Request.decode(request));
        var seeds=CombatDodgeSweep.sampleSeeds();
        if(!(report.get("candidates") instanceof List<?> rows) || rows.size()!=cases.size()
                || !seeds.equals(report.get("sharedSampleSeeds"))
                || !isInteger(report.get("horizonTicks"),CombatDodgeSweep.HORIZON_TICKS))throw new IOException("OBJECTIVE_ROUTE_COVERAGE");
        List<Map<String,Object>> checked=new ArrayList<>();
        for(int i=0;i<rows.size();i++){
            var row=castMap(rows.get(i));
            var trialCase=cases.get(i);
            String route=trialCase.route().id(),mode=trialCase.push().name();
            if(!route.equals(row.get("route")) || !mode.equals(row.get("push"))
                    || !(row.get("samples") instanceof List<?> samples) || samples.size()!=seeds.size())
                throw new IOException("OBJECTIVE_ROUTE_COVERAGE "+route+"/"+mode);
            List<Map<String,Object>> decoded=new ArrayList<>();
            for(int j=0;j<samples.size();j++){
                var sample=castMap(samples.get(j));
                if(!isInteger(sample.get("seed"),seeds.get(j)))throw new IOException("OBJECTIVE_ROUTE_SEED");
                if(!(sample.get("loss") instanceof Number loss) || !Double.isFinite(loss.doubleValue()) || loss.doubleValue()<0
                        || !(sample.get("pushAttempts") instanceof List<?> attempts) || attempts.size()>4
                        || ("NONE".equals(mode) && !attempts.isEmpty()))throw new IOException("OBJECTIVE_ROUTE_SAMPLE");
                if(!List.of("ARRIVED","DIED","NOT_REACHED_IN_WINDOW").contains(sample.get("status")))
                    throw new IOException("OBJECTIVE_ROUTE_SAMPLE_STATUS");
                long step=integer(sample,"arrivalStep");
                if("ARRIVED".equals(sample.get("status"))?(step<1 || step>CombatDodgeSweep.HORIZON_TICKS):step!=-1)
                    throw new IOException("OBJECTIVE_ROUTE_INVALID_ARRIVAL");
                for(Object attempt:attempts){
                    var push=castMap(attempt);
                    if(!(push.get("horizontalImpulse") instanceof Number impulse) || !Double.isFinite(impulse.doubleValue()) || impulse.doubleValue()<0
                            || !(push.get("targetTravelThisTick") instanceof List<?> travel) || travel.size()!=3)
                        throw new IOException("OBJECTIVE_ROUTE_PUSH_DATA");
                }
                decoded.add(sample);
            }
            var scored=CombatObjectiveRoutes.candidate(route,mode,decoded);
            if(!CombatSnapshotIO.hash(scored).equals(CombatSnapshotIO.hash(row)))throw new IOException("OBJECTIVE_ROUTE_SCORE");
            checked.add(scored);
        }
        var best=CombatObjectiveRoutes.select(checked);
        if(!best.getOrDefault("route","").equals(report.get("selectedRoute"))
                || !best.getOrDefault("push","").equals(report.get("selectedPush"))
                || !(best.isEmpty()?"NO_VIABLE_ROUTE_IN_WINDOW":"ROUTE_SELECTED").equals(report.get("status")))
            throw new IOException("OBJECTIVE_ROUTE_RANKING");
    }

    /** Validate the decoded payload; process identity and snapshot ownership are checked separately. */
    public static void verifyDodgeSweepReport(Map<String,Object> reply,Map<String,Object> snapshot)throws IOException{
        verifyDodgeSweepReport(reply,snapshot,CombatDodgeSweep.sampleSeeds());
    }

    private static void verifyDodgeSweepReport(Map<String,Object> reply,Map<String,Object> snapshot,List<Long> seeds)throws IOException{
        var sweep=castMap(reply.get("dodgeSweepReport"));
        var checkpoint=castMap(snapshot.get("observedMobTrace"));
        if(!CombatDodgeSweep.REPORT_SCHEMA.equals(sweep.get("schema")))
            throw dodgeMismatch("schema="+sweep.get("schema"));
        if(!CombatSnapshotIO.hash(sweep).equals(reply.get("dodgeSweepReportHash")))throw dodgeMismatch("report hash");
        if(!CombatSnapshotIO.hash(castMap(checkpoint.get("initial"))).equals(sweep.get("initialHash")))
            throw dodgeMismatch("initial snapshot hash");
        if(!isInteger(sweep.get("futureObservationInputs"),0))throw dodgeMismatch("future observation inputs");
        if(!isInteger(sweep.get("horizonTicks"),CombatDodgeSweep.HORIZON_TICKS))throw dodgeMismatch("horizon");

        if(!isInteger(sweep.get("samplesPerAction"),seeds.size())
                || !(sweep.get("sharedSampleSeeds") instanceof List<?> shared) || shared.size()!=seeds.size())
            throw dodgeMismatch("seed count");
        for(int n=0;n<seeds.size();n++)if(!isInteger(shared.get(n),seeds.get(n)))throw dodgeMismatch("shared seed at "+n);

        var expected=CombatDodgeSweep.actionPolicies();
        var branchPlans=CombatDodgeSweep.branchPlans();
        if(!(sweep.get("candidates") instanceof List<?> candidates) || candidates.size()!=expected.size())
            throw dodgeMismatch("candidate count: expected "+expected.size()+", got "+
                    (sweep.get("candidates") instanceof List<?> rows?rows.size():"no list"));
        var seen=new HashSet<String>();
        for(Object raw:candidates){
            var row=castMap(raw);
            if(!(row.get("action") instanceof String name) || !expected.containsKey(name)
                    || !expected.get(name).equals(row.get("inputPolicy")) || !seen.add(name))
                throw dodgeMismatch("unexpected or repeated candidate: "+row.get("action"));
            if(!branchPlans.get(name).equals(row.get("branchPlan")))throw dodgeMismatch("branch plan "+name);
            if(!(row.get("samples") instanceof List<?> samples) || samples.size()!=seeds.size())
                throw dodgeMismatch("sample count for "+name);
            for(int n=0;n<seeds.size();n++){
                var sample=castMap(samples.get(n));
                if(!isInteger(sample.get("seed"),seeds.get(n)))throw dodgeMismatch("sample seed for "+name+" at "+n);
                if(!(sample.get("arrowTimeline") instanceof List<?> arrows)
                        || !isInteger(sample.get("arrowBirths"),arrows.size()))
                    throw dodgeMismatch("arrow timeline coverage for "+name+" at "+n);
                long hits=0;
                for(Object entry:arrows){
                    if(!(castMap(entry).get("acceptedHits") instanceof List<?> arrowHits))
                        throw dodgeMismatch("missing per-arrow hit list for "+name+" at "+n);
                    hits+=arrowHits.size();
                }
                if(!isInteger(sample.get("acceptedHits"),hits))
                    throw dodgeMismatch("arrow hit coverage for "+name+" at "+n);
            }
        }
    }

    private static boolean isInteger(Object value,long expected){
        return (value instanceof Integer || value instanceof Long) && ((Number)value).longValue()==expected;
    }

    private static IOException dodgeMismatch(String details){
        return new IOException("DODGE_SWEEP_REPORT_MISMATCH: "+details);
    }

    private void verify(Map<String,Object> reply,String id,String hash,Map<String,Object> snapshot,long pid)throws IOException{
        if(!(reply.get("protocol") instanceof Number protocol) || protocol.longValue()!=1 || !id.equals(reply.get("id")))throw new IOException("SHADOW_RESPONSE_MISMATCH");
        if(!(nativeLaunch==null?"WORKER_SNAPSHOT_VALIDATED":"SHADOW_OBSERVED_MOB_SEQUENCE_VALIDATED").equals(reply.get("status")))throw new IOException("SHADOW_WORKER_ERROR "+reply.get("error"));
        if(!hash.equals(reply.get("snapshotHash")) || !(reply.get("workerPid") instanceof Number workerPid) || workerPid.longValue()!=pid || pid==ProcessHandle.current().pid())throw new IOException("SHADOW_IDENTITY_OR_HASH_MISMATCH");
        if(!(reply.get("actorCount") instanceof Number count) || !(snapshot.get("actors") instanceof List<?> actors) || count.longValue()!=actors.size() || !(reply.get("worldTick") instanceof Number tick) || !(snapshot.get("worldTick") instanceof Number expectedTick) || tick.longValue()!=expectedTick.longValue())throw new IOException("SHADOW_SNAPSHOT_METADATA_MISMATCH");
        if(!Boolean.valueOf(nativeLaunch!=null).equals(reply.get("nativeRuntimeLoaded")) || !Boolean.FALSE.equals(reply.get("nativeReplayReady")))throw new IOException("SHADOW_UNEXPECTED_NATIVE_STATUS");
        if(nativeLaunch!=null && (!CombatSnapshotIO.hash(castMap(nativeLaunch.get("expected"))).equals(reply.get("nativeFingerprintHash")) || !reply.get("nativeFingerprintHash").equals(CombatSnapshotIO.hash(castMap(reply.get("nativeFingerprint")))) || !Boolean.TRUE.equals(reply.get("worldInitialized")) || !Boolean.FALSE.equals(reply.get("snapshotRestored"))))throw new IOException("NATIVE_FINGERPRINT_RESPONSE_MISMATCH");
        if(nativeLaunch!=null && (!Boolean.TRUE.equals(reply.get("terrainViewInitialized")) || !Boolean.TRUE.equals(reply.get("terrainVerified")) || !CombatSnapshotIO.hash(castMap(snapshot.get("terrainFingerprint"))).equals(reply.get("terrainFingerprintHash")) || !reply.get("terrainFingerprintHash").equals(CombatSnapshotIO.hash(castMap(reply.get("terrainFingerprint"))))))throw new IOException("SHADOW_TERRAIN_RESPONSE_MISMATCH");
        if(nativeLaunch!=null){
            Map<String,Object> actorReport=castMap(reply.get("actorBaseReport"));
            List<Object> expectedBases=new ArrayList<>();for(Object actor:actors)expectedBases.add(castMap(actor).get("base"));
            if(!Boolean.TRUE.equals(actorReport.get("equipmentRestored")) || !Boolean.TRUE.equals(actorReport.get("inventoryRestored")) || !Boolean.TRUE.equals(actorReport.get("attributeProjectionVerified")) || !CombatSnapshotIO.hash(Map.of("actors",expectedBases)).equals(actorReport.get("projectionHash")) || !Boolean.TRUE.equals(reply.get("actorBaseVerified")) || !CombatSnapshotIO.hash(actorReport).equals(reply.get("actorBaseReportHash")) || !Boolean.TRUE.equals(actorReport.get("baseRoundtripVerified")) || !Boolean.TRUE.equals(actorReport.get("allActorsBoundToShadowWorld")) || !Boolean.TRUE.equals(actorReport.get("allMobAiDisabled")) || !Boolean.FALSE.equals(actorReport.get("aiStateRestored")) || !Boolean.TRUE.equals(actorReport.get("registeredInWorld")) || !(actorReport.get("actorCount") instanceof Number restored) || restored.intValue()!=actors.size() || !(actorReport.get("restoredActorTicks") instanceof Number actorTicks) || actorTicks.intValue()!=0)throw new IOException("SHADOW_ACTOR_BASE_REPORT_MISMATCH");
            Map<String,Object> indexReport=castMap(reply.get("actorIndexReport"));
            long expectedPlayers=expectedBases.stream().filter(base->base instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("player"))).count();
            if(!(indexReport.get("serverPlayerCount") instanceof Number indexedPlayers) || indexedPlayers.longValue()!=expectedPlayers || !(actorReport.get("serverPlayerCount") instanceof Number restoredPlayers) || restoredPlayers.longValue()!=expectedPlayers || !(actorReport.get("playerProxyCount") instanceof Number proxies) || proxies.intValue()!=0 || !CombatSnapshotIO.hash(indexReport).equals(reply.get("actorIndexReportHash")) || !Boolean.TRUE.equals(indexReport.get("registeredInWorld")) || !Boolean.TRUE.equals(indexReport.get("cleanupVerified")) || !Boolean.TRUE.equals(indexReport.get("entityRefQueriesVerified")) || !Boolean.TRUE.equals(indexReport.get("uuidQueriesVerified")) || !Boolean.TRUE.equals(indexReport.get("entityIdQueriesVerified")) || !Boolean.TRUE.equals(indexReport.get("spatialQueriesVerified")) || !Boolean.TRUE.equals(indexReport.get("playerManagerQueriesVerified")) || !Boolean.FALSE.equals(indexReport.get("networkChannelPresent")) || !Boolean.TRUE.equals(indexReport.get("outboundPacketSink")) || !actorReport.get("projectionHash").equals(indexReport.get("projectionHash")) || !(indexReport.get("actorCount") instanceof Number indexed) || indexed.intValue()!=actors.size() || !(indexReport.get("restoredActorTicks") instanceof Number indexTicks) || indexTicks.intValue()!=0)throw new IOException("SHADOW_ACTOR_INDEX_REPORT_MISMATCH");
            Map<String,Object> callbackContract=castMap(castMap(reply.get("worldReport")).get("callbackContractReport"));
            if(!Boolean.TRUE.equals(callbackContract.get("fixtureOnly")) || !Boolean.TRUE.equals(callbackContract.get("vanillaContractsVerified")) || !Boolean.FALSE.equals(callbackContract.get("sourceCallbackSemanticsVerified")) || !(callbackContract.get("fixtureCallbackCalls") instanceof Number fixtureCalls) || fixtureCalls.intValue()!=14 || !(callbackContract.get("profilerSuppliersChecked") instanceof Number profilerCount) || profilerCount.intValue()!=2 || !(callbackContract.get("sourceCallbacksExecuted") instanceof Number sourceCalls) || sourceCalls.intValue()!=0 || !(callbackContract.get("restoredActorTicks") instanceof Number fixtureTicks) || fixtureTicks.intValue()!=0)throw new IOException("SHADOW_CALLBACK_CONTRACT_REPORT_MISMATCH");
            verifyMovementReport(reply,snapshot);
            verifyArrowImpactReport(reply,snapshot);
            verifyArrowStepReport(reply,snapshot);
            verifyArrowLaunchReport(reply,snapshot);
            verifyTickTrial(reply,snapshot,expectedBases);
            Map<String,Object> goalReport=castMap(reply.get("goalStateReport"));long expectedMobs=expectedBases.stream().filter(base->base instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("mob"))).count();
            if(!CombatSnapshotIO.hash(goalReport).equals(reply.get("goalStateReportHash")) || !Boolean.TRUE.equals(goalReport.get("goalScalarProjectionVerified")) || !Boolean.TRUE.equals(goalReport.get("selectorControlsVerified")) || !Boolean.TRUE.equals(goalReport.get("selectorGoalOrderVerified")) || !Boolean.FALSE.equals(goalReport.get("callbackSemanticsVerified")) || !Boolean.FALSE.equals(goalReport.get("aiStateRestored")) || !(goalReport.get("restoredActorTicks") instanceof Number goalTicks) || goalTicks.intValue()!=0 || !(goalReport.get("mobCount") instanceof Number goalMobs) || goalMobs.longValue()!=expectedMobs || !(goalReport.get("selectorCount") instanceof Number selectorCount) || selectorCount.longValue()!=expectedMobs*2)throw new IOException("SHADOW_GOAL_STATE_REPORT_MISMATCH");
            Map<String,Object> callbackReport=castMap(goalReport.get("callbackCaptureReport"));
            if(!Boolean.TRUE.equals(callbackReport.get("readableCaptureProjectionVerified")) || !Boolean.FALSE.equals(callbackReport.get("sourceCallbackSemanticsVerified")) || !(callbackReport.get("sourceCallbacksExecuted") instanceof Number captureCalls) || captureCalls.intValue()!=0 || !(callbackReport.get("restoredActorTicks") instanceof Number captureTicks) || captureTicks.intValue()!=0 || !(callbackReport.get("callbackSlotsChecked") instanceof Number captureSlots) || !(goalReport.get("nativeCallbackSlotsRetained") instanceof Number retainedSlots) || captureSlots.intValue()!=retainedSlots.intValue() || !(callbackReport.get("pending") instanceof List<?> capturePending) || capturePending.stream().anyMatch(v->!(v instanceof Map<?,?> m) || !"OPAQUE_JDK_CALLBACK".equals(m.get("reason"))))throw new IOException("SHADOW_CALLBACK_CAPTURE_REPORT_MISMATCH");

            if(!Boolean.TRUE.equals(callbackReport.get("allCaptureSlotsVerified")) || !(callbackReport.get("opaqueJdkCallbacks") instanceof Number opaqueCount) || opaqueCount.intValue()!=0 || !(callbackReport.get("jdkCompositionsVerified") instanceof Number compositionCount) || compositionCount.intValue()<0)throw new IOException("SHADOW_PREDICATE_COMPOSITION_REPORT_MISMATCH");

            Map<String,Object> damageReport=castMap(reply.get("damageStateReport"));
            long damageLiving=expectedBases.stream().filter(base->base instanceof Map<?,?> m && m.containsKey("health")).count();
            if(!CombatSnapshotIO.hash(damageReport).equals(reply.get("damageStateReportHash")) || !Boolean.TRUE.equals(damageReport.get("supportedProjectionVerified")) || !Boolean.FALSE.equals(damageReport.get("aiStateRestored")) || !(damageReport.get("livingCount") instanceof Number damageCount) || damageCount.longValue()!=damageLiving || !(damageReport.get("actorsRestored") instanceof Number damageRestored) || !(damageReport.get("pending") instanceof List<?> damagePending) || damageRestored.longValue()+damagePending.size()!=damageLiving || !(damageReport.get("historyEntityClonesCreated") instanceof Number historyClones) || historyClones.intValue()<0 || historyClones.intValue()>256 || !(damageReport.get("sourceCallbacksExecuted") instanceof Number damageCallbacks) || damageCallbacks.intValue()!=0 || !(damageReport.get("damageHooksInvoked") instanceof Number damageHooks) || damageHooks.intValue()!=0 || !(damageReport.get("restoredActorTicks") instanceof Number damageTicks) || damageTicks.intValue()!=0 || !Boolean.valueOf(damagePending.isEmpty()).equals(damageReport.get("allActorDamageProjectionsRestored")))throw new IOException("SHADOW_DAMAGE_STATE_REPORT_MISMATCH");
            if(!Boolean.TRUE.equals(damageReport.get("historicalArrowsUnregistered")) || !Boolean.TRUE.equals(damageReport.get("historicalArrowProjectionVerified")) || !Boolean.FALSE.equals(damageReport.get("fullHistoricalEntityStateRestored")) || !(damageReport.get("historicalArrowTicks") instanceof Number historyTicks) || historyTicks.intValue()!=0 || !(damageReport.get("historicalArrowProjections") instanceof List<?> historyProjections) || historyProjections.size()!=historyClones.intValue())throw new IOException("SHADOW_HISTORICAL_ARROW_REPORT_MISMATCH");
            Map<String,Object> expectedHistory=new TreeMap<>();
            List<Object> expectedDamage=new ArrayList<>();Set<String> deferredDamage=new HashSet<>();
            for(Object item:damagePending){Map<String,Object> pendingDamage=castMap(item);if(!(pendingDamage.get("uuid") instanceof String damageId) || !deferredDamage.add(damageId) || !"DEFER_ENTIRE_ACTOR_DAMAGE_STATE".equals(pendingDamage.get("policy")) || !(pendingDamage.get("reasons") instanceof List<?> reasons) || reasons.isEmpty())throw new IOException("SHADOW_DAMAGE_PENDING_MISMATCH");}
            for(Object item:actors){Map<String,Object> actor=castMap(item);if(!castMap(actor.get("base")).containsKey("health"))continue;if(deferredDamage.remove(actor.get("uuid")))continue;Map<String,Object> sourceDamage=castMap(actor.get("damage"));
                for(Object dependency:(List<?>)sourceDamage.get("dependencies")){Map<String,Object> descriptor=castMap(dependency);if(Boolean.FALSE.equals(descriptor.get("registeredInSourceWorld")) && descriptor.get("historicalArrow") instanceof Map<?,?> arrow){Object prior=expectedHistory.put((String)descriptor.get("uuid"),arrow);if(prior!=null && !CombatSnapshotIO.hash(castMap(prior)).equals(CombatSnapshotIO.hash(castMap(arrow))))throw new IOException("SHADOW_HISTORICAL_ARROW_SOURCE_CONFLICT");}}
                Map<String,Object> projection=new TreeMap<>(sourceDamage);projection.remove("dependencies");expectedDamage.add(Map.of("uuid",actor.get("uuid"),"damage",projection));}
            if(!deferredDamage.isEmpty() || !CombatSnapshotIO.hash(Map.of("actors",expectedDamage)).equals(damageReport.get("projectionHash")))throw new IOException("SHADOW_DAMAGE_PROJECTION_MISMATCH");

            if(!CombatSnapshotIO.hash(Map.of("arrows",new ArrayList<>(expectedHistory.values()))).equals(CombatSnapshotIO.hash(Map.of("arrows",historyProjections))))throw new IOException("SHADOW_HISTORICAL_ARROW_PROJECTION_MISMATCH");

            Map<String,Object> brain=castMap(reply.get("brainStateReport"));
            if(!CombatSnapshotIO.hash(brain).equals(reply.get("brainStateReportHash")) || !"fredobot-brain-state/1".equals(brain.get("schema")) || !"EMPTY_MEMORY_SENSOR_TASK_PROFILE".equals(brain.get("supportedProfile")) || !Boolean.TRUE.equals(brain.get("emptyProfileVerified")) || !Boolean.TRUE.equals(brain.get("activityProjectionVerified")) || !Boolean.TRUE.equals(brain.get("scheduleProjectionVerified")) || !Boolean.TRUE.equals(brain.get("codecCaptureProjectionVerified")) || !Boolean.FALSE.equals(brain.get("globalSchedulesModified")) || !Boolean.FALSE.equals(brain.get("fullBrainStateRestored")) || !Boolean.FALSE.equals(brain.get("aiStateRestored")) || !Boolean.FALSE.equals(brain.get("codecSupplierSemanticsVerified")) || !Boolean.FALSE.equals(brain.get("codecDiagnosticNamesRestored")) || !(brain.get("livingCount") instanceof Number brainLiving) || brainLiving.longValue()!=damageLiving || !(brain.get("sourceCallbacksExecuted") instanceof Number brainCalls) || brainCalls.intValue()!=0 || !(brain.get("snapshotCodecCalls") instanceof Number codecCalls) || codecCalls.intValue()!=0 || !(brain.get("restoredActorTicks") instanceof Number brainTicks) || brainTicks.intValue()!=0)throw new IOException("SHADOW_BRAIN_STATE_REPORT_MISMATCH");
            Map<String,Object> brainCaptures=castMap(brain.get("callbackCaptureReport"));
            if(!Boolean.TRUE.equals(brainCaptures.get("allCaptureSlotsVerified")) || !Boolean.FALSE.equals(brainCaptures.get("sourceCallbackSemanticsVerified")) || !(brainCaptures.get("callbackSlotsChecked") instanceof Number brainSlots) || brainSlots.longValue()!=damageLiving || !(brainCaptures.get("pending") instanceof List<?> brainPending) || !brainPending.isEmpty())throw new IOException("SHADOW_BRAIN_CODEC_CAPTURE_REPORT_MISMATCH");
            Map<String,Object> attributeRuntime=castMap(reply.get("attributeRuntimeReport"));
            if(!CombatSnapshotIO.hash(attributeRuntime).equals(reply.get("attributeRuntimeReportHash")) || !Boolean.TRUE.equals(attributeRuntime.get("cacheProjectionVerified")) || !Boolean.TRUE.equals(attributeRuntime.get("trackedMembershipVerified")) || !Boolean.TRUE.equals(attributeRuntime.get("constantNameProjectionVerified")) || !Boolean.TRUE.equals(attributeRuntime.get("jobLocalFallbackSharingVerified")) || !Boolean.FALSE.equals(attributeRuntime.get("globalDefaultsModified")) || !Boolean.FALSE.equals(attributeRuntime.get("trackedIterationOrderRestored")) || !Boolean.FALSE.equals(attributeRuntime.get("fullAttributeRuntimeRestored")) || !Boolean.FALSE.equals(attributeRuntime.get("aiStateRestored")) || !(attributeRuntime.get("livingCount") instanceof Number runtimeLiving) || runtimeLiving.longValue()!=damageLiving || !(attributeRuntime.get("sourceCallbacksExecuted") instanceof Number runtimeCalls) || runtimeCalls.intValue()!=0 || !(attributeRuntime.get("restoredActorTicks") instanceof Number runtimeTicks) || runtimeTicks.intValue()!=0)throw new IOException("SHADOW_ATTRIBUTE_RUNTIME_REPORT_MISMATCH");

            Map<String,Object> attributeCallbacks=castMap(reply.get("attributeCallbackReport"));long expectedCustom=0,expectedFallback=0;
            for(Object raw:expectedBases){Map<String,Object> base=castMap(raw);if(!base.containsKey("health"))continue;Map<String,Object> attributes=castMap(castMap(base.get("loadout")).get("attributes"));expectedFallback+=attributes.size();for(Object value:attributes.values())if(Boolean.TRUE.equals(castMap(value).get("custom")))expectedCustom++;}
            if(!CombatSnapshotIO.hash(attributeCallbacks).equals(reply.get("attributeCallbackReportHash")) || !Boolean.TRUE.equals(attributeCallbacks.get("containerBindingsVerified")) || !Boolean.TRUE.equals(attributeCallbacks.get("frozenBuilderBindingsVerified")) || !Boolean.FALSE.equals(attributeCallbacks.get("modifierNameSuppliersVerified")) || !Boolean.FALSE.equals(attributeCallbacks.get("fullAttributeRuntimeRestored")) || !Boolean.FALSE.equals(attributeCallbacks.get("aiStateRestored")) || !(attributeCallbacks.get("livingCount") instanceof Number attributeLiving) || attributeLiving.longValue()!=damageLiving || !(attributeCallbacks.get("customCallbacksChecked") instanceof Number customCallbacks) || customCallbacks.longValue()!=expectedCustom || !(attributeCallbacks.get("fallbackCallbacksChecked") instanceof Number fallbackCallbacks) || fallbackCallbacks.longValue()!=expectedFallback || !(attributeCallbacks.get("sourceCallbacksExecuted") instanceof Number attributeCalls) || attributeCalls.intValue()!=0 || !(attributeCallbacks.get("callbacksInvokedByThisStage") instanceof Number stageCalls) || stageCalls.intValue()!=0 || !(attributeCallbacks.get("attributeWritesByThisStage") instanceof Number stageWrites) || stageWrites.intValue()!=0 || !(attributeCallbacks.get("restoredActorTicks") instanceof Number attributeTicks) || attributeTicks.intValue()!=0)throw new IOException("SHADOW_ATTRIBUTE_CALLBACK_REPORT_MISMATCH");
            Map<String,Object> attributeCaptures=castMap(attributeCallbacks.get("callbackCaptureReport"));
            if(!Boolean.TRUE.equals(attributeCaptures.get("allCaptureSlotsVerified")) || !Boolean.FALSE.equals(attributeCaptures.get("sourceCallbackSemanticsVerified")) || !(attributeCaptures.get("callbackSlotsChecked") instanceof Number attributeSlots) || attributeSlots.longValue()!=expectedCustom+expectedFallback || !(attributeCaptures.get("pending") instanceof List<?> attributePending) || !attributePending.isEmpty())throw new IOException("SHADOW_ATTRIBUTE_CAPTURE_REPORT_MISMATCH");
            Map<String,Object> attributeContract=castMap(castMap(reply.get("worldReport")).get("attributeCallbackContractReport"));
            if(!Boolean.TRUE.equals(attributeContract.get("fixtureOnly")) || !Boolean.TRUE.equals(attributeContract.get("vanillaContractsVerified")) || !(attributeContract.get("contractChecks") instanceof Number attributeChecks) || attributeChecks.intValue()!=5 || !(attributeContract.get("sourceCallbacksExecuted") instanceof Number contractSourceCalls) || contractSourceCalls.intValue()!=0 || !(attributeContract.get("snapshotCallbacksInvoked") instanceof Number contractSnapshotCalls) || contractSnapshotCalls.intValue()!=0 || !(attributeContract.get("restoredActorTicks") instanceof Number contractTicks) || contractTicks.intValue()!=0)throw new IOException("SHADOW_ATTRIBUTE_CONTRACT_REPORT_MISMATCH");

            Map<String,Object> navigationReport=castMap(reply.get("navigationStateReport"));
            if(!CombatSnapshotIO.hash(navigationReport).equals(reply.get("navigationStateReportHash")) || !Boolean.TRUE.equals(navigationReport.get("navigationScalarProjectionVerified")) || !Boolean.TRUE.equals(navigationReport.get("pathProjectionVerified")) || !Boolean.TRUE.equals(navigationReport.get("referenceAliasesVerified")) || !Boolean.TRUE.equals(navigationReport.get("clockRebased")) || !Boolean.FALSE.equals(navigationReport.get("fullPathfinderRuntimeRestored")) || !Boolean.FALSE.equals(navigationReport.get("aiStateRestored")) || !(navigationReport.get("restoredActorTicks") instanceof Number navTicks) || navTicks.intValue()!=0 || !(navigationReport.get("navigationCount") instanceof Number navCount) || navCount.longValue()!=expectedMobs)throw new IOException("SHADOW_NAVIGATION_STATE_REPORT_MISMATCH");
            Map<String,Object> motionReport=castMap(reply.get("motionStateReport"));
            long expectedLiving=expectedBases.stream().filter(base->base instanceof Map<?,?> m && m.containsKey("health")).count();
            if(!CombatSnapshotIO.hash(motionReport).equals(reply.get("motionStateReportHash")) || !Boolean.TRUE.equals(motionReport.get("controllerProjectionVerified")) || !Boolean.TRUE.equals(motionReport.get("livingScalarProjectionVerified")) || !Boolean.TRUE.equals(motionReport.get("referenceAliasesVerified")) || !Boolean.FALSE.equals(motionReport.get("fullActionStateRestored")) || !Boolean.FALSE.equals(motionReport.get("aiStateRestored")) || !(motionReport.get("livingCount") instanceof Number livingCount) || livingCount.longValue()!=expectedLiving || !(motionReport.get("mobCount") instanceof Number motionMobs) || motionMobs.longValue()!=expectedMobs || !(motionReport.get("controllerCount") instanceof Number controls) || controls.longValue()!=expectedMobs*4 || !(motionReport.get("restoredActorTicks") instanceof Number motionTicks) || motionTicks.intValue()!=0 || !(motionReport.get("controllerTicks") instanceof Number controllerTicks) || controllerTicks.intValue()!=0)throw new IOException("SHADOW_MOTION_STATE_REPORT_MISMATCH");
            Map<String,Object> actionReport=castMap(reply.get("actionStateReport"));
            List<Object> expectedActions=new ArrayList<>();for(Object raw:actors){Map<String,Object> actor=castMap(raw);if(castMap(actor.get("base")).containsKey("health"))expectedActions.add(Map.of("uuid",actor.get("uuid"),"action",castMap(actor.get("action"))));}
            if(!CombatSnapshotIO.hash(Map.of("actors",expectedActions)).equals(actionReport.get("projectionHash")) || !CombatSnapshotIO.hash(actionReport).equals(reply.get("actionStateReportHash")) || !Boolean.TRUE.equals(actionReport.get("itemUseProjectionVerified")) || !Boolean.TRUE.equals(actionReport.get("activeItemAliasesVerified")) || !Boolean.TRUE.equals(actionReport.get("effectProjectionVerified")) || !Boolean.TRUE.equals(actionReport.get("trackedByteFlagsVerified")) || !Boolean.TRUE.equals(actionReport.get("loadoutUnchanged")) || !Boolean.TRUE.equals(actionReport.get("allMobAiDisabled")) || !Boolean.FALSE.equals(actionReport.get("fullActionStateRestored")) || !Boolean.FALSE.equals(actionReport.get("aiStateRestored")) || !(actionReport.get("livingCount") instanceof Number actionLiving) || actionLiving.longValue()!=expectedLiving || !(actionReport.get("restoredActorTicks") instanceof Number actionTicks) || actionTicks.intValue()!=0)throw new IOException("SHADOW_ACTION_STATE_REPORT_MISMATCH");
            Map<String,Object> randomReport=castMap(reply.get("randomStateReport"));List<Object> expectedRandomStates=new ArrayList<>();
            Object graphNodes=castMap(snapshot.get("runtime")).get("nodes");if(!(graphNodes instanceof List<?> randomNodes))throw new IOException("SHADOW_RANDOM_GRAPH_MISSING");
            for(Object raw:randomNodes){Map<String,Object> node=castMap(raw);if("java.util.Random".equals(node.get("type")))expectedRandomStates.add(Map.of("node",node.get("id"),"state",CombatRandomState.decode((String)node.get("randomState")).projection()));}
            if(!CombatSnapshotIO.hash(randomReport).equals(reply.get("randomStateReportHash")) || !CombatSnapshotIO.hash(Map.of("states",expectedRandomStates)).equals(randomReport.get("projectionHash")) || !Boolean.TRUE.equals(randomReport.get("seedAndGaussianVerified")) || !Boolean.TRUE.equals(randomReport.get("referenceAliasesVerified")) || !Boolean.TRUE.equals(randomReport.get("randomGraphCoverageVerified")) || !Boolean.TRUE.equals(randomReport.get("sequenceProbeVerified")) || !Boolean.TRUE.equals(randomReport.get("boundGeneratorsUnconsumed")) || !Boolean.FALSE.equals(randomReport.get("javaDeserializationUsed")) || !Boolean.FALSE.equals(randomReport.get("fullRandomStateRestored")) || !Boolean.FALSE.equals(randomReport.get("aiStateRestored")) || !(randomReport.get("restoredActorTicks") instanceof Number randomTicks) || randomTicks.intValue()!=0 || !(randomReport.get("entityRandomCount") instanceof Number entityRandoms) || entityRandoms.intValue()!=actors.size() || !(randomReport.get("worldRandomCount") instanceof Number worldRandoms) || worldRandoms.intValue()!=1 || !(randomReport.get("generatorCount") instanceof Number generators) || generators.intValue()!=expectedRandomStates.size() || !(randomReport.get("drawsPerProbe") instanceof Number draws) || draws.intValue()!=128)throw new IOException("SHADOW_RANDOM_STATE_REPORT_MISMATCH");
            Map<String,Object> clockReport=castMap(reply.get("clockStateReport"));Map<String,Object> capturedClock=castMap(snapshot.get("captureClock"));
            if(!CombatSnapshotIO.hash(clockReport).equals(reply.get("clockStateReportHash")) || !"SOURCE_EPOCH_VIRTUAL_TICKS".equals(clockReport.get("clockPolicy")) || !Boolean.TRUE.equals(clockReport.get("clockRebased")) || !Boolean.TRUE.equals(clockReport.get("ownerThreadScoped")) || !Boolean.TRUE.equals(clockReport.get("nativeTimeoutGuardVerified")) || !Boolean.TRUE.equals(clockReport.get("nativeTickGuardVerified")) || !Boolean.TRUE.equals(clockReport.get("nativeWorldTickGuardVerified")) || !Boolean.TRUE.equals(clockReport.get("probeClockResetVerified")) || !Boolean.TRUE.equals(clockReport.get("clockCleanupVerified")) || !Boolean.FALSE.equals(clockReport.get("aiStateRestored")) || !(capturedClock.get("monotonicNanos") instanceof Number sourceNanos) || !(clockReport.get("originNanos") instanceof Number originNanos) || sourceNanos.longValue()!=originNanos.longValue() || !(clockReport.get("worldTick") instanceof Number clockWorldTick) || clockWorldTick.longValue()!=expectedTick.longValue() || !(snapshot.get("worldTimeOfDay") instanceof Number sourceDay) || !(clockReport.get("worldTimeOfDay") instanceof Number clockDay) || sourceDay.longValue()!=clockDay.longValue() || !(clockReport.get("tickMillis") instanceof Number millis) || millis.intValue()!=50 || !(clockReport.get("restoredActorTicks") instanceof Number clockTicks) || clockTicks.intValue()!=0 || !(clockReport.get("snapshotNavigationCalls") instanceof Number navCalls) || navCalls.intValue()!=0)throw new IOException("SHADOW_CLOCK_STATE_REPORT_MISMATCH");
            Map<String,Object> report=castMap(reply.get("worldReport"));
            if(!Boolean.TRUE.equals(reply.get("worldClosedAfterValidation")) || !Boolean.TRUE.equals(reply.get("worldBootstrapVerified")) || !CombatSnapshotIO.hash(report).equals(reply.get("worldReportHash")) || !"ServerWorld".equals(report.get("worldType")) || !Boolean.TRUE.equals(report.get("blockFluidBoundaryGuardVerified")) || !Boolean.FALSE.equals(report.get("networkBound")) || !Boolean.FALSE.equals(report.get("snapshotEntitiesRestored")) || !Boolean.FALSE.equals(report.get("fixtureEntityAiEnabled")) || !(report.get("worldTickBefore") instanceof Number before) || !(report.get("worldTickAfter") instanceof Number after) || before.longValue()!=expectedTick.longValue() || after.longValue()!=before.longValue()+1 || !(report.get("fixtureEntityTickDelta") instanceof Number delta) || delta.intValue()!=1 || !CombatSnapshotIO.hash(castMap(report.get("terrainFingerprint"))).equals(reply.get("terrainFingerprintHash")))throw new IOException("SHADOW_WORLD_REPORT_MISMATCH");
        }
        if(!CombatSnapshotIO.hash(castMap(snapshot.get("bindingAudit"))).equals(reply.get("bindingAuditHash")) || !reply.get("bindingAuditHash").equals(CombatSnapshotIO.hash(castMap(reply.get("bindingAudit")))))throw new IOException("SHADOW_BINDING_AUDIT_MISMATCH");
    }
    private static void verifyMovementReport(Map<String,Object> reply,Map<String,Object> snapshot)throws IOException{
        Map<String,Object> observedExpected=CombatObservedMobReport.expected(snapshot.get("observedMobTrace") instanceof Map<?,?> raw?castMap(raw):CombatObservedMobReport.empty()),observedActual=castMap(reply.get("observedMobReport"));if(!CombatSnapshotIO.hash(observedExpected).equals(CombatSnapshotIO.hash(observedActual)) || !CombatSnapshotIO.hash(observedActual).equals(reply.get("observedMobReportHash")))throw new IOException("SHADOW_OBSERVED_MOB_REPORT_MISMATCH");

        if("CAPTURED".equals(observedExpected.get("initialPlayerMetadataSource"))){
            Map<String,Object> prediction=castMap(reply.get("scriptedCombatReport"));
            if(!"fredobot-scripted-combat/1".equals(prediction.get("schema"))
                    || !CombatSnapshotIO.hash(castMap(castMap(snapshot.get("observedMobTrace")).get("initial"))).equals(prediction.get("initialHash"))
                    || !(prediction.get("trace") instanceof List<?> rows) || rows.isEmpty() || rows.size()>40
                    || !CombatSnapshotIO.hash(Map.of("rows",rows)).equals(prediction.get("traceHash"))
                    || !CombatSnapshotIO.hash(prediction).equals(reply.get("scriptedCombatReportHash"))
                    || integer(prediction,"futureObservationInputs")!=0 || integer(prediction,"interTickStateRestores")!=0)
                throw new IOException("SHADOW_SCRIPTED_COMBAT_REPORT_MISMATCH");
        }
        if(snapshot.get("observedMobTrace") instanceof Map<?,?> scriptedSource && scriptedSource.containsKey("scriptStartClientAge")){
            Map<String,Object> comparison=castMap(reply.get("scriptedActualComparison"));
            if(!"fredobot-scripted-actual-comparison/1".equals(comparison.get("schema"))
                    || !CombatSnapshotIO.hash(comparison).equals(reply.get("scriptedActualComparisonHash"))
                    || integer(comparison,"clientPairs")<14 || integer(comparison,"serverPairs")<14 || integer(comparison,"combatPairs")<14)
                throw new IOException("SHADOW_SCRIPTED_ACTUAL_COMPARISON_MISMATCH");
        }
        Map<String,Object> coupled=castMap(reply.get("coupledTrialReport"));try{CombatCoupledContract.verify(coupled);}catch(RuntimeException invalid){throw new IOException("SHADOW_COUPLED_TRIAL_REPORT_MISMATCH",invalid);}if(!CombatSnapshotIO.hash(coupled).equals(reply.get("coupledTrialReportHash")))throw new IOException("SHADOW_COUPLED_TRIAL_REPORT_HASH");

        Map<String,Object> chainExpected=CombatMovementChain.expected(snapshot.get("movement") instanceof Map<?,?> journal?castMap(journal):CombatMovementReport.empty()),chainActual=castMap(reply.get("movementChainReport"));if(!CombatSnapshotIO.hash(chainExpected).equals(CombatSnapshotIO.hash(chainActual)) || !CombatSnapshotIO.hash(chainActual).equals(reply.get("movementChainReportHash")))throw new IOException("SHADOW_MOVEMENT_CHAIN_REPORT_MISMATCH");

        Map<String,Object> expected=CombatMovementReport.expected(snapshot.get("movement") instanceof Map<?,?> journal?castMap(journal):CombatMovementReport.empty()),actual=castMap(reply.get("movementReport"));if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)) || !CombatSnapshotIO.hash(actual).equals(reply.get("movementReportHash")))throw new IOException("SHADOW_MOVEMENT_REPORT_MISMATCH");
    }
    private static void verifyArrowImpactReport(Map<String,Object> reply,Map<String,Object> snapshot)throws IOException{
        Map<String,Object> report=castMap(reply.get("arrowImpactReport"));List<Object> expected=new ArrayList<>();
        if(snapshot.get("arrowImpacts") instanceof Map<?,?> journal && journal.get("samples") instanceof List<?> samples)for(Object raw:samples){Map<String,Object> sample=castMap(raw);expected.add(CombatImpactOutcome.row(sample));}
        List<String> cases=expected.stream().map(v->(String)((Map<?,?>)v).get("case")).sorted().toList();
        if(!CombatSnapshotIO.hash(report).equals(reply.get("arrowImpactReportHash")) || !"fredobot-arrow-impact-replay/2".equals(report.get("schema")) || !"OBSERVED_NONLETHAL_SKELETON_AND_PLAYER_IMPACT_METHOD".equals(report.get("scope")) || integer(report,"sampleCount")!=expected.size() || integer(report,"nativeImpactCalls")!=expected.size() || !cases.equals(report.get("cases")) || cases.stream().distinct().count()!=cases.size() || !CombatSnapshotIO.hash(Map.of("samples",expected)).equals(report.get("projectionHash")) || !CombatSnapshotIO.hash(Map.of("samples",expected)).equals(CombatSnapshotIO.hash(Map.of("samples",report.get("samples")))) || !Boolean.valueOf(!expected.isEmpty()).equals(report.get("sourceImpactCompared")))throw new IOException("SHADOW_ARROW_IMPACT_REPORT_MISMATCH");
        if(!Boolean.TRUE.equals(report.get("stateAndRngVerified")) || !Boolean.TRUE.equals(report.get("damageAndKnockbackVerified")) || integer(report,"sourceObserverWrites")!=0 || integer(report,"sourceObserverRngDraws")!=0)throw new IOException("SHADOW_ARROW_IMPACT_VERIFICATION_MISMATCH");
        for(String field:List.of("trajectoryCollisionSelectionReplayed","fullActorStateRestored","sourceSubsequentActorTicksCompared","fullWorldTickCompared","nativeReplayReady"))if(!Boolean.FALSE.equals(report.get(field)))throw new IOException("SHADOW_ARROW_IMPACT_SCOPE_MISMATCH");
        verifyContinuations(report,snapshot);

    }
    private static void verifyContinuations(Map<String,Object> report,Map<String,Object> snapshot)throws IOException{
        Map<String,Map<String,Object>> players=new TreeMap<>();if(snapshot.get("arrowImpacts") instanceof Map<?,?> journal && journal.get("samples") instanceof List<?> samples)for(Object raw:samples){Map<String,Object> sample=castMap(raw);if("PLAYER".equals(castMap(castMap(sample.get("before")).get("target")).get("kind")))players.put((String)sample.get("case"),sample);}
        if(!(report.get("continuations") instanceof List<?> traces) || traces.size()!=players.size() || integer(report,"continuationCount")!=players.size() || !Boolean.FALSE.equals(report.get("sourceFutureTicksCompared")))throw new IOException("SHADOW_CONTINUATION_COVERAGE_MISMATCH");Set<String> seen=new HashSet<>();
        for(Object raw:traces){Map<String,Object> trace=castMap(raw);String name=(String)trace.get("case");Map<String,Object> source=players.get(name);
            if(source==null || !seen.add(name) || !"fredobot-player-continuation/1".equals(trace.get("schema")) || !"SERVER_PLAYER_TICK_BASE_TICK_ZERO_INPUT_TRAVEL".equals(trace.get("schedule")) || !CombatSnapshotIO.hash(source).equals(trace.get("inputHash")) || !CombatSnapshotIO.hash(castMap(source.get("after"))).equals(trace.get("afterObservedImpactHash")) || integer(trace,"ticks")!=24 || integer(trace,"nativePlayerTickCalls")!=24 || integer(trace,"nativeBaseTickCalls")!=24 || integer(trace,"nativeTravelCalls")!=24 || integer(trace,"repeatImpactCalls")!=2 || !Boolean.FALSE.equals(trace.get("earlyHitAccepted")) || !Boolean.TRUE.equals(trace.get("lateHitAccepted")) || !Boolean.TRUE.equals(trace.get("shotInputRngReusedFromObservedSample")))throw new IOException("SHADOW_CONTINUATION_REPORT_MISMATCH");
            if(!(trace.get("steps") instanceof List<?> steps) || steps.size()!=24 || !CombatSnapshotIO.hash(Map.of("steps",steps)).equals(trace.get("traceHash")))throw new IOException("SHADOW_CONTINUATION_TRACE_MISMATCH");
            for(int i=0;i<steps.size();i++){Map<String,Object> step=castMap(steps.get(i));if(integer(step,"tick")!=i+1 || !(step.get("stateHash") instanceof String stateHash) || !stateHash.matches("[a-f0-9]{64}") || !(step.get("rngHash") instanceof String rngHash) || !rngHash.matches("[a-f0-9]{64}") || !(step.get("position") instanceof List<?> pos) || pos.size()!=3 || !(step.get("velocity") instanceof Map<?,?>))throw new IOException("SHADOW_CONTINUATION_STEP_MISMATCH");}
            for(String field:List.of("clientMovementPacketsReplayed","sourceFutureTicksCompared","fullPlayerTickReplayed","fullWorldTickReplayed","futureShotRngPredicted","nativeReplayReady"))if(!Boolean.FALSE.equals(trace.get(field)))throw new IOException("SHADOW_CONTINUATION_SCOPE_MISMATCH");
        }
    }
    private static void verifyArrowStepReport(Map<String,Object> reply,Map<String,Object> snapshot)throws IOException{
        Map<String,Object> report=castMap(reply.get("arrowStepReport"));List<Object> expected=new ArrayList<>();Set<String> owners=new HashSet<>();int blocks=0;
        if(snapshot.get("arrowSteps") instanceof Map<?,?> journal && journal.get("samples") instanceof List<?> samples)for(Object raw:samples){Map<String,Object> sample=castMap(raw),after=castMap(sample.get("after"));owners.add((String)sample.get("owner"));if(Boolean.TRUE.equals(castMap(after.get("scalars")).get("net.minecraft.entity.projectile.PersistentProjectileEntity#inGround")))blocks++;expected.add(Map.of("owner",sample.get("owner"),"worldTick",sample.get("worldTick"),"beforeHash",CombatSnapshotIO.hash(castMap(sample.get("before"))),"afterHash",CombatSnapshotIO.hash(after),"contextHash",CombatSnapshotIO.hash(castMap(sample.get("terrain")))));}
        if(!CombatSnapshotIO.hash(report).equals(reply.get("arrowStepReportHash")) || !"fredobot-arrow-step-replay/1".equals(report.get("schema")) || !"OBSERVED_DRY_ARROW_TICK_STATIC_OWNER".equals(report.get("scope")) || !CombatSnapshotIO.hash(Map.of("samples",expected)).equals(report.get("projectionHash")) || !owners.stream().sorted().toList().equals(report.get("ownersObserved")) || integer(report,"sampleCount")!=expected.size() || integer(report,"nativeArrowTicks")!=expected.size() || integer(report,"blockHitSamples")!=blocks || integer(report,"freeFlightSamples")!=expected.size()-blocks || !Boolean.valueOf(!expected.isEmpty()).equals(report.get("sourceArrowTickCompared")))throw new IOException("SHADOW_ARROW_STEP_REPORT_MISMATCH");
        if(!Boolean.TRUE.equals(report.get("stateAndRngVerified")) || !Boolean.TRUE.equals(report.get("collisionStateVerified")) || integer(report,"sourceObserverWrites")!=0 || integer(report,"sourceObserverRngDraws")!=0)throw new IOException("SHADOW_ARROW_STEP_VERIFICATION_MISMATCH");
        for(String field:List.of("entityDamageReplayed","sourceWorldNextTickCompared","futureShotRngPredicted","nativeReplayReady"))if(!Boolean.FALSE.equals(report.get(field)))throw new IOException("SHADOW_ARROW_STEP_SCOPE_MISMATCH");
    }
    private static void verifyArrowLaunchReport(Map<String,Object> reply,Map<String,Object> snapshot)throws IOException{
        Map<String,Object> report=castMap(reply.get("arrowLaunchReport"));List<Object> expected=new ArrayList<>();Set<String> owners=new HashSet<>();
        Object journal=snapshot.get("arrowLaunches");if(journal instanceof Map<?,?> map && map.get("samples") instanceof List<?> samples)for(Object raw:samples){Map<String,Object> sample=castMap(raw);owners.add((String)sample.get("owner"));expected.add(Map.of("owner",sample.get("owner"),"sourceTick",sample.get("sourceTick"),"input",sample.get("input"),"observedHash",CombatSnapshotIO.hash(castMap(sample.get("observed"))),"beforeRng",sample.get("beforeRng"),"afterRng",sample.get("afterRng")));}
        if(!CombatSnapshotIO.hash(report).equals(reply.get("arrowLaunchReportHash")) || !"fredobot-arrow-launch-replay/1".equals(report.get("schema")) || !"OBSERVED_INPUT_NATIVE_VELOCITY_CONTRACT".equals(report.get("scope")) || !CombatSnapshotIO.hash(Map.of("samples",expected)).equals(report.get("projectionHash")) || !owners.stream().sorted().toList().equals(report.get("ownersObserved")) || integer(report,"sampleCount")!=expected.size() || integer(report,"nativeVelocityMethodCalls")!=expected.size())throw new IOException("SHADOW_ARROW_LAUNCH_REPORT_MISMATCH");
        for(String flag:List.of("velocityProjectionVerified","rotationProjectionVerified","postRngVerified","unregisteredArrows","worldRngUnchanged"))if(!Boolean.TRUE.equals(report.get(flag)))throw new IOException("SHADOW_ARROW_LAUNCH_VERIFICATION_MISMATCH");
        for(String flag:List.of("sourceNextTickCompared","futureShotRngPredicted","fullArrowInitializationRestored","nativeReplayReady"))if(!Boolean.FALSE.equals(report.get(flag)))throw new IOException("SHADOW_ARROW_LAUNCH_SCOPE_MISMATCH");
        for(String field:List.of("sourceRngDrawsByObserver","sourceEntityWritesByObserver","projectileTicks"))if(integer(report,field)!=0)throw new IOException("SHADOW_ARROW_LAUNCH_OBSERVER_MUTATION");
    }
    private static void verifyTickTrial(Map<String,Object> reply,Map<String,Object> snapshot,List<Object> expectedBases)throws IOException{
        Map<String,Object> report=castMap(reply.get("nativeTickTrialReport"));
        if(!CombatSnapshotIO.hash(report).equals(reply.get("nativeTickTrialReportHash")) || !"BEFORE_NATIVE_TICK_TRIAL".equals(reply.get("restoreReportsScope")) || !"fredobot-native-tick-trial/1".equals(report.get("schema")) || !"SKELETON_ONE_TICK_STATIC_OTHER_ACTORS".equals(report.get("scope")) || !"UUID_ASCENDING".equals(report.get("entityTickOrder")) || !Boolean.TRUE.equals(report.get("trialCompleted")) || !Boolean.TRUE.equals(report.get("allMobAiDisabledAfterTrial")) || !Boolean.TRUE.equals(report.get("dayTimeUnchanged")) || !Boolean.FALSE.equals(report.get("sourceNextTickCompared")) || !Boolean.FALSE.equals(report.get("fullWorldTickReplayed")) || !Boolean.FALSE.equals(report.get("nativeReplayReady")) || !Boolean.FALSE.equals(report.get("spawnedArrowFullStateVerified")))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_REPORT_MISMATCH");
        for(String field:List.of("sourceEntityTicks","sourceCallbacksExecuted","playerEntityTicks","projectileEntityTicks","serverWorldTicks","spawnedArrowPhysicsTicks"))if(integer(report,field)!=0)throw new IOException("SHADOW_NATIVE_TICK_TRIAL_SCOPE_MISMATCH");
        if(integer(report,"virtualTicksAdvanced")!=1 || integer(report,"worldTimeBefore")!=integer(snapshot,"worldTick") || integer(report,"worldTimeAfter")!=Math.addExact(integer(snapshot,"worldTick"),1))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_CLOCK_MISMATCH");
        Map<String,Map<String,Object>> source=new TreeMap<>();Set<String> eligible=new HashSet<>();for(Object raw:expectedBases){Map<String,Object> base=castMap(raw);String uuid=(String)base.get("uuid");source.put(uuid,base);if(Boolean.TRUE.equals(base.get("mob")) && !Boolean.TRUE.equals(base.get("sourceAiDisabled")))eligible.add(uuid);}
        if(integer(report,"eligibleMobCount")!=eligible.size() || integer(report,"mobEntityTicks")!=eligible.size() || !(report.get("steps") instanceof List<?> steps) || steps.size()!=eligible.size())throw new IOException("SHADOW_NATIVE_TICK_TRIAL_COUNT_MISMATCH");
        if(!Boolean.TRUE.equals(report.get("chunkReadinessVerified")) || !Boolean.TRUE.equals(report.get("temporaryChunkTicketsReleased")) || !Boolean.TRUE.equals(report.get("readinessRngUnchanged")) || integer(report,"readyMobCount")!=eligible.size() || integer(report,"readinessWorldTicks")!=0 || integer(report,"readinessEntityTicks")!=0)throw new IOException("SHADOW_NATIVE_TICK_READINESS_MISMATCH");
        List<Object> requiredChunks=new ArrayList<>();Set<String> chunkKeys=new HashSet<>();for(String uuid:eligible.stream().sorted().toList()){List<?> position=(List<?>)source.get(uuid).get("position");int x=(int)Math.floor(((Number)position.get(0)).doubleValue())>>4,z=(int)Math.floor(((Number)position.get(2)).doubleValue())>>4;if(chunkKeys.add(x+","+z))requiredChunks.add(List.of(x,z));}
        if(!(report.get("requiredTickingChunks") instanceof List<?> chunks) || !CombatSnapshotIO.hash(Map.of("chunks",requiredChunks)).equals(CombatSnapshotIO.hash(Map.of("chunks",chunks))) || integer(report,"temporaryChunkTickets")<0 || integer(report,"temporaryChunkTickets")>requiredChunks.size())throw new IOException("SHADOW_NATIVE_TICK_CHUNK_SET_MISMATCH");
        List<String> expectedOrder=eligible.stream().sorted().toList();for(int i=0;i<steps.size();i++){Map<String,Object> step=castMap(steps.get(i));String uuid=expectedOrder.get(i);if(!uuid.equals(step.get("uuid")) || integer(step,"ageBefore")!=integer(source.get(uuid),"age") || integer(step,"ageAfter")!=integer(step,"ageBefore")+1 || integer(step,"navigationTickAfter")!=integer(step,"navigationTickBefore")+1)throw new IOException("SHADOW_NATIVE_TICK_TRIAL_STEP_MISMATCH");}
        if(!(report.get("beforeActors") instanceof List<?> before) || !(report.get("afterActors") instanceof List<?> after) || before.size()!=source.size() || after.size()!=source.size() || !CombatSnapshotIO.hash(Map.of("actors",before)).equals(report.get("beforeProjectionHash")) || !CombatSnapshotIO.hash(Map.of("actors",after)).equals(report.get("afterProjectionHash")))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_PROJECTION_MISMATCH");
        Set<String> seenBefore=new HashSet<>(),seenAfter=new HashSet<>();for(Object raw:before){Map<String,Object> base=castMap(castMap(raw).get("base"));String uuid=(String)base.get("uuid");Map<String,Object> expected=source.get(uuid);if(expected==null || !seenBefore.add(uuid))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_ACTOR_MISMATCH");Map<String,Object> normalized=new TreeMap<>(expected);if(Boolean.TRUE.equals(expected.get("mob")))normalized.put("sourceAiDisabled",true);if(!CombatSnapshotIO.hash(normalized).equals(CombatSnapshotIO.hash(base)))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_INITIAL_BASE_MISMATCH");}
        for(Object raw:after){Map<String,Object> base=castMap(castMap(raw).get("base"));String uuid=(String)base.get("uuid");Map<String,Object> expected=source.get(uuid);if(expected==null || !seenAfter.add(uuid) || integer(base,"age")!=integer(expected,"age")+(eligible.contains(uuid)?1:0) || Boolean.TRUE.equals(expected.get("mob")) && !Boolean.TRUE.equals(base.get("sourceAiDisabled")))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_FINAL_ACTOR_MISMATCH");}
        if(!(report.get("emissions") instanceof List<?> emissions) || integer(report,"spawnedEntities")!=emissions.size())throw new IOException("SHADOW_NATIVE_TICK_TRIAL_EMISSION_MISMATCH");for(Object raw:emissions){Map<String,Object> emission=castMap(raw);if(!"minecraft:arrow".equals(emission.get("type")) || !eligible.contains(emission.get("owner")))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_EMISSION_OWNER_MISMATCH");}
        for(String field:List.of("rngBeforeHash","rngAfterHash"))if(!(report.get(field) instanceof String hash) || !hash.matches("[0-9a-f]{64}"))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_RNG_MISMATCH");
        if(!Boolean.valueOf(!report.get("rngBeforeHash").equals(report.get("rngAfterHash"))).equals(report.get("rngChanged")))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_RNG_MISMATCH");
    }
    private static long integer(Map<String,Object> value,String field)throws IOException{if(!(value.get(field) instanceof Number number) || !(number instanceof Integer || number instanceof Long))throw new IOException("SHADOW_NATIVE_TICK_TRIAL_INTEGER_MISSING "+field);return number.longValue();}
    private static Map<String,Object> castMap(Object value)throws IOException{
        if(!(value instanceof Map<?,?> map))throw new IOException("SHADOW_MISSING_BINDING_AUDIT");
        @SuppressWarnings("unchecked") Map<String,Object> result=(Map<String,Object>)map;return result;
    }
    private static void cleanOwnedWorldRoot(Path root){
        try{if(Files.exists(root))try(var paths=Files.walk(root)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}}
        catch(Exception error){System.err.println("[FredoShadow] owned world cleanup failed: "+error);}
    }
    /** Request termination now; callers may await actual OS process exit without blocking the game. */
    public synchronized CompletableFuture<Void> closeAndAwaitExit(){
        close();
        return process==null?CompletableFuture.completedFuture(null):process.onExit().thenAccept(ignored->{});
    }
    @Override public synchronized void close(){
        if(closed)return;closed=true;
        if(process!=null){Path owned=ownedWorldRoot;process.destroyForcibly();if(owned!=null)process.onExit().thenRunAsync(()->cleanOwnedWorldRoot(owned));}
        else if(ownedWorldRoot!=null)cleanOwnedWorldRoot(ownedWorldRoot);
        io.shutdownNow();
    }
}
