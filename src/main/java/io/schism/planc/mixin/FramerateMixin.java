package io.schism.planc.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import io.schism.planc.PlanC;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FramerateLimitTracker.class)
abstract class FramerateMixin {
    @Inject(method = "getFramerateLimit", at = @At("RETURN"), cancellable = true)
    private void schismThrottle(CallbackInfoReturnable<Integer> cir) {
        if (PlanC.isHidden()) cir.setReturnValue(Math.min(30, cir.getReturnValueI()));
    }
}
