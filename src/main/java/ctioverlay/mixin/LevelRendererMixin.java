package ctioverlay.mixin;

import ctioverlay.CtiOverlay;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Keeps this frame's view frustum, so markers off screen can be skipped.
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
    // require = 0: without it the mod still works, it just draws off-screen markers too.
    @Inject(method = "prepareCullFrustum", at = @At("RETURN"), require = 0)
    private void ctiOverlay$frustum(CallbackInfoReturnable<Frustum> info) {
        CtiOverlay.setFrustum(info.getReturnValue());
    }
}
