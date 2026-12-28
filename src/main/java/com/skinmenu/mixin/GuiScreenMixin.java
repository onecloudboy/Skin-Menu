package com.skinmenu.mixin;

import com.skinmenu.gui.SkinMenuScreen;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.SkinCustomizationScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Gui.class)
public abstract class GuiScreenMixin {
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen skinmenu$replaceSkinScreen(Screen screen) {
        if (screen != null && screen.getClass() == SkinCustomizationScreen.class) {
            OptionsSubScreenAccessor accessor = (OptionsSubScreenAccessor) screen;
            return new SkinMenuScreen(accessor.skinmenu$getLastScreen(), accessor.skinmenu$getOptions());
        }
        return screen;
    }
}
