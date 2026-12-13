package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.map;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Compare movement on one checkpoint across paired native arrow RNG samples. */
public final class CombatDodgeSweep {
    private CombatDodgeSweep(){}

    static final String REPORT_SCHEMA="fredobot-dodge-sweep/4";
    public static final int HORIZON_TICKS=64;
    private static final List<Long> SEEDS=List.of(2026120801L,2026120802L,2026120803L);
    private enum Policy { SCRIPT, FIXED_APPROACH, ADAPT_AFTER_LAUNCH, ORBIT_SPRINT, ORBIT_COUNTER, PHASE_BRANCH }
    private record Action(String name,Policy policy,List<Double> script,CombatDodgeBranch branch){
        Action(String name,Policy policy,List<Double> script){this(name,policy,script,null);}
        Map<String,String> branchPlan(){return branch==null?Map.of():branch.report();}
        Map<String,Object> run(Map<String,Object> checkpoint,long seed)throws Exception{
            if(branch!=null)return CombatScriptedTrial.predictBranchSample(checkpoint,seed,branch);
            if(policy==Policy.ORBIT_COUNTER)return CombatScriptedTrial.predictOrbitCounterSample(checkpoint,seed);
            if(policy==Policy.ORBIT_SPRINT)return CombatScriptedTrial.predictOrbitSample(checkpoint,seed);
            return policy==Policy.SCRIPT?CombatScriptedTrial.predictSample(checkpoint,script,seed):
                    CombatScriptedTrial.predictApproachSample(checkpoint,seed,policy==Policy.ADAPT_AFTER_LAUNCH);
        }
    }
    private static final List<Action> BASELINES=List.of(
            new Action("ORBIT_DODGE_COUNTER",Policy.ORBIT_COUNTER,List.of()),
            new Action("ORBIT_DODGE_SPRINT",Policy.ORBIT_SPRINT,List.of()),
            new Action("STAND",Policy.SCRIPT,strafe(0)),
            new Action("STRAFE_POSITIVE",Policy.SCRIPT,strafe(.5)),
            new Action("APPROACH_FIXED",Policy.FIXED_APPROACH,List.of()),
            new Action("APPROACH_REACTIVE",Policy.ADAPT_AFTER_LAUNCH,List.of()));
    private static final List<Action> ACTIONS=Stream.concat(BASELINES.stream(),
            CombatDodgeBranch.plans().stream().map(plan->new Action(plan.id(),Policy.PHASE_BRANCH,List.of(),plan))).toList();
    static Map<String,Map<String,String>> branchPlans(){
        return ACTIONS.stream().collect(Collectors.toUnmodifiableMap(Action::name,Action::branchPlan));
    }
    static Map<String,String> actionPolicies(){
        return ACTIONS.stream().collect(Collectors.toUnmodifiableMap(Action::name,a->a.policy().name()));
    }
    static List<Long> sampleSeeds(){return SEEDS;}
    private record Sample(long seed,int ticks,int births,int arrowTicks,int discards,int hits,boolean dead,
                          double healthLoss,double absorptionLoss,String launchHash,double progress,List<?> controls,List<?> arrowTimeline,Map<String,Object> counter,double meleeDamage,Map<String,Object> phaseStarts,boolean firstVolleyHit,long counterDelayTicks){
        Map<String,Object> report(){
            return Map.ofEntries(Map.entry("seed",seed),Map.entry("simulatedTicks",ticks),Map.entry("arrowBirths",births),
                    Map.entry("arrowTicks",arrowTicks),Map.entry("boundaryArrowDiscards",discards),Map.entry("acceptedHits",hits),Map.entry("dead",dead),
                    Map.entry("healthLoss",healthLoss),Map.entry("absorptionLoss",absorptionLoss),Map.entry("launchHash",launchHash),
                    Map.entry("forwardProgress",progress),Map.entry("chosenControls",controls),
                    Map.entry("arrowTimeline",arrowTimeline),Map.entry("phaseStarts",phaseStarts),
                    Map.entry("firstVolleyHit",firstVolleyHit),Map.entry("counterDelayTicks",counterDelayTicks),Map.entry("meleeCounter",counter),Map.entry("meleeDamage",meleeDamage));
        }
    }
    private record Score(int deaths,int injured,double worstLoss,double meanLoss,double meanMeleeDamage,double meanCounterDelay,double meanProgress){}
    private record Candidate(Action action,List<Map<String,Object>> samples,Score score){
        Map<String,Object> report(){
            return Map.ofEntries(Map.entry("action",action.name),Map.entry("inputPolicy",action.policy.name()),
                    Map.entry("script",action.script),Map.entry("branchPlan",action.branchPlan()),
                    Map.entry("firstVolleyHitSamples",samples.stream().filter(row->Boolean.TRUE.equals(row.get("firstVolleyHit"))).count()),
                    Map.entry("meanCounterDelayTicks",score.meanCounterDelay),Map.entry("samples",samples),
                    Map.entry("deaths",score.deaths),Map.entry("injuredSamples",score.injured),
                    Map.entry("sampleInjuryRate",(double)score.injured/samples.size()),Map.entry("worstLoss",score.worstLoss),
                    Map.entry("meanLoss",score.meanLoss),Map.entry("meanForwardProgress",score.meanProgress),
                    Map.entry("meanMeleeDamage",score.meanMeleeDamage));
        }
    }
    private static final Comparator<Score> SAFETY=Comparator.comparingInt(Score::deaths).thenComparingInt(Score::injured)
            .thenComparingDouble(Score::worstLoss).thenComparingDouble(Score::meanLoss)
            .thenComparing(Comparator.comparingDouble(Score::meanMeleeDamage).reversed())
            .thenComparingDouble(score->score.meanCounterDelay<0?Double.POSITIVE_INFINITY:score.meanCounterDelay)
            .thenComparing(Comparator.comparingDouble(Score::meanProgress).reversed());

