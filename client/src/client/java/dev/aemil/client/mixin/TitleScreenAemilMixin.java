package dev.aemil.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TitleScreen.class)
public abstract class TitleScreenAemilMixin {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void aemil$drawName(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        Font font = Minecraft.getInstance().font;
        graphics.centeredText(font, Component.literal("AEMIL"), graphics.guiWidth() / 2, 12, 0xFFFFFFFF);
    }
}
