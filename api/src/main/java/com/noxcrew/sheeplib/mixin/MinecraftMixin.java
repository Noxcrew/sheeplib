package com.noxcrew.sheeplib.mixin;

import com.noxcrew.sheeplib.DialogContainer;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Notifies {@link DialogContainer} when the GUI viewport is resized or the GUI scale changes.
 */
@Mixin(Minecraft.class)
public class MinecraftMixin {

    @Inject(method = "resizeGui", at = @At("TAIL"))
    private void sheeplib$onResizeGui(CallbackInfo ci) {
        DialogContainer.INSTANCE.onResize();
    }
}