    public static Map<String,Object> evaluate(Map<String,Object> checkpoint)throws Exception{
        return evaluate(checkpoint,SEEDS,(action,seed)->{});
    }

    public static Map<String,Object> evaluateSeed(Map<String,Object> checkpoint,long seed)throws Exception{
        return evaluateSeed(checkpoint,seed,(action,sampleSeed)->{});
    }

    static Map<String,Object> evaluateSeed(Map<String,Object> checkpoint,long seed,BiConsumer<String,Long> progress)throws Exception{
        if(!SEEDS.contains(seed))throw new IllegalArgumentException("DODGE_SWEEP_UNKNOWN_SEED "+seed);
        return evaluate(checkpoint,List.of(seed),progress);
    }

    private static Map<String,Object> evaluate(Map<String,Object> checkpoint,List<Long> seeds,BiConsumer<String,Long> progress)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("DODGE_SWEEP_REQUIRES_WORKER");
        String checkpointHash=CombatSnapshotIO.hash(map(checkpoint.get("initial")));
        var rows=new LinkedHashMap<String,List<Map<String,Object>>>();
        var prefixes=new HashMap<List<Object>,Object>();
        for(Action action:ACTIONS){
            List<Map<String,Object>> samples=new ArrayList<>();
            for(long seed:seeds){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException("DODGE_SWEEP_INTERRUPTED");
                progress.accept(action.name,seed);
                var sample=summarize(seed,checkpointHash,action.run(checkpoint,seed));
                verifyBranchPrefixes(prefixes,action.branch,sample);
                samples.add(sample.report());
            }
            rows.put(action.name,List.copyOf(samples));
        }
        return report(checkpointHash,seeds,rows);
    }

    /** Merge verified per-seed results. Rank from the raw samples, never from shard rankings. */
    public static Map<String,Object> mergeSeedReports(List<Map<String,Object>> reports){
        if(reports.size()!=SEEDS.size())throw new IllegalArgumentException("DODGE_SWEEP_BATCH_COUNT");
        String checkpointHash=(String)reports.get(0).get("initialHash");
        var rows=new LinkedHashMap<String,List<Map<String,Object>>>();
        for(Action action:ACTIONS)rows.put(action.name,new ArrayList<>());
        for(int i=0;i<reports.size();i++){
            var shard=reports.get(i);
            if(!checkpointHash.equals(shard.get("initialHash")) || !(shard.get("sharedSampleSeeds") instanceof List<?> seeds)
                    || seeds.size()!=1 || !(seeds.get(0) instanceof Number seed) || seed.longValue()!=SEEDS.get(i))
                throw new IllegalArgumentException("DODGE_SWEEP_BATCH_IDENTITY "+i);
            for(Object raw:(List<?>)shard.get("candidates")){
                var candidate=map(raw);
                rows.get(candidate.get("action")).add(map(((List<?>)candidate.get("samples")).get(0)));
            }
        }
        return report(checkpointHash,SEEDS,rows);
    }

    private static double loss(Map<String,Object> row){
        return number(row,"healthLoss").doubleValue()+number(row,"absorptionLoss").doubleValue();
    }

    private static Map<String,Object> report(String checkpointHash,List<Long> seeds,Map<String,List<Map<String,Object>>> rows){
        List<Candidate> candidates=new ArrayList<>();
        for(Action action:ACTIONS){
            var samples=List.copyOf(rows.get(action.name));
            if(samples.size()!=seeds.size())throw new IllegalArgumentException("DODGE_SWEEP_INCOMPLETE_BATCH "+action.name);
            candidates.add(new Candidate(action,samples,new Score(
                    (int)samples.stream().filter(row->Boolean.TRUE.equals(row.get("dead"))).count(),
                    (int)samples.stream().filter(row->number(row,"acceptedHits").intValue()>0).count(),
                    samples.stream().mapToDouble(CombatDodgeSweep::loss).max().orElseThrow(),
                    samples.stream().mapToDouble(CombatDodgeSweep::loss).average().orElseThrow(),
                    samples.stream().mapToDouble(row->number(row,"meleeDamage").doubleValue()).average().orElseThrow(),
                    samples.stream().mapToLong(row->number(row,"counterDelayTicks").longValue()).filter(delay->delay>=0).average().orElse(-1),
                    samples.stream().mapToDouble(row->number(row,"forwardProgress").doubleValue()).average().orElseThrow())));
        }
        candidates.sort(Comparator.comparing(Candidate::score,SAFETY));
        boolean pressure=candidates.stream().flatMap(c->c.samples.stream()).anyMatch(row->number(row,"arrowTicks").intValue()>0);
        Score best=candidates.get(0).score;
        var preferred=pressure?candidates.stream().filter(c->SAFETY.compare(c.score,best)==0).map(c->c.action.name).toList():List.of();
        return Map.ofEntries(Map.entry("schema",REPORT_SCHEMA),Map.entry("status",pressure?"COMPARED":"NO_ARROW_PRESSURE"),
                Map.entry("initialHash",checkpointHash),Map.entry("futureObservationInputs",0),Map.entry("samplesPerAction",seeds.size()),
                Map.entry("sharedSampleSeeds",seeds),Map.entry("horizonTicks",HORIZON_TICKS),
                Map.entry("branchReplay","DETERMINISTIC_PREFIX_FROM_ROOT"),Map.entry("baselineCount",BASELINES.size()),
                Map.entry("branchCount",ACTIONS.size()-BASELINES.size()),Map.entry("nativeRuns",ACTIONS.size()*seeds.size()),
                Map.entry("ranking",List.of("DEATH_COUNT","INJURED_SAMPLE_COUNT","WORST_COMBINED_LOSS","MEAN_COMBINED_LOSS","MEAN_CONFIRMED_MELEE_DAMAGE","MEAN_CONFIRMED_COUNTER_DELAY","MEAN_FORWARD_PROGRESS")),
                Map.entry("bestActions",preferred),Map.entry("candidates",candidates.stream().map(Candidate::report).toList()));
    }

    private static void verifyBranchPrefixes(Map<List<Object>,Object> prefixes,CombatDodgeBranch branch,Sample sample){
        if(branch==null)return;
        for(var phase:List.of("OPENING","INCOMING","RECOVERY")){
            List<Object> group=switch(phase){
                case "OPENING"->List.of(phase,sample.seed);
                case "INCOMING"->List.of(phase,sample.seed,branch.opening());
                default->List.of(phase,sample.seed,branch.opening(),branch.evasion());
            };
            Object observed=sample.phaseStarts.getOrDefault(phase,Map.of());
            Object other=prefixes.putIfAbsent(group,observed);
            if(other!=null && !other.equals(observed))
                throw new IllegalStateException("DODGE_BRANCH_PREFIX_MISMATCH "+group);
        }
    }

    private static List<Double> strafe(double input){
        // The opening warmup of this fixture is before most arrows launch. Keep moving
        // through the projectile window instead of ending the dodge before it starts.
        return IntStream.range(0,HORIZON_TICKS).mapToObj(step->step>=18?input:0.0).toList();
    }

    private static Sample summarize(long seed,String initialHash,Map<String,Object> run){
        if(!initialHash.equals(run.get("initialHash")) || number(run,"futureObservationInputs").intValue()!=0
                || !"SAMPLE_SHOOTER_ORDINAL".equals(run.get("projectileRandomPolicy")))throw new IllegalStateException("DODGE_SWEEP_UNPAIRED_INPUT");
        int hits=number(run,"acceptedArrowHits").intValue();
        int ticks=number(run,"steps").intValue();
        boolean dead=number(run,"finalHealth").doubleValue()<=0;
        if(ticks!=HORIZON_TICKS && !dead)throw new IllegalStateException("DODGE_SWEEP_INCOMPLETE_WINDOW");
        var flight=((List<?>)run.get("arrowFlight")).stream().map(raw->map(map(raw).get("sample"))).toList();
        var damage=CombatArrowDamageProbe.acceptedLosses(flight);
        if(damage.size()!=hits)throw new IllegalStateException("DODGE_SWEEP_DAMAGE_COVERAGE");
        double health=damage.stream().mapToDouble(d->number(d,"healthLoss").doubleValue()).sum();
        double absorption=damage.stream().mapToDouble(d->number(d,"absorptionLoss").doubleValue()).sum();
        var counter=map(run.getOrDefault("meleeCounter",Map.of()));
        var strike=map(counter.getOrDefault("strike",Map.of()));
        double meleeDamage=((Number)strike.getOrDefault("actualDamage",0d)).doubleValue();
        var timeline=((List<?>)run.get("arrowTimeline")).stream().map(CombatRuntimeGraph::map).toList();
        long firstLaunch=timeline.stream().mapToLong(row->number(row,"launchTick").longValue()).min().orElse(Long.MAX_VALUE);
        boolean firstVolleyHit=timeline.stream().anyMatch(row->number(row,"launchTick").longValue()==firstLaunch
                && !((List<?>)row.get("acceptedHits")).isEmpty());
        long firstVisible=timeline.stream().map(row->map(row.get("firstVisibleDecision"))).filter(row->!row.isEmpty())
                .mapToLong(row->number(row,"tick").longValue()).min().orElse(Long.MAX_VALUE);
        long counterDelay=meleeDamage>0 && firstVisible!=Long.MAX_VALUE?number(strike,"tick").longValue()-firstVisible:-1;
        return new Sample(seed,ticks,number(run,"nativeArrowBirths").intValue(),number(run,"nativeArrowTickCalls").intValue(),
                number(run,"boundaryArrowDiscards").intValue(),hits,dead,health,absorption,
                CombatSnapshotIO.hash(Map.of("launches",run.get("arrowLaunches"))),number(run,"forwardProgress").doubleValue(),
                (List<?>)run.getOrDefault("chosenControls",List.of()),timeline,counter,meleeDamage,map(run.get("phaseStarts")),firstVolleyHit,counterDelay);
    }

    private static Number number(Map<String,Object> row,String key){return (Number)row.get(key);}
}
