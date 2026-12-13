package com.fredoseep.testing.combat;

import java.util.UUID;

/** Stops forward input on first observation; requires consecutive observations of the same actor before replanning. */
final class LiveBlockerGate {
    private UUID blocker;
    private boolean confirmed;

    void observe(UUID current){
        confirmed=current!=null && current.equals(blocker);
        blocker=current;
    }

    UUID blocker(){return blocker;}
    boolean waiting(){return blocker!=null;}
    boolean confirmed(){return confirmed;}
}
