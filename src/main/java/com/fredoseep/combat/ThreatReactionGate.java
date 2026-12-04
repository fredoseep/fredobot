package com.fredoseep.combat;

import java.util.UUID;

/** Debounces hypothetical future arrows only. Actual flying projectiles bypass this gate. */
public final class ThreatReactionGate {
    public enum Decision { CONTINUE,REPLAN,ENGAGE }
    public static int ARROW_MIN_EXECUTED_TICKS=4,ARROW_CONFIRM_TICKS=2,ARROW_REPLAN_COOLDOWN=6;
    private int acceptedAge=-100,lastReplanAge=-100,lastVoteAge=-100,votes;
    private UUID enemy;
    public void accepted(int age){acceptedAge=age;clearVotes();}
    private void clearVotes(){votes=0;enemy=null;lastVoteAge=-100;}
    public Decision decide(MobPrediction.Danger danger,int age){return decide(danger,age,age-acceptedAge);}
    public Decision decide(MobPrediction.Danger danger,int age,int executedFrames){
        if(danger==null){clearVotes();return Decision.CONTINUE;}
        if(!danger.kind().equals("ARCHER_SHOT") || danger.tick()<=2){
            clearVotes();lastReplanAge=age;
            return danger.tick()<=3?Decision.ENGAGE:Decision.REPLAN;
        }
        if(age!=lastVoteAge){votes=danger.enemy().equals(enemy) && age==lastVoteAge+1?votes+1:1;enemy=danger.enemy();lastVoteAge=age;}
        if(executedFrames<ARROW_MIN_EXECUTED_TICKS || age-lastReplanAge<ARROW_REPLAN_COOLDOWN || votes<ARROW_CONFIRM_TICKS)return Decision.CONTINUE;
        lastReplanAge=age;clearVotes();return Decision.REPLAN;
    }
}
