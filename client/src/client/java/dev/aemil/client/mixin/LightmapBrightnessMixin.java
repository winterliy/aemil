package dev.aemil.client.mixin;

import dev.aemil.client.brightness.BrightnessController;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Lightmap.class)
public abstract class LightmapBrightnessMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void aemil$applyBrightness(LightmapRenderState state, CallbackInfo ci) {
        state.brightness = BrightnessController.INSTANCE.apply(state.brightness);
    }
}
