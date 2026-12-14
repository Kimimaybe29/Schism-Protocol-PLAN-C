package io.schism.planc.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import io.schism.planc.Board;
import io.schism.planc.PlanC;
import io.schism.planc.SwitchScreen;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class CycleKeyMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void schismTandemKeys(long window, int action, KeyEvent key, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (window != mc.getWindow().handle()) return;
        if (PlanC.isHidden()) {
            ci.cancel();
            return;
        }
        if (mc.gui.screen() instanceof SwitchScreen screen && action == InputConstants.RELEASE
                && mc.options.keyDebugModifier.matches(key) && screen.commitOnRelease()) {
            screen.commit();
            ci.cancel();
            return;
        }
        if (action != InputConstants.PRESS || mc.gui.screen() != null || !PlanC.hasFocus()) return;
        if (key.key() == InputConstants.KEY_Z) {
            if (PlanC.request(Board.NEXT)) ci.cancel();
        } else if (key.key() == InputConstants.KEY_F6) {
            mc.gui.setScreen(new SwitchScreen(mc.hasControlDown(), mc.options.keyDebugModifier.isDown()));
            ci.cancel();
        }
    }
}
