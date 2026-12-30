package com.skinmenu.mixin;

import com.skinmenu.gui.SkinCustomizationButton;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Supplier;

@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin {
    @Shadow
    @Final
    private static Component SKIN_CUSTOMIZATION;

    @Inject(method = "openScreenButton", at = @At("RETURN"), cancellable = true)
    private void skinmenu$addButtonIcon(Component name, Supplier<Screen> screenSupplier, CallbackInfoReturnable<Button> cir) {
        if (name == SKIN_CUSTOMIZATION) {
            Button original = cir.getReturnValue();
            cir.setReturnValue(new SkinCustomizationButton(
                    original.getWidth(),
                    original.getHeight(),
                    name,
                    btn -> Minecraft.getInstance().gui.setScreen(screenSupplier.get())
            ));
        }
    }
}
