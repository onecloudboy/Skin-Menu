package com.skinmenu.mixin;

import com.skinmenu.SkinMenuClient;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void skinmenu$syncElytraCape(CallbackInfo ci) {
        SkinMenuClient.syncElytraCape((LocalPlayer) (Object) this);
    }
}
