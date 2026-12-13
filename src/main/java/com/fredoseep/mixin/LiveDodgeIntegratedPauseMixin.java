package com.fredoseep.mixin;

import com.fredoseep.testing.combat.LiveDodgeScenario;
import java.util.function.BooleanSupplier;
import net.minecraft.server.integrated.IntegratedServer;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(IntegratedServer.class)
public abstract class LiveDodgeIntegratedPauseMixin {
    @Shadow private boolean paused;

    // Before any pause autosave, while the integrated server is committing to skipping world ticks.
    @Inject(method="tick(Ljava/util/function/BooleanSupplier;)V",
            at=@At(value="FIELD",target="Lnet/minecraft/server/integrated/IntegratedServer;paused:Z",opcode=Opcodes.PUTFIELD,shift=At.Shift.AFTER))
    private void fredobot$ackPause(BooleanSupplier supplier,CallbackInfo ci){
        if(paused)LiveDodgeScenario.serverPaused((IntegratedServer)(Object)this);
    }
}
