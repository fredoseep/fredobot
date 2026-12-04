package com.fredoseep.combat;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Public policy seam for Bastion strategies. Does not disable independent projectile defence.
 * Capture once per search; compare revisions before executing a previously planned route.
 */
public final class MobAvoidance {
    public record Policy(boolean enabled,Set<UUID> exemptions,long revision){
        public Policy{exemptions=Set.copyOf(exemptions);}
        public boolean considers(UUID id,boolean targetingPlayer){return enabled && targetingPlayer && !exemptions.contains(id);}
    }
    private static volatile Policy policy=new Policy(true,Set.of(),0);
    private MobAvoidance(){}
    public static Policy snapshot(){return policy;}
    public static boolean isEnabled(){return policy.enabled();}
    public static synchronized void setEnabled(boolean enabled){
        if(policy.enabled()!=enabled)policy=new Policy(enabled,policy.exemptions(),policy.revision()+1);
    }
    public static synchronized void setExempt(UUID id,boolean exempt){
        Objects.requireNonNull(id);Set<UUID> next=new HashSet<>(policy.exemptions());
        boolean changed=exempt?next.add(id):next.remove(id);
        if(changed)policy=new Policy(policy.enabled(),next,policy.revision()+1);
    }
    public static synchronized void clearExemptions(){
        if(!policy.exemptions().isEmpty())policy=new Policy(policy.enabled(),Set.of(),policy.revision()+1);
    }
}
