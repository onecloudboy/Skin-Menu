package com.skinmenu.mixin;

import com.mojang.authlib.GameProfile;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.texture.LocalSkinManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerInfo.class)
public abstract class PlayerInfoMixin {
    @Shadow
    @Final
    private GameProfile profile;

    @Inject(method = "getSkin", at = @At("RETURN"), cancellable = true)
    private void skinmenu$overrideLocalSkin(CallbackInfoReturnable<PlayerSkin> cir) {
        LocalSkinManager manager = SkinMenuClient.skinManagerIfInitialized();
        if (manager == null || !manager.hasOverride()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getUser() == null || this.profile == null || minecraft.getUser().getProfileId() == null) {
            return;
        }
        if (minecraft.getUser().getProfileId().equals(this.profile.id())) {
            cir.setReturnValue(manager.applyOverride(cir.getReturnValue()));
        }
    }
}
