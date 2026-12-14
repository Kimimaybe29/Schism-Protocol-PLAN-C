package io.schism.planc.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import io.schism.planc.PlanC;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class CycleKeyMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void schismCycle(long window, int action, KeyEvent key, CallbackInfo ci) {
        if (action == InputConstants.PRESS && key.key() == InputConstants.KEY_F8
                && PlanC.cycle()) ci.cancel();
    }
}
